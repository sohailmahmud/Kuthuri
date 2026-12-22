package app.kuthuri.android

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTextInput
import androidx.work.Configuration
import androidx.work.WorkManager
import app.kuthuri.domain.AuthException
import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.AuthState
import app.kuthuri.domain.RemoteRef
import app.kuthuri.storage.Manifest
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
import kotlinx.coroutines.launch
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
import org.robolectric.Robolectric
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
    private val provider by lazy { MemoryProvider(app.cacheDir) }

    @BeforeTest
    fun setUp() {
        // WorkManager is one per process, and tests share a process.
        if (!WorkManager.isInitialized()) WorkManager.initialize(app, Configuration.Builder().build())
        Robolectric.setupContentProvider(TestProvider::class.java, "test")
        startKoin {
            allowOverride(true)
            androidContext(app)
            modules(
                appModule,
                module {
                    single<AuthGateway> { auth }
                    single<StorageProvider> { provider }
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

    private fun click(text: Int) = compose.onNodeWithText(app.getString(text)).performClick()

    private fun clickIcon(label: Int) = compose.onNodeWithContentDescription(app.getString(label)).performClick()

    private fun typeInto(field: Int, text: String) =
        compose.onNodeWithText(app.getString(field)).performTextReplacement(text)

    private fun ExplorerViewModel.addFile(name: String, bytes: ByteArray, type: String) {
        val uri = Uri.parse("content://test/$name")
        File(app.cacheDir, name).writeBytes(bytes)
        types[uri] = type
        add(listOf(uri))
    }

    /** Signs in, shows the explorer, and returns its view model and a way to run queued transfers. */
    private fun openExplorer(): Pair<ExplorerViewModel, () -> Unit> {
        val koin = KoinPlatform.getKoin()
        val coordinator = koin.get<StorageCoordinator>()
        val engine = koin.get<TransferEngine>()
        coordinator.start(scope)
        auth.state.value = AuthState.Ready
        lateinit var viewModel: ExplorerViewModel
        show {
            viewModel = koinViewModel()
            ExplorerScreen(viewModel)
        }
        waitForText(app.getString(R.string.empty))
        val account = (coordinator.status.value as StorageStatus.Ready).account
        return viewModel to { runBlocking { engine.drain(account) } }
    }

    /** Unlike [waitForText], a condition on the view model does not run the main thread's queue by itself. */
    private fun waitFor(condition: () -> Boolean) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }

    private fun waitForJobs(viewModel: ExplorerViewModel, count: Int) =
        waitFor { viewModel.jobs.value.orEmpty().size == count }

    @Test
    fun addsDownloadsAndExportsAFile() {
        val (viewModel, drain) = openExplorer()
        // Keeps the transfer list observed whichever tab is showing.
        scope.launch { viewModel.jobs.collect {} }
        viewModel.addFile("report.pdf", "report".toByteArray(), "application/pdf")
        waitForJobs(viewModel, 1)
        drain()
        waitForText("report.pdf")
        compose.onNodeWithText("report.pdf").performClick()
        waitForText(app.getString(R.string.download))
        click(R.string.download)
        waitForJobs(viewModel, 2)
        drain()
        click(R.string.transfers)
        waitForText(app.getString(R.string.state_restored))
        screenshot("transfers")

        val job = viewModel.jobs.value!!.first { it.outcome?.name == "RESTORED" }
        assertEquals("content", viewModel.shareableUri(job).scheme)
        val saved = File(app.cacheDir, "copy.pdf").apply { writeText("something longer") }
        viewModel.export(job.id, Uri.parse("content://test/copy.pdf"))
        waitForText(app.getString(R.string.saved))
        assertEquals("report", saved.readText())
    }

    @Test
    fun organisesFilesThroughTheScreens() {
        val (viewModel, drain) = openExplorer()
        scope.launch { viewModel.jobs.collect {} }
        val photo = ByteArrayOutputStream().also {
            Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF2E7D6B.toInt()) }
                .compress(Bitmap.CompressFormat.JPEG, 90, it)
        }.toByteArray()
        viewModel.addFile("beach.jpg", photo, "image/jpeg")
        viewModel.addFile("notes.txt", "hello".toByteArray(), "text/plain")
        waitForJobs(viewModel, 2)
        drain()
        waitForText("notes.txt")

        clickIcon(R.string.add)
        click(R.string.new_folder)
        typeInto(R.string.name, "Holiday")
        click(R.string.ok)
        waitForText("Holiday")
        screenshot("explorer-list")
        viewModel.setGrid(true)
        compose.waitForIdle()
        screenshot("explorer-grid")

        // Move the photo into the folder, by way of its details.
        compose.onNodeWithText("beach.jpg").performClick()
        waitForText("800 × 600")
        screenshot("details")
        click(R.string.move)
        waitForText(app.getString(R.string.move_here))
        compose.onNodeWithText("Holiday").performClick()
        waitFor { viewModel.path.value?.size == 1 }
        click(R.string.move_here)
        waitForText("beach.jpg")
        clickIcon(R.string.back)
        waitForText("notes.txt")
        compose.onNodeWithText("beach.jpg").assertDoesNotExist()

        // Search reaches into folders.
        clickIcon(R.string.search)
        compose.onNodeWithText(app.getString(R.string.search_hint)).performTextInput("BEA")
        waitForText("beach.jpg")
        compose.onNodeWithText("notes.txt").assertDoesNotExist()
        clickIcon(R.string.back)

        // Trash the folder and get it back.
        waitForText("Holiday")
        compose.onNodeWithText("Holiday").performTouchInput { longClick() }
        clickIcon(R.string.move_to_trash)
        click(R.string.trash)
        waitForText("Holiday")
        compose.onNodeWithText("Holiday").performClick()
        waitForText(app.getString(R.string.selected_count, 1))
        screenshot("trash")
        click(R.string.restore)
        waitForText(app.getString(R.string.empty_trash))
        click(R.string.files)
        waitForText("Holiday")

        // Delete the note for good.
        compose.onNodeWithText("notes.txt").performTouchInput { longClick() }
        clickIcon(R.string.move_to_trash)
        click(R.string.trash)
        waitForText("notes.txt")
        click(R.string.empty_trash_action)
        click(R.string.delete_forever)
        waitForText(app.getString(R.string.empty_trash))
        assertEquals(2, provider.size)
        drain()
        assertEquals(1, provider.size)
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

    /** Serves files from the cache directory. */
    class TestProvider : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri): String? = types[uri]
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(
            File(context!!.cacheDir, uri.lastPathSegment!!),
            ParcelFileDescriptor.parseMode(mode),
        )

        override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<String>?) = 0
    }

    private companion object {
        val types = mutableMapOf<Uri, String>()
    }

    private class MemoryProvider(private val cache: File) : StorageProvider {
        private val stored = mutableMapOf<RemoteRef, Pair<String, ByteArray>>()
        override val id = "memory"
        override val maxObjectBytes = 1_000_000L
        val size get() = stored.size

        override suspend fun connect(knownContainer: suspend (String) -> String?) = StorageContainer("me", "box")

        override suspend fun upload(
            containerRef: String,
            file: Path,
            manifest: ObjectManifest,
            preview: Path?,
            onProgress: suspend (Long) -> Unit,
        ): RemoteRef = RemoteRef("${stored.size}").also {
            stored[it] = ManifestCodec.encode(manifest) to file.toFile().readBytes()
        }

        override suspend fun publish(containerRef: String, manifest: Manifest) = RemoteRef("tombstone")

        override suspend fun download(ref: RemoteRef, onProgress: suspend (Long) -> Unit): Path =
            File(cache, ref.value).apply {
                writeBytes((stored[ref] ?: throw StorageException.NotFound("gone")).second)
            }.toOkioPath()

        override suspend fun releaseDownload(ref: RemoteRef) = Unit
        override suspend fun exists(ref: RemoteRef) = ref in stored
        override suspend fun preview(ref: RemoteRef): Path? = null
        override suspend fun delete(ref: RemoteRef) {
            stored.remove(ref)
        }
        override fun enumerate(containerRef: String) = flow {
            for ((ref, value) in stored) {
                emit(RemoteEntry(ref, ManifestCodec.decode(value.first)!!, Clock.System.now()))
            }
        }
    }
}
