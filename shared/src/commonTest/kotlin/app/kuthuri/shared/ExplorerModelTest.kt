@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package app.kuthuri.shared

import androidx.lifecycle.viewModelScope
import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.AuthState
import app.kuthuri.domain.FileSort
import app.kuthuri.domain.Folder
import app.kuthuri.domain.FolderId
import app.kuthuri.domain.Selection
import app.kuthuri.transfers.Device
import app.kuthuri.transfers.FakeCloud
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.transfers.StorageStatus
import app.kuthuri.transfers.test
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain

/** Also lets work in the background go on, which advanceUntilIdle does not wait for. */
private fun TestScope.settle() {
    advanceTimeBy(1_000)
    runCurrent()
}

class ExplorerModelTest {
    private object SignedIn : AuthGateway {
        override val state = MutableStateFlow<AuthState>(AuthState.Ready)
        override suspend fun submitPhoneNumber(phoneNumber: String) = Unit
        override suspend fun submitCode(code: String) = Unit
        override suspend fun submitPassword(password: String) = Unit
        override suspend fun submitEmailAddress(address: String) = Unit
        override suspend fun submitEmailCode(code: String) = Unit
        override suspend fun requestQrSignIn() = Unit
        override suspend fun signOut() = Unit
    }

    private class Settings : ViewSettings {
        override var sort = FileSort.NAME
        override var grid = false
    }

    private class App(private val scope: TestScope, cloud: FakeCloud) {
        val device = Device(scope, cloud, "phone")
        private val coordinator = StorageCoordinator(SignedIn, device.provider, device.store, device.sync, device.clock)
        /** Off to leave downloads waiting. */
        var isOnline = true
        val model = ExplorerModel(
            SignedIn, coordinator, device.library, device.store, device.engine, device.previews, device.sync, device.journal, Settings(),
            startWithPhotos = false,
        ) { if (isOnline) scope.backgroundScope.launch { device.engine.drain(device.account()) } }

        suspend fun start() {
            coordinator.start(scope.backgroundScope)
            coordinator.status.first { it is StorageStatus.Ready }
            for (flow in listOf(model.listing, model.allFolders, model.counts)) scope.backgroundScope.launch { flow.collect {} }
            scope.settle()
        }

        fun shown(): Pair<List<String>, List<String>> {
            scope.settle()
            val listing = assertNotNull(model.listing.value)
            assertEquals(model.state.value.toQuery(), listing.query)
            return listing.folders.map { it.name } to listing.files.map { it.name }
        }

        suspend fun file(name: String) = device.files().first { it.name == name }
        suspend fun jobs() = device.store.observeJobs(device.account().id).first()
    }

    private fun run(block: suspend TestScope.(App) -> Unit) = test { cloud ->
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val app = App(this, cloud)
        try {
            app.start()
            block(app)
        } finally {
            app.model.viewModelScope.cancel()
            settle()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun findsFoldersByNameAndOpeningOneEndsTheSearch() = run { app ->
        app.model.createFolder("Holidays", null)
        settle()
        val holidays = assertNotNull(app.model.allFolders.value).single()
        app.model.createFolder("Sylt holiday", holidays.id)
        app.device.upload("holiday list", "x")
        app.model.setSearch("HOLI")
        assertEquals(listOf("Holidays", "Sylt holiday") to listOf("holiday list"), app.shown())
        app.model.setSearch("sylt holiday")
        assertEquals(listOf("Sylt holiday") to emptyList(), app.shown())
        app.model.open(holidays.id)
        assertEquals(listOf("Sylt holiday") to emptyList(), app.shown())
    }

    @Test
    fun recentShowsTheNewestFilesOfAllFolders() = run { app ->
        app.device.upload("a", "1")
        testScheduler.advanceTimeBy(1_000)
        app.device.upload("b", "2")
        app.model.open(LibraryTab.RECENT)
        assertEquals(emptyList<String>() to listOf("b", "a"), app.shown())
    }

    @Test
    fun movesAndCopiesWithoutPickingUp() = run { app ->
        app.model.createFolder("Target", null)
        app.device.upload("a", "1")
        settle()
        val target = assertNotNull(app.model.allFolders.value).single().id
        app.model.put(Selection(setOf(app.file("a").id)), target, isCopy = true)
        assertEquals(listOf("Target") to listOf("a"), app.shown())
        assertEquals(1, app.model.counts.value?.inFolder?.get(target))
        app.model.put(Selection(setOf(app.device.files().first { it.folderId == null }.id)), target, isCopy = false)
        assertEquals(listOf("Target") to emptyList(), app.shown())
        assertEquals(2, app.model.counts.value?.inFolder?.get(target))
    }

    @Test
    fun whatWasOnlyLookedAtIsNotKept() = run { app ->
        app.device.upload("a", "1")
        app.device.upload("b", "2")
        val kept = app.device.restore(app.file("b"))
        val before = app.jobs().size
        val a = assertNotNull(app.model.original(app.file("a").version))
        assertEquals("1", app.device.fs.read(a) { readUtf8() })
        assertNotNull(app.model.original(app.file("b").version))
        app.model.stopLooking()
        settle()
        assertFalse(app.device.fs.exists(a))
        assertEquals(before, app.jobs().size)
        assertEquals("2", app.device.restoredText(kept))
    }

    @Test
    fun lookingAwayEndsTheDownload() = run { app ->
        app.device.upload("a", "1")
        app.isOnline = false
        val version = app.file("a").version
        val before = app.jobs().size
        val looking = async { app.model.original(version) }
        runCurrent()
        assertEquals(before + 1, app.jobs().size)
        looking.cancel()
        settle()
        assertEquals(before, app.jobs().size)
    }

    @Test
    fun foldersFormATree() {
        fun folder(id: String, parent: String?) = Folder(FolderId(id), parent?.let(::FolderId), id)
        val all = listOf(folder("a", null), folder("b", "a"), folder("c", null), folder("d", "b"))
        assertEquals(listOf("a" to 0, "b" to 1, "d" to 2, "c" to 0), all.asTree().map { it.folder.name to it.depth })
        assertEquals(listOf("a", "c"), all.asTree(except = setOf(FolderId("b"))).map { it.folder.name })
        assertTrue(emptyList<Folder>().asTree().isEmpty())
    }
}
