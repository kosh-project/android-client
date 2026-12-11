package project.kosh.feature.auth

import android.content.Context
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import project.kosh.core.auth.PasskeyAuthManager
import project.kosh.core.auth.PasskeyLoginResult
import project.kosh.core.auth.PasskeyRegisterResult
import project.kosh.core.auth.SessionManager
import project.kosh.core.model.NetworkResult
import javax.inject.Inject

/**
 * Progression of passkey enrollment during post-registration or post-pairing device setup.
 */
sealed interface PasskeyEnrollmentState {
    data object Idle : PasskeyEnrollmentState
    data object Enrolling : PasskeyEnrollmentState
    data object Enrolled : PasskeyEnrollmentState
    data class Error(val message: String) : PasskeyEnrollmentState
}

/**
 * ViewModel driving post-registration and post-pairing hardware passkey onboarding.
 */
@HiltViewModel
class UserSetupViewModel @Inject constructor(
    private val passkeyAuthManager: PasskeyAuthManager,
    private val sessionManager: SessionManager? = null
) : ViewModel() {

    private val _deviceNickname = MutableStateFlow(resolveDefaultDeviceName())
    val deviceNickname: StateFlow<String> = _deviceNickname.asStateFlow()

    private val _enrollmentState =
        MutableStateFlow<PasskeyEnrollmentState>(PasskeyEnrollmentState.Idle)
    val enrollmentState: StateFlow<PasskeyEnrollmentState> = _enrollmentState.asStateFlow()

    init {
        viewModelScope.launch {
            try {
                val listResult = passkeyAuthManager.listPasskeys()
                if (listResult is NetworkResult.Success && listResult.data.isNotEmpty()) {
                    _enrollmentState.value = PasskeyEnrollmentState.Enrolled
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Non-fatal: user can still enroll cleanly from idle state.
            }
        }
    }

    /**
     * Updates the user-editable device label stored encrypted with the passkey record.
     */
    fun updateNickname(newName: String) {
        _deviceNickname.value = newName
    }

    /**
     * Enrolls a biometric passkey using either the active session token or a pairing ticket.
     */
    fun enrollPasskey(activityContext: Context) {
        viewModelScope.launch {
            _enrollmentState.value = PasskeyEnrollmentState.Enrolling
            val nickname = _deviceNickname.value.trim().ifEmpty { resolveDefaultDeviceName() }
            val regTicket = sessionManager?.getRegistrationTicket()
            val currentToken = sessionManager?.getToken()

            when {
                currentToken.isNullOrBlank() && !regTicket.isNullOrBlank() -> {
                    enrollWithRegistrationTicket(activityContext, regTicket, nickname)
                }
                currentToken.isNullOrBlank() && passkeyAuthManager.hasEnrolledPasskeys() -> {
                    completePasskeyLogin(activityContext)
                }
                else -> {
                    enrollWithActiveSession(activityContext, nickname)
                }
            }
        }
    }

    private suspend fun enrollWithRegistrationTicket(
        activityContext: Context,
        registrationTicket: String,
        nickname: String
    ) {
        val result = passkeyAuthManager.registerPasskeyWithTicket(
            activityContext = activityContext,
            registrationTicket = registrationTicket,
            deviceNickname = nickname
        )
        when (result) {
            is PasskeyRegisterResult.Success -> {
                sessionManager?.clearRegistrationTicket()
                completePasskeyLogin(activityContext)
            }
            is PasskeyRegisterResult.Cancelled -> {
                _enrollmentState.value = PasskeyEnrollmentState.Idle
            }
            is PasskeyRegisterResult.Error -> {
                _enrollmentState.value = PasskeyEnrollmentState.Error(result.message)
            }
        }
    }

    private suspend fun enrollWithActiveSession(activityContext: Context, nickname: String) {
        when (val result = passkeyAuthManager.registerPasskey(activityContext, nickname)) {
            is PasskeyRegisterResult.Success -> {
                _enrollmentState.value = PasskeyEnrollmentState.Enrolled
            }
            is PasskeyRegisterResult.Cancelled -> {
                _enrollmentState.value = PasskeyEnrollmentState.Idle
            }
            is PasskeyRegisterResult.Error -> {
                _enrollmentState.value = PasskeyEnrollmentState.Error(result.message)
            }
        }
    }

    private suspend fun completePasskeyLogin(activityContext: Context) {
        when (val loginResult = passkeyAuthManager.loginWithPasskey(activityContext)) {
            is PasskeyLoginResult.Success -> {
                val activeSession = sessionManager
                val vaultKey = loginResult.masterVaultKey ?: activeSession?.getVaultKey()
                if (vaultKey != null && activeSession != null) {
                    val accountId = activeSession.computeAccountId(vaultKey)
                    activeSession.saveLastActiveAccountId(accountId)
                }
                _enrollmentState.value = PasskeyEnrollmentState.Enrolled
            }
            is PasskeyLoginResult.Cancelled -> {
                _enrollmentState.value = PasskeyEnrollmentState.Idle
            }
            is PasskeyLoginResult.Error -> {
                _enrollmentState.value = PasskeyEnrollmentState.Error(loginResult.message)
            }
        }
    }

    private fun resolveDefaultDeviceName(): String {
        val model = Build.MODEL?.trim().orEmpty()
        val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
        val combined = when {
            model.isEmpty() && manufacturer.isEmpty() -> "Android Device"
            manufacturer.isEmpty() -> model
            model.isEmpty() -> manufacturer
            model.startsWith(manufacturer, ignoreCase = true) -> model
            else -> "$manufacturer $model"
        }
        return combined.ifBlank { "Android Device" }
    }
}
