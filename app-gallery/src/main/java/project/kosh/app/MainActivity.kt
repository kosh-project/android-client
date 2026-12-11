package project.kosh.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import dagger.hilt.android.AndroidEntryPoint
import project.kosh.app.ui.theme.KoshTheme
import project.kosh.core.auth.AuthRepository
import project.kosh.core.network.ServerConfigurationStore
import javax.inject.Inject

/**
 * Single-Activity entry point for the Kosh Android client.
 *
 * Resolves the initial navigation destination from session and server-trust state and configures
 * edge-to-edge system bars before mounting [AppRouter].
 */
@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    @Inject
    lateinit var authRepo: AuthRepository

    @Inject
    lateinit var serverConfigStore: ServerConfigurationStore

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        for ((permission, isGranted) in permissions) {
            Log.d(TAG, "Permission $permission granted=$isGranted")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestNetworkPermissions()

        val isServerVerified = serverConfigStore.hasConfiguredHost() &&
            (!serverConfigStore.isTlsEnabled() || serverConfigStore.getPinnedFingerprint() != null)

        val startDestination = when {
            authRepo.isLoggedIn() -> ROUTE_GALLERY
            authRepo.hasPendingRegistrationTicket() -> ROUTE_SETUP
            isServerVerified -> ROUTE_AUTH
            else -> ROUTE_SERVER_SETUP
        }

        enableEdgeToEdge()
        setContent {
            KoshTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    AppRouter(startDestination)
                }
            }
        }
    }

    private fun requestNetworkPermissions() {
        val pendingPermissions = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val nearbyPermission = Manifest.permission.NEARBY_WIFI_DEVICES
            if (!isPermissionGranted(nearbyPermission)) {
                pendingPermissions.add(nearbyPermission)
            }
        }
        val accessLocalNetwork = "android.permission.ACCESS_LOCAL_NETWORK"
        if (!isPermissionGranted(accessLocalNetwork)) {
            pendingPermissions.add(accessLocalNetwork)
        }
        if (pendingPermissions.isNotEmpty()) {
            permissionLauncher.launch(pendingPermissions.toTypedArray())
        }
    }

    private fun isPermissionGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val TAG = "MainActivity"
        const val ROUTE_GALLERY = "gallery"
        const val ROUTE_SETUP = "setup"
        const val ROUTE_AUTH = "auth"
        const val ROUTE_SERVER_SETUP = "server_setup"
    }
}
