@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package app.kuthuri.shared

import app.kuthuri.domain.BackupSource
import app.kuthuri.domain.SourceId
import app.kuthuri.domain.SourceKind
import app.kuthuri.testing.temporaryDirectory
import app.kuthuri.transfers.SourceUnavailableException
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.buffer
import okio.use

/** Needs a simulator. The photo library needs the user's permission, so it can only be tested by hand. */
class AppleAdaptersTest {
    private val directory = temporaryDirectory()
    private val files = FileSystem.SYSTEM

    @AfterTest
    fun cleanUp() = files.deleteRecursively(directory)

    @Test
    fun readsAFolderThatWasPicked() = runBlocking {
        files.createDirectories(directory / "picked/sub")
        files.write(directory / "picked/a.txt") { writeUtf8("one") }
        files.write(directory / "picked/sub/b.heic") { writeUtf8("two") }
        val scanner = AppleSourceScanner(PhotoLibrary(directory / "photos"), Dispatchers.IO)
        val locator = assertNotNull(AppleSourceScanner.locator((directory / "picked").toUrl()))
        val source = BackupSource(SourceId("s"), SourceKind.FOLDER, locator, "picked")
        val found = scanner.scan(source).sortedBy { it.key }
        assertEquals(listOf("a.txt", "sub/b.heic"), found.map { it.key })
        assertEquals(listOf("text/plain", "image/heic"), found.map { it.mimeType })
        assertEquals(listOf<Any?>(listOf("sub"), 3L), listOf(found[1].folders, found[1].sizeBytes))
        assertEquals("two", found[1].open().buffer().use { it.readUtf8() })
        scanner.release()
        files.deleteRecursively(directory / "picked")
        assertFailsWith<SourceUnavailableException> { scanner.scan(source) }
        assertFailsWith<SourceUnavailableException> { scanner.scan(source.copy(locator = "AAAA")) }
        Unit
    }

    @Test
    fun keepsACopyUntilItHasBeenRead() = runBlocking {
        val copies = listOf("a.txt", "b.txt").map { directory / it }
        copies.forEach { file -> files.write(file) { writeUtf8(file.name) } }
        val read = mutableListOf<String>()
        picked(copies.map { it.toUrl() }, areCopies = true).collect { source ->
            delay(50) // Long enough for the next one to be prepared too early.
            read += source.open().buffer().use { it.readUtf8() }
        }
        assertEquals(listOf("a.txt", "b.txt"), read)
        assertTrue(copies.none(files::exists))
    }

    @Test
    fun describesAPhotoAndMakesAPreview() {
        val photo = directory / "photo.jpg"
        files.write(photo) { write(Base64.decode(PHOTO)) }
        val preview = directory / "preview.jpg"
        val media = assertNotNull(AppleMediaInspector().inspect(photo, "image/jpeg", preview))
        // Lying on its side: 640 by 480 pixels, shown as 480 by 640.
        assertEquals(480 to 640, media.width to media.height)
        assertEquals(Instant.parse("2020-09-13T12:26:40Z"), media.takenAt)
        val small = assertNotNull(AppleMediaInspector().inspect(preview, "image/jpeg", directory / "again.jpg"))
        assertEquals(240 to 320, small.width to small.height)
    }

    @Test
    fun damagedMediaIsNotAnError() {
        val broken = directory / "broken"
        files.write(broken) { writeUtf8("nothing") }
        for (type in listOf("image/jpeg", "video/mp4", "text/plain")) {
            assertNull(AppleMediaInspector().inspect(broken, type, directory / "preview.jpg"))
        }
        assertTrue(!files.exists(directory / "preview.jpg"))
    }

    /** A test without an app around it has no Keychain on some systems. */
    @Test
    fun keepsSecrets() {
        val name = "test-$directory"
        val secret = try {
            KeychainSecretStore().getOrCreate(name)
        } catch (e: IllegalStateException) {
            return println("Skipped: ${e.message}")
        }
        assertEquals(32, secret.size)
        assertContentEquals(secret, KeychainSecretStore().getOrCreate(name))
        assertTrue(!secret.contentEquals(KeychainSecretStore().getOrCreate("$name-2")))
    }

    private companion object {
        const val PHOTO =
            "/9j/4AAQSkZJRgABAQAAAQABAAD/4QBoRXhpZgAATU0AKgAAAAgAAgESAAMAAAABAAYAAIdpAAQAAAABAAAAJgAAAAAAApADAAIA" +
            "AAAUAAAARJARAAIAAAAHAAAAWAAAAAAyMDIwOjA5OjEzIDE0OjI2OjQwACswMjowMAAA/9sAQwBQNzxGPDJQRkFGWlVQX3jIgnhu" +
            "bnj1r7mRyP///////////////////////////////////////////////////8AACwgB4AKAAQERAP/EABUAAQEAAAAAAAAAAAAA" +
            "AAAAAAAB/8QAFBABAAAAAAAAAAAAAAAAAAAAAP/aAAgBAQAAPwCAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA//9k="
    }
}
