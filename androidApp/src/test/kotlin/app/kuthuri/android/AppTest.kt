package app.kuthuri.android

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.toSize
import androidx.core.content.FileProvider
import androidx.core.graphics.ColorUtils
import androidx.exifinterface.media.ExifInterface
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkManager
import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.AuthState
import app.kuthuri.domain.BackupStore
import app.kuthuri.domain.Change
import app.kuthuri.domain.ContentHash
import app.kuthuri.domain.DeviceId
import app.kuthuri.domain.FileIndex
import app.kuthuri.domain.FileLibrary
import app.kuthuri.domain.FileQuery
import app.kuthuri.domain.FileScope
import app.kuthuri.domain.VersionId
import app.kuthuri.storage.JournalPayload
import app.kuthuri.storage.JournalPayloadCodec
import app.kuthuri.storage.JournalRecord
import app.kuthuri.storage.ManifestKind
import app.kuthuri.storage.ObjectManifest
import app.kuthuri.storage.StorageProvider
import app.kuthuri.transfers.BackupEngine
import app.kuthuri.transfers.DrainResult
import app.kuthuri.transfers.SourceUnavailableException
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.transfers.StorageStatus
import app.kuthuri.transfers.TransferEngine
import app.kuthuri.vault.VaultManager
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okio.ByteString.Companion.toByteString
import org.junit.Rule
import org.junit.runner.RunWith
import org.koin.android.ext.koin.androidContext
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import org.koin.mp.KoinPlatform
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Runs the real dependency graph, database and screens, replacing only Telegram. The Android versions are the oldest
 * supported one, and those after which access to files, photos and notifications changed.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [26, 30, 33, 36], qualifiers = "w400dp-h800dp-xhdpi")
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
        Robolectric.setupContentProvider(DeviceFiles::class.java, "media")
        Robolectric.setupContentProvider(DeviceFiles::class.java, "tree")
        // It remembers the first test's data folder, and each test has its own.
        FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.let { (it.get(null) as MutableMap<*, *>).clear() }
        DeviceFiles.photos.clear()
        DeviceFiles.hasTree = true
        startKoin {
            allowOverride(true)
            androidContext(app)
            modules(
                appModule,
                module {
                    single<AuthGateway> { auth }
                    single<StorageProvider> { provider }
                    viewModel { VaultViewModel(app, get(), get(), get(), get()).also { vaultViewModel = it } }
                    viewModel { BackupViewModel(app, get(), get(), get()).also { lastBackupViewModel = it } }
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
        compose.setContent {
            val look by koinInject<Appearance>().look.collectAsState()
            KuthuriTheme(isDark = look.mode == ThemeMode.DARK) { Surface { content() } }
        }

    /** Any one of [texts]. */
    private fun waitForText(vararg texts: String) =
        compose.waitUntil(10_000) {
            texts.any { compose.onAllNodes(hasText(it, substring = true)).fetchSemanticsNodes().isNotEmpty() }
        }

    /** Everything that can be tapped says what it is and is large enough to hit. */
    private fun checkButtons(screen: String) {
        for (node in compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()) {
            val texts = node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text } +
                node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }
            assertTrue(texts.any { it.isNotBlank() }, "$screen: no label at ${node.boundsInRoot}")
            val area = node.touchBoundsInRoot
            val side = minOf(area.width, area.height) / node.layoutInfo.density.density
            // Those partly scrolled away are cut off.
            val isWhole = node.boundsInRoot.size == node.size.toSize()
            assertTrue(!isWhole || side >= 43.9f, "$screen: ${texts.first()} is only $side dp")
        }
    }

    /** Kept under build/ for looking at; nothing compares against them. */
    private fun screenshot(name: String) {
        checkButtons(name)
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
        typeInto(R.string.phone_number, "+88 01")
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
    @Config(application = Application::class, sdk = [36], qualifiers = "ar-ldrtl-w320dp-h533dp-xhdpi", fontScale = 2f)
    fun fitsASmallScreenWithLargeTextReadFromRightToLeft() = showMainScreens("small")

    @Test
    @Config(application = Application::class, sdk = [36], qualifiers = "w840dp-h360dp-land-xhdpi")
    fun fitsALowWideScreen() = showMainScreens("wide")

    @Test
    @Config(application = Application::class, sdk = [36], qualifiers = "w1100dp-h800dp-land-xhdpi")
    fun showsASidebarOnATablet() {
        showMainScreens("tablet")
        clickIcon(R.string.close)
        clickTab(R.string.favorites)
        waitForText(app.getString(R.string.empty_favorites))
    }

    /** Each control has to be reachable, by scrolling at most. */
    private fun showMainScreens(name: String) {
        val (viewModel, drain) = openExplorer()
        scope.launch { viewModel.jobs.collect {} }
        viewModel.addFile("A rather long name for a report about the year.pdf", "report".toByteArray(), "application/pdf")
        waitForJobs(viewModel, 1)
        drain()
        waitFor { viewModel.listing.value?.files?.size == 1 }
        screenshot("$name-explorer")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("A rather long name", substring = true))
        compose.onNodeWithText("A rather long name", substring = true).performClick()
        waitForText(app.getString(R.string.download))
        compose.onNodeWithText(app.getString(R.string.download)).performScrollTo().assertIsDisplayed()
        screenshot("$name-details")
    }

    private fun click(text: Int) = compose.onNodeWithText(app.getString(text)).performClick()

    private fun clickIcon(label: Int) = compose.onNodeWithContentDescription(app.getString(label)).performClick()

    private fun typeInto(field: Int, text: String) =
        compose.onNodeWithContentDescription(app.getString(field)).performTextReplacement(text)

    private fun clickTab(label: Int) = app.getString(label).let {
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab) and (hasText(it) or hasContentDescription(it))).performClick()
    }

    /** Chooses from what appears when something is held. */
    private fun hold(name: String, action: Int) {
        compose.onNodeWithText(name).performTouchInput { longClick() }
        click(action)
    }

    private fun openSettings(page: Int) {
        clickIcon(R.string.settings)
        click(page)
    }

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
        waitFor { viewModel.navigator.listing != null }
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
        clickIcon(R.string.activity)
        waitForText(app.getString(R.string.state_restored))
        screenshot("activity")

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
        screenshot("add-menu")
        // The page offers it too.
        compose.onAllNodesWithText(app.getString(R.string.new_folder)).onLast().performClick()
        typeInto(R.string.name, "Holiday")
        click(R.string.ok)
        waitForText("Holiday")
        screenshot("explorer-list")

        // Move the photo into the folder, by way of the viewer and its details.
        compose.onNodeWithText("beach.jpg").performClick()
        compose.waitForIdle()
        screenshot("viewer")
        clickIcon(R.string.details)
        waitForText("800 × 600")
        screenshot("details")
        click(R.string.move)
        click(R.string.move_elsewhere)
        waitForText("Holiday")
        screenshot("move")
        compose.onNodeWithText("Holiday").performClick()
        // It is no longer in the place that the viewer was opened from.
        waitFor { viewModel.navigator.moving == null && viewModel.navigator.viewed == null }
        waitForText("notes.txt")
        compose.onNodeWithText("beach.jpg").assertDoesNotExist()
        compose.onNodeWithText("Holiday").performClick()
        waitForText("beach.jpg")
        screenshot("folder-list")
        viewModel.setGrid(true)
        compose.waitForIdle()
        screenshot("folder-grid")
        clickIcon(R.string.back)

        // Search reaches into folders.
        clickTab(R.string.search)
        screenshot("search")
        typeInto(R.string.search_hint, "BEA")
        waitForText("beach.jpg")
        compose.onNodeWithText("notes.txt").assertDoesNotExist()
        screenshot("search-results")
        clickTab(R.string.files)

        // Trash the folder and get it back.
        waitForText("Holiday")
        hold("Holiday", R.string.move_to_trash)
        click(R.string.trash)
        waitForText("Holiday")
        hold("Holiday", R.string.select)
        waitForText(app.getString(R.string.selected_count, 1))
        screenshot("trash")
        click(R.string.restore)
        waitForText(app.getString(R.string.empty_trash))
        clickIcon(R.string.back)
        waitForText("Holiday")

        // Delete the note for good.
        hold("notes.txt", R.string.move_to_trash)
        click(R.string.trash)
        waitForText("notes.txt")
        click(R.string.empty_trash_short)
        click(R.string.empty_trash_action)
        waitForText(app.getString(R.string.empty_trash))
        assertEquals(2, provider.size)
        drain()
        assertEquals(1, provider.size)
    }

    @Test
    fun choosesBetweenVersionsMadeOnTwoDevices() {
        val (viewModel, drain) = openExplorer()
        scope.launch { viewModel.jobs.collect {} }
        viewModel.addFile("plan.txt", "first".toByteArray(), "text/plain")
        waitForJobs(viewModel, 1)
        drain()
        waitForText("plan.txt")
        val account = (KoinPlatform.getKoin().get<StorageCoordinator>().status.value as StorageStatus.Ready).account
        val index = KoinPlatform.getKoin().get<FileIndex>()
        val first = viewModel.listing.value!!.files.single().version

        // Another device introduces itself and stores a version, not knowing of the one added here next.
        val tablet = DeviceId("33333333-3333-4333-8333-333333333333")
        val text = "from the tablet".toByteArray()
        val theirs = first.copy(
            id = VersionId("44444444-4444-4444-8444-444444444444"), deviceId = tablet, sizeBytes = text.size.toLong(),
            hash = ContentHash(text.toByteString().sha256().hex()), parents = listOf(first.id),
            createdAt = first.createdAt + 1.minutes,
        )
        provider.put(ObjectManifest(ManifestKind.OBJECT, theirs), text)
        val name = Change(tablet.value, "v.name", "Tablet", 1, tablet)
        val payload = JournalPayloadCodec.encode(JournalPayload(listOf(name)))
        provider.put(JournalRecord(tablet, 1, JournalRecord.Body.Inline(payload)), null)
        File(app.cacheDir, "edited.txt").writeText("from here")
        types[Uri.parse("content://test/edited.txt")] = "text/plain"
        viewModel.addVersion(viewModel.listing.value!!.files.single(), Uri.parse("content://test/edited.txt"))
        waitForJobs(viewModel, 2)
        drain()

        openSettings(R.string.devices)
        click(R.string.sync_now)
        waitForText("Tablet")
        waitForText(app.resources.getQuantityString(R.plurals.conflicts, 1, 1))
        screenshot("devices")
        compose.onNodeWithText(app.resources.getQuantityString(R.plurals.conflicts, 1, 1)).performClick()
        waitForText("plan.txt")
        screenshot("conflict-list")
        compose.onNodeWithText("plan.txt").performClick()
        waitForText(app.getString(R.string.conflict_explanation))
        screenshot("conflict")
        // Newest first: the tablet's, this device's, the original.
        compose.onAllNodesWithText(app.getString(R.string.use_version))[1].performScrollTo().performClick()
        waitForJobs(viewModel, 3)
        drain()
        waitFor { viewModel.details.value?.entry?.hasConflict == false }
        assertEquals("from here".length.toLong(), viewModel.details.value!!.entry.version.sizeBytes)
        assertEquals(4, runBlocking { index.versions(account.id, first.fileId) }.size)
    }

    @Test
    fun showsPhotosByMonthSharesThemAndCountsStorage() {
        val (viewModel, drain) = openExplorer()
        scope.launch { viewModel.jobs.collect {} }
        val times = listOf("2026:11:20 10:00:00", "2026:11:02 10:00:00", "2025:07:14 10:00:00")
        times.forEachIndexed { i, time ->
            val file = File(app.cacheDir, "p$i.jpg")
            val picture = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888)
                .apply { eraseColor(listOf(0xFF2E7D6B, 0xFFB5651D, 0xFF3F51B5)[i].toInt()) }
            file.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            ExifInterface(file).apply { setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, time) }.saveAttributes()
            viewModel.addFile("p$i.jpg", file.readBytes(), "image/jpeg")
        }
        viewModel.addFile("notes.txt", "hello".toByteArray(), "text/plain")
        waitForJobs(viewModel, 4)
        drain()
        waitForText("notes.txt")
        clickTab(R.string.photos)
        waitForText("November 2026")
        waitForText("July 2025")
        compose.onNodeWithText("notes.txt").assertDoesNotExist()
        compose.waitForIdle()
        screenshot("photos")
        click(R.string.select)
        waitForText(app.getString(R.string.selected_count, 0))
        compose.onAllNodesWithText(app.getString(R.string.select))[0].performClick()
        waitForText(app.getString(R.string.selected_count, 2))
        screenshot("photos-selected")
        clickIcon(R.string.share)
        repeat(2) {
            waitForJobs(viewModel, 5 + it)
            drain()
        }
        var shared: Intent? = null
        waitFor { shadowOf(app).nextStartedActivity?.let { shared = it } != null || shared != null }
        @Suppress("DEPRECATION")
        val send = shared!!.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND_MULTIPLE to "image/jpeg", send.action to send.type)
        assertEquals(2, send.clipData!!.itemCount)

        clickIcon(R.string.settings)
        screenshot("settings")
        click(R.string.storage)
        waitForText(app.getString(R.string.remote_estimate))
        screenshot("storage")
        clickIcon(R.string.back)
        click(R.string.appearance)
        click(R.string.theme_dark)
        screenshot("appearance")
        val koin = KoinPlatform.getKoin()
        assertEquals(ThemeMode.DARK, koin.get<Appearance>().look.value.mode)
        assertEquals(ThemeMode.DARK, Appearance(app).look.value.mode)
    }

    @Test
    fun importsAPhotosTakeout() {
        val (viewModel) = openExplorer()
        val parts = listOf(
            "takeout-001.zip" to mapOf("Takeout/Google Photos/Lisbon/tram.jpg" to "tram", "Takeout/Google Photos/Photos from 2019/tram.jpg" to "tram"),
            // The dates may be in another part than the photos.
            "takeout-002.zip" to listOf("Lisbon", "Photos from 2019").associate {
                "Takeout/Google Photos/$it/tram.jpg.supplemental-metadata.json" to """{"title":"tram.jpg","photoTakenTime":{"timestamp":"1560000000"}}"""
            },
        ).map { (name, files) ->
            ZipOutputStream(File(app.cacheDir, name).outputStream()).use { zip ->
                for ((path, text) in files) {
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(text.toByteArray())
                }
            }
            Uri.parse("content://test/$name")
        }
        openSettings(R.string.import_files)
        screenshot("import")
        click(R.string.import_photos)
        waitForText(app.getString(R.string.import_zip))
        screenshot("import-guide")
        backupViewModel().createZipImport(parts)
        waitForText(app.getString(R.string.import_start))
        typeInto(R.string.name, "Google")
        screenshot("import-new")
        click(R.string.import_start)
        waitForText(app.getString(R.string.remove_from_list), app.getString(R.string.stop))

        val koin = KoinPlatform.getKoin()
        val account = (koin.get<StorageCoordinator>().status.value as StorageStatus.Ready).account
        val profile = runBlocking { koin.get<BackupStore>().profiles(account.id).single() }
        assertTrue(WorkManager.getInstance(app).getWorkInfosForUniqueWork("backup-${profile.id.value}").get().isEmpty())
        val engine = koin.get<BackupEngine>()
        repeat(2) { assertEquals(DrainResult.Finished, runBlocking { engine.run(account, profile.id) }) }
        waitForText(app.resources.getQuantityString(R.plurals.imported, 1, 1))
        screenshot("import-list")
        val library = koin.get<FileLibrary>()
        val file = runBlocking { library.observeFiles(account.id, FileQuery(FileScope.Everywhere, limit = 9)).first() }.single()
        assertEquals("image/jpeg" to 1_560_000_000L, file.version.mimeType to file.version.modifiedAt?.epochSeconds)
        val path = runBlocking { library.observeDetails(account.id, file.id).first()!!.path.map { it.name } }
        assertEquals(listOf("Imports", "Google", "Google Photos", "Lisbon"), path)

        File(app.cacheDir, "takeout-002.zip").writeText("half")
        runBlocking { engine.run(account, profile.id) }
        click(R.string.history)
        waitForText(app.getString(R.string.zip_unreadable))
        screenshot("import-history")
        assertEquals(1, provider.size)
        assertTrue(viewModel.jobs.value.isNullOrEmpty())
    }

    @Test
    fun keepsAPhotoInTheVault() {
        val (viewModel, drain) = openExplorer()
        scope.launch { viewModel.jobs.collect {} }
        clickTab(R.string.vault)
        waitForText(app.getString(R.string.create_vault))
        typeInto(R.string.vault_password, "correct horse")
        typeInto(R.string.repeat_password, "correct horse")
        screenshot("vault-create")
        click(R.string.create_vault)
        waitForText(app.getString(R.string.keep_recovery_key))
        screenshot("vault-recovery-key")
        click(R.string.recovery_key_kept)
        click(R.string.next)
        waitForText(app.getString(R.string.empty_vault))

        val photo = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF2F7F6B.toInt()) }
        File(app.cacheDir, "id card.jpg").outputStream().use { photo.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        val uri = Uri.parse("content://test/id card.jpg")
        types[uri] = "image/jpeg"
        vaultViewModel!!.add(listOf(uri))
        waitForJobs(viewModel, 1)
        drain()
        waitForText("id card.jpg")
        assertTrue(viewModel.listing.value!!.files.isEmpty())
        compose.onNodeWithText("id card.jpg").performClick()
        waitForJobs(viewModel, 2)
        drain()
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasContentDescription("id card.jpg")).fetchSemanticsNodes().isNotEmpty()
        }
        screenshot("vault-photo")

        val vault = KoinPlatform.getKoin().get<VaultManager>()
        runBlocking { vault.lock() }
        waitForText(app.getString(R.string.vault_is_locked))
        compose.onNodeWithText("id card.jpg").assertDoesNotExist()
        typeInto(R.string.vault_password, "wrong password")
        click(R.string.unlock_vault)
        waitForText(app.getString(R.string.wrong_password))
        screenshot("vault-locked")
        typeInto(R.string.vault_password, "correct horse")
        click(R.string.unlock_vault)
        waitForText("id card.jpg")
        screenshot("vault")
    }

    @Test
    fun backsUpPhotosAndAFolder() {
        openExplorer()
        shadowOf(app).grantPermissions(*photoPermissions)
        val camera = arrayOf<Any?>("7", "Camera")
        DeviceFiles.photos += DeviceFiles.Photo(1, camera, "/sd/DCIM/Camera/one.jpg", "photo one")
        DeviceFiles.photos += DeviceFiles.Photo(2, camera, "/sd/DCIM/Camera/two.jpg", "photo two")
        DeviceFiles.photos += DeviceFiles.Photo(3, arrayOf("8", "Screenshots"), "/sd/Pictures/Screenshots/s.png", "screen")

        openSettings(R.string.backup)
        waitForText(app.getString(R.string.add_backup))
        click(R.string.add_backup)
        click(R.string.add_photos)
        waitForText("Camera (2)")
        screenshot("backup-albums")
        compose.onNodeWithText("Camera (2)").performClick()
        click(R.string.ok)
        val koin = KoinPlatform.getKoin()
        // The system's folder picker cannot run here, so its result is handed over directly.
        val tree = DocumentsContract.buildTreeDocumentUri("tree", "root")
        backupViewModel().addFolder(tree)
        waitForText("Papers")
        screenshot("backup-editor")
        click(R.string.save_backup)
        waitForText(app.getString(R.string.back_up_now))

        val account = (koin.get<StorageCoordinator>().status.value as StorageStatus.Ready).account
        val profile = runBlocking { koin.get<BackupStore>().profiles(account.id).single() }
        assertEquals(listOf("Camera", "Papers"), profile.sources.map { it.name })
        val works = WorkManager.getInstance(app).getWorkInfosForUniqueWork("backup-${profile.id.value}").get()
        assertEquals(NetworkType.UNMETERED, works.last().constraints.requiredNetworkType)
        val engine = koin.get<BackupEngine>()
        assertEquals(DrainResult.Finished, runBlocking { engine.run(account, profile.id) })
        waitForText(app.resources.getQuantityString(R.plurals.backed_up, 4, 4))
        assertEquals(4, provider.size)
        // The tree is gone, and so is a photo that was not backed up yet.
        DeviceFiles.photos += DeviceFiles.Photo(4, camera, "/sd/DCIM/Camera/bad.jpg", null)
        DeviceFiles.hasTree = false
        runBlocking { engine.run(account, profile.id) }
        waitForText(app.resources.getQuantityString(R.plurals.not_backed_up, 1, 1))
        screenshot("backup")
        compose.onNodeWithText(profile.name).performClick()
        screenshot("backup-profile")
        click(R.string.history)
        waitForText("bad.jpg")
        waitForText("Papers: " + app.getString(R.string.source_missing))
        screenshot("backup-history")
        assertEquals(4, provider.size)
        shadowOf(app).denyPermissions(*photoPermissions)
        val refused = runCatching { runBlocking { koin.get<DeviceScanner>().scan(profile.sources[0]) } }.exceptionOrNull()
        assertEquals(app.getString(R.string.source_no_access), (refused as SourceUnavailableException).message)
    }

    @Test
    fun saysWhatHappensToPhotosBeforeAskingForThem() {
        openExplorer()
        openSettings(R.string.backup)
        waitForText(app.getString(R.string.add_backup))
        click(R.string.add_backup)
        click(R.string.add_photos)
        waitForText(app.getString(R.string.photo_access_explanation))
        screenshot("photo-access")
        click(R.string.cancel)
        compose.onNodeWithText(app.getString(R.string.photo_access_explanation)).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.photos_no_access)).assertDoesNotExist()
    }

    @Test
    fun tellsAboutItselfAndSharesAReportWithoutSigningIn() {
        auth.state.value = AuthState.WaitPhoneNumber(sessionWasRevoked = false)
        show { SignInScreen() }
        screenshot("welcome")
        compose.onNodeWithText(app.getString(R.string.about)).performScrollTo().performClick()
        screenshot("about")
        click(R.string.privacy_policy)
        waitForText("runs no server")
        compose.onNodeWithText("Who else gets your data").performScrollTo().assertIsDisplayed()
        screenshot("privacy")
        clickIcon(R.string.back)
        click(R.string.licenses)
        waitForText("SQLCipher")
        screenshot("licenses")
        clickIcon(R.string.back)
        click(R.string.report_problem)
        waitForText("No crash recorded")
        screenshot("report")
        click(R.string.share_report)
        @Suppress("DEPRECATION")
        val send = shadowOf(app).nextStartedActivity.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertTrue("Storage: signed out" in send.getStringExtra(Intent.EXTRA_TEXT)!!)
        clickIcon(R.string.back)
        clickIcon(R.string.back)
        waitForText(app.getString(R.string.continue_with_telegram))
    }

    @Test
    fun goesBackThroughPlacesAndTabs() {
        val (viewModel) = openExplorer()
        val nav = viewModel.navigator
        assertFalse(nav.canGoBack)
        clickTab(R.string.search)
        typeInto(R.string.search_hint, "x")
        waitForText(app.getString(R.string.no_results))
        nav.stepBack()
        waitForText(app.getString(R.string.browse))
        nav.stepBack()
        assertEquals(Area.FILES, nav.area)
        click(R.string.favorites)
        waitForText(app.getString(R.string.empty_favorites))
        clickTab(R.string.photos)
        waitForText(app.getString(R.string.empty_photos))
        // The other tab kept its place.
        clickTab(R.string.files)
        waitForText(app.getString(R.string.empty_favorites))
        nav.stepBack()
        waitForText(app.getString(R.string.no_folders))
        assertFalse(nav.canGoBack)
    }

    /** A library someone could have, in the size that Google Play asks for. See docs/release/store.md. */
    @Test
    @Config(application = Application::class, sdk = [36], qualifiers = "w360dp-h640dp-xxhdpi")
    fun looksRightWithAFullLibrary() {
        val (viewModel, drain) = openExplorer()
        scope.launch { viewModel.jobs.collect {} }
        val months = listOf("2026:11", "2026:11", "2026:11", "2026:11", "2026:11", "2026:09", "2026:09", "2026:09", "2026:06", "2026:06", "2026:06", "2026:06")
        months.forEachIndexed { i, month ->
            val file = File(app.cacheDir, "IMG_${2041 - i}.jpg")
            file.outputStream().use { landscape(i).compress(Bitmap.CompressFormat.JPEG, 90, it) }
            ExifInterface(file).apply { setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "$month:${28 - i} 10:00:00") }.saveAttributes()
            viewModel.addFile(file.name, file.readBytes(), "image/jpeg")
        }
        val documents = mapOf("Lease agreement.pdf" to 482_113, "Insurance 2026.pdf" to 804_551, "Bicycle manual.pdf" to 910_020, "Recipes.txt" to 14_200)
        for ((name, size) in documents) {
            viewModel.addFile(name, ByteArray(size) { name[it % name.length].code.toByte() }, if (name.endsWith("pdf")) "application/pdf" else "text/plain")
        }
        waitForJobs(viewModel, months.size + documents.size)
        drain()
        listOf("Family", "House", "Travel").forEach(viewModel::createFolder)
        waitForText("Travel")
        waitFor { viewModel.listing.value?.files?.size == months.size + documents.size }
        compose.waitForIdle()
        screenshot("store-2-files")
        clickTab(R.string.photos)
        waitForText("November 2026")
        compose.waitForIdle()
        screenshot("store-1-photos")

        val koin = KoinPlatform.getKoin()
        val account = (koin.get<StorageCoordinator>().status.value as StorageStatus.Ready).account
        shadowOf(app).grantPermissions(*photoPermissions)
        val camera = arrayOf<Any?>("7", "Camera")
        for (i in 1L..9L) DeviceFiles.photos += DeviceFiles.Photo(i, camera, "/sd/DCIM/Camera/$i.jpg", "photo $i")
        openSettings(R.string.backup)
        waitForText(app.getString(R.string.add_backup))
        click(R.string.add_backup)
        click(R.string.add_photos)
        waitForText("Camera (9)")
        compose.onNodeWithText("Camera (9)").performClick()
        click(R.string.ok)
        click(R.string.save_backup)
        waitForText(app.getString(R.string.back_up_now))
        val profile = runBlocking { koin.get<BackupStore>().profiles(account.id).single() }
        runBlocking { koin.get<BackupEngine>().run(account, profile.id) }
        waitForText(app.resources.getQuantityString(R.plurals.backed_up, 9, 9))
        screenshot("store-3-backup")
        clickIcon(R.string.back)
        clickIcon(R.string.close)

        clickTab(R.string.vault)
        waitForText(app.getString(R.string.create_vault))
        screenshot("store-4-vault")
        clickTab(R.string.files)
        openSettings(R.string.storage)
        waitForText(app.getString(R.string.remote_estimate))
        screenshot("store-5-storage")
        assertEquals(months.size + documents.size + 9, provider.size)
    }

    /** Hills under a sky, different for each [seed]. */
    private fun landscape(seed: Int): Bitmap {
        val random = Random(seed * 7 + 3)
        val bitmap = Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val (high, low, ground) = listOf(
            Triple(0xFF7FB7D9, 0xFFF6E3C5, 0xFF2F6B57), Triple(0xFF2B3A67, 0xFFF08A5D, 0xFF2A2438),
            Triple(0xFF8EC9C0, 0xFFFDF6E3, 0xFF5B7B4A), Triple(0xFFE8A87C, 0xFFFBE8D3, 0xFF7A4B4B),
        )[seed % 4]
        paint.shader = LinearGradient(0f, 0f, 0f, 380f, high.toInt(), low.toInt(), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, 480f, 480f, paint)
        paint.shader = null
        paint.color = 0xCCFFF4D6.toInt()
        canvas.drawCircle(80f + random.nextInt(320), 90f + random.nextInt(90), 34f, paint)
        for (layer in 0..2) {
            paint.color = ColorUtils.blendARGB(low.toInt(), ground.toInt(), 0.45f + layer * 0.27f)
            val phase = random.nextFloat() * 6f
            val hills = Path().apply { moveTo(0f, 480f) }
            for (x in 0..480 step 8) hills.lineTo(x.toFloat(), 260f + layer * 65f + 38f * sin(x / (60f + layer * 25f) + phase))
            canvas.drawPath(hills.apply { lineTo(480f, 480f) }, paint)
        }
        return bitmap
    }

    /** The one on screen. */
    private fun backupViewModel(): BackupViewModel = lastBackupViewModel!!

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

    /** Stands in for the photo library, and for a folder "Papers" holding "a.txt" and "Old/b.txt". */
    class DeviceFiles : ContentProvider() {
        class Photo(val id: Long, val album: Array<Any?>, val path: String, val text: String?)

        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null

        override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? {
            val rows = MatrixCursor(p!!)
            if (uri.authority == "media") {
                if ("video" in uri.pathSegments) return rows
                for (photo in photos) {
                    if (a?.firstOrNull() != null && a[0] != photo.album[0]) continue
                    val name = photo.path.substringAfterLast('/')
                    rows.addRow(
                        if (p.size == 2) photo.album
                        else arrayOf<Any?>(photo.id, photo.path, name, "image/jpeg", photo.text?.length ?: 9, 1_700_000_000L),
                    )
                }
                return rows
            }
            require(hasTree)
            when (uri.pathSegments.last()) {
                "children" -> if (DocumentsContract.getDocumentId(uri) == "root") {
                    rows.addRow(arrayOf<Any?>("old", "Old", DocumentsContract.Document.MIME_TYPE_DIR, null, 1L))
                    rows.addRow(arrayOf<Any?>("a", "a.txt", "text/plain", 1L, 1L))
                } else {
                    rows.addRow(arrayOf<Any?>("b", "b.txt", "text/plain", 1L, 1L))
                }
                else -> rows.addRow(arrayOf<Any?>("Papers"))
            }
            return rows
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val name = uri.lastPathSegment!!
            val text = if (uri.authority == "media") photos.single { it.id == name.toLong() }.text else name
            val file = File(context!!.cacheDir, "device-$name").apply { writeText(text ?: throw FileNotFoundException("lost")) }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<String>?) = 0

        companion object {
            val photos = mutableListOf<Photo>()
            var hasTree = true
        }
    }

    private companion object {
        var vaultViewModel: VaultViewModel? = null
        var lastBackupViewModel: BackupViewModel? = null
        val types = mutableMapOf<Uri, String>()
    }
}
