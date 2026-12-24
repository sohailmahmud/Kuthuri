package app.kuthuri.android

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.AuthState
import app.kuthuri.shared.Notice
import app.kuthuri.shared.VaultAutoLock
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.transfers.StorageStatus
import kotlinx.coroutines.launch
import org.koin.android.ext.android.get
import org.koin.compose.koinInject

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ChosenTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    if (hasTelegramCredentials) Root() else Notice(stringResource(R.string.missing_credentials))
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        get<VaultAutoLock>().onShown()
        // Other devices may have changed something while the app was not running.
        if (hasTelegramCredentials) lifecycleScope.launch { SyncWorker.request(applicationContext) }
    }

    override fun onStop() {
        super.onStop()
        // Turning the device leaves the app in sight.
        if (!isChangingConfigurations) get<VaultAutoLock>().onHidden()
    }
}

@Composable
private fun ComponentActivity.ChosenTheme(appearance: Appearance = koinInject(), content: @Composable () -> Unit) {
    val look by appearance.look.collectAsStateWithLifecycle()
    val dark = when (look.mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    LaunchedEffect(dark) {
        // Otherwise the clock and battery would follow the system's theme and could be unreadable.
        val bars = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
        enableEdgeToEdge(bars, bars)
    }
    KuthuriTheme(dark, content)
}

@Composable
private fun Root(auth: AuthGateway = koinInject(), coordinator: StorageCoordinator = koinInject()) {
    val authState by auth.state.collectAsStateWithLifecycle()
    val status by coordinator.status.collectAsStateWithLifecycle()
    when (authState) {
        AuthState.Initializing -> Progress(stringResource(R.string.connecting))
        AuthState.SigningOut -> Progress(stringResource(R.string.signing_out))
        AuthState.Ready -> when (val current = status) {
            StorageStatus.SignedOut, StorageStatus.Connecting -> Progress(stringResource(R.string.finding_storage))
            StorageStatus.BuildingIndex -> Progress(stringResource(R.string.building_index))
            is StorageStatus.Failed -> {
                var about by rememberSaveable { mutableStateOf(false) }
                if (about) return AboutPage { about = false }
                EmptyPage(stringResource(R.string.no_connection), current.message, Modifier.safeDrawingPadding()) {
                    BigButton(stringResource(R.string.retry), Modifier.padding(top = 12.dp), onClick = coordinator::retry)
                    BigButton(stringResource(R.string.about), kind = ButtonKind.QUIET) { about = true }
                }
            }
            is StorageStatus.Ready -> {
                RequestNotifications()
                ExplorerScreen()
            }
        }
        else -> SignInScreen()
    }
}

/** Without this permission transfers still run, but their progress notification stays hidden. */
@Composable
private fun RequestNotifications() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val context = LocalContext.current
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) request.launch(permission)
    }
}

@Composable
private fun Progress(message: String) = Notice(message) { CircularProgressIndicator() }

@Composable
private fun Notice(message: String, extra: @Composable () -> Unit = {}) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        extra()
        Text(message)
    }
}
