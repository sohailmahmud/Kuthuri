package app.kuthuri.android

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.work.Configuration
import androidx.work.WorkManager
import app.kuthuri.domain.AuthException
import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.AuthState
import app.kuthuri.domain.RemoteRef
import app.kuthuri.storage.ManifestCodec
import app.kuthuri.storage.ObjectManifest
import app.kuthuri.storage.RemoteEntry
import app.kuthuri.storage.StorageContainer
import app.kuthuri.storage.StorageException
import app.kuthuri.storage.StorageProvider
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.transfers.StorageStatus
import app.kuthuri.transfers.TransferEngine
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import okio.Path
import okio.Path.Companion.toOkioPath
import org.junit.Rule
import org.junit.runner.RunWith
import org.koin.android.ext.koin.androidContext
import org.koin.androidx.compose.koinViewModel
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.mp.KoinPlatform
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/** Runs the real dependency graph, database and screens, replacing only Telegram. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@org.robolectric.annotation.Config(application = Application::class, sdk = [36], qualifiers = "w400dp-h800dp-xhdpi")
class AppTest {
    @get:Rule val compose = createComposeRule()
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val auth = FakeAuth()

    @BeforeTest
    fun setUp() {
        // WorkManager is one per process, and tests share a process.
        if (!WorkManager.isInitialized()) WorkManager.initialize(app, Configuration.Builder().build())
        startKoin {
            allowOverride(true)
            androidContext(app)
            modules(
                appModule,
                module {
                    single<AuthGateway> { auth }
                    single<StorageProvider> { MemoryProvider(app.cacheDir) }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        scope.cancel()
        stopKoin()
    }

    private fun show(content: @Composable () -> Unit) =
        compose.setContent { MaterialTheme { Surface { content() } } }

    private fun waitForText(text: String) =
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
        }

    /** Kept under build/ for looking at; nothing compares against them. */
    private fun screenshot(name: String) {
        val file = File("build/screenshots/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test
    fun signInStepsAcceptInputAndShowErrors() {
        auth.state.value = AuthState.WaitPhoneNumber(sessionWasRevoked = true)
        show { SignInScreen() }
        screenshot("sign-in-phone")
        compose.onNodeWithText(app.getString(R.string.phone_number)).performTextInput("+88 01")
        compose.onNodeWithText(app.getString(R.string.next)).performClick()
        waitForText("not valid")
        assertEquals("+8801", auth.phone)

        auth.state.value = AuthState.WaitQrScan("tg://login?token=" + "a".repeat(43))
        waitForText(app.getString(R.string.start_over))
        screenshot("sign-in-qr")
        auth.state.value = AuthState.WaitPassword("pet")
        waitForText("pet")
        compose.onNodeWithText("not valid", substring = true).assertDoesNotExist()
        screenshot("sign-in-password")
    }

    @Test
    fun addsRestoresAndExportsAFile() {
        val koin = KoinPlatform.getKoin()
        val coordinator = koin.get<StorageCoordinator>()
        val engine = koin.get<TransferEngine>()
        coordinator.start(scope)
        auth.state.value = AuthState.Ready
        lateinit var viewModel: HomeViewModel
        show {
            viewModel = koinViewModel()
            HomeScreen(viewModel)
        }
        waitForText(app.getString(R.string.empty))
        val account = (coordinator.status.value as StorageStatus.Ready).account

        val source = Uri.parse("content://test/report.pdf")
        shadowOf(app.contentResolver).registerInputStream(source, "report".byteInputStream())
        viewModel.add(listOf(source))
        waitForText(app.getString(R.string.state_queued))
        runBlocking { engine.drain(account) }
        waitForText(app.getString(R.string.state_uploaded))

        compose.onNodeWithText(app.getString(R.string.restore)).performClick()
        waitForText(app.getString(R.string.state_queued))
        runBlocking { engine.drain(account) }
        waitForText(app.getString(R.string.state_restored))
        screenshot("home")

        val saved = ByteArrayOutputStream()
        val target = Uri.parse("content://test/copy.pdf")
        shadowOf(app.contentResolver).registerOutputStream(target, saved)
        val job = viewModel.jobs.value!!.first { it.outcome?.name == "RESTORED" }
        viewModel.export(job.id, target)
        waitForText(app.getString(R.string.saved))
        assertEquals("report", saved.toString())
    }

    private class FakeAuth : AuthGateway {
        override val state = MutableStateFlow<AuthState>(AuthState.Initializing)
        var phone = ""

        override suspend fun submitPhoneNumber(phoneNumber: String) {
            phone = phoneNumber
            throw AuthException("That phone number is not valid.")
        }

        override suspend fun submitCode(code: String) = Unit
        override suspend fun submitPassword(password: String) = Unit
        override suspend fun submitEmailAddress(address: String) = Unit
        override suspend fun submitEmailCode(code: String) = Unit
        override suspend fun requestQrSignIn() = Unit
        override suspend fun signOut() = Unit
    }

    private class MemoryProvider(private val cache: File) : StorageProvider {
        private val stored = mutableMapOf<RemoteRef, Pair<String, ByteArray>>()
        override val id = "memory"
        override val maxObjectBytes = 1_000L

        override suspend fun connect(knownContainer: suspend (String) -> String?) = StorageContainer("me", "box")

        override suspend fun upload(
            containerRef: String,
            file: Path,
            manifest: ObjectManifest,
            onProgress: suspend (Long) -> Unit,
        ): RemoteRef = RemoteRef("${stored.size}").also {
            stored[it] = ManifestCodec.encode(manifest) to file.toFile().readBytes()
        }

        override suspend fun publish(containerRef: String, manifest: ObjectManifest) = error("Not used")

        override suspend fun download(ref: RemoteRef, onProgress: suspend (Long) -> Unit): Path =
            File(cache, ref.value).apply {
                writeBytes((stored[ref] ?: throw StorageException.NotFound("gone")).second)
            }.toOkioPath()

        override suspend fun releaseDownload(ref: RemoteRef) = Unit
        override suspend fun exists(ref: RemoteRef) = ref in stored
        override suspend fun delete(ref: RemoteRef) = Unit
        override fun enumerate(containerRef: String) = flow {
            for ((ref, value) in stored) {
                emit(RemoteEntry(ref, ManifestCodec.decode(value.first)!!, Clock.System.now()))
            }
        }
    }
}
