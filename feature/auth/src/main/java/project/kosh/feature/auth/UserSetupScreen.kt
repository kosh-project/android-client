package project.kosh.feature.auth

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import project.kosh.feature.auth.ui.BiometricPasskeySubStep
import project.kosh.feature.auth.ui.DeviceLabelSubStep

/**
 * Post-registration onboarding route split into two focused sub-steps:
 * - Step 3 of 4: Device nickname assignment.
 * - Step 4 of 4: Hardware-backed biometric passkey enrollment.
 */
@Composable
fun UserSetupScreen(
    viewModel: UserSetupViewModel = hiltViewModel(),
    onFinish: () -> Unit
) {
    val nickname by viewModel.deviceNickname.collectAsStateWithLifecycle()
    val enrollmentState by viewModel.enrollmentState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var currentSubStep by rememberSaveable { mutableIntStateOf(1) }

    BackHandler {
        if (currentSubStep > 1) {
            currentSubStep--
        } else {
            onFinish()
        }
    }

    UserSetupScreenContent(
        currentSubStep = currentSubStep,
        nickname = nickname,
        enrollmentState = enrollmentState,
        onNicknameChange = viewModel::updateNickname,
        onAdvanceToPasskey = { currentSubStep = 2 },
        onEnrollPasskey = { viewModel.enrollPasskey(context) },
        onFinish = onFinish
    )
}

/**
 * Stateless presentation view for [UserSetupScreen].
 */
@Composable
internal fun UserSetupScreenContent(
    currentSubStep: Int,
    nickname: String,
    enrollmentState: PasskeyEnrollmentState,
    onNicknameChange: (String) -> Unit,
    onAdvanceToPasskey: () -> Unit,
    onEnrollPasskey: () -> Unit,
    onFinish: () -> Unit
) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(MaterialTheme.colorScheme.background)
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            RegistrationProgressBar(
                currentStep = if (currentSubStep == 1) 3 else 4,
                totalSteps = 4
            )

            AnimatedContent(
                targetState = currentSubStep,
                transitionSpec = {
                    val direction = if (targetState > initialState) 1 else -1
                    (slideInHorizontally { width -> direction * width } + fadeIn()).togetherWith(
                        slideOutHorizontally { width -> -direction * width } + fadeOut()
                    )
                },
                modifier = Modifier.fillMaxSize(),
                label = "user_setup_substep"
            ) { step ->
                if (step == 1) {
                    DeviceLabelSubStep(
                        nickname = nickname,
                        onNicknameChange = onNicknameChange,
                        onContinue = onAdvanceToPasskey,
                        onSkip = onAdvanceToPasskey
                    )
                } else {
                    BiometricPasskeySubStep(
                        enrollmentState = enrollmentState,
                        onEnroll = onEnrollPasskey,
                        onFinish = onFinish
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun UserSetupScreenPreview() {
    MaterialTheme {
        UserSetupScreenContent(
            currentSubStep = 1,
            nickname = "Pixel 9 Pro",
            enrollmentState = PasskeyEnrollmentState.Idle,
            onNicknameChange = {},
            onAdvanceToPasskey = {},
            onEnrollPasskey = {},
            onFinish = {}
        )
    }
}
