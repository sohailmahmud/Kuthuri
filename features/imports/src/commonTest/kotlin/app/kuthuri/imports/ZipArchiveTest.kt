package app.kuthuri.imports

import app.kuthuri.testing.temporaryDirectory
import app.kuthuri.transfers.SourceFile
import kotlin.io.encoding.Base64
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okio.FileSystem
import okio.IOException
import okio.buffer
import okio.use

/** On every platform. Archives by other programs are in ImportTest, which needs a JVM. */
class ZipArchiveTest {
    private val directory = temporaryDirectory()
    private val good = Base64.decode(ARCHIVE)

    @AfterTest
    fun cleanUp() = FileSystem.SYSTEM.deleteRecursively(directory)

    private fun open(bytes: ByteArray): ZipArchive {
        val path = directory / "test.zip"
        FileSystem.SYSTEM.write(path) { write(bytes) }
        return ZipArchive(FileSystem.SYSTEM.openReadOnly(path)) { "x/y" }
    }

    private fun SourceFile.text() = open().buffer().use { it.readUtf8() }

    @Test
    fun readsFiles() = open(good).use { archive ->
        val files = archive.files("")
        assertEquals(listOf("dir/été.txt", "plain.txt"), files.map { (it.folders + it.name).joinToString("/") })
        assertEquals(listOf("hello ".repeat(200), "precious"), files.map { it.text() })
        // 12:26:40 on 13 September 2020, wherever this runs.
        assertTrue(abs(files.first().modifiedAt!!.epochSeconds - 1_600_000_000) <= 14 * 3_600)
    }

    @Test
    fun onlyAcceptsTimesThatExist() {
        assertNull(localTime(2021, 2, 29, 0, 0, 0))
        assertNull(localTime(2021, 0, 0, 0, 0, 0))
        assertNull(localTime(2021, 1, 1, 24, 0, 0))
        assertEquals(86_400, localTime(2021, 1, 2, 3, 4, 6)!!.epochSeconds - localTime(2021, 1, 1, 3, 4, 6)!!.epochSeconds)
    }

    @Test
    fun damageOnlyEverMakesItUnreadable() {
        val random = Random(5)
        repeat(3_000) { round ->
            val bytes = good.copyOf(if (round % 5 == 0) random.nextInt(good.size) else good.size)
            repeat(random.nextInt(1, 5)) { if (bytes.isNotEmpty()) bytes[random.nextInt(bytes.size)] = random.nextInt().toByte() }
            try {
                open(bytes).use { archive -> archive.files("").forEach { it.text() } }
            } catch (_: IOException) {
                // What callers expect.
            }
        }
        // The first byte of the first file's own header.
        val changed = good.copyOf().also { it[0] = 0 }
        assertFailsWith<IOException> { open(changed).use { archive -> archive.files("").forEach { it.text() } } }
    }

    private companion object {
        const val ARCHIVE =
            "UEsDBBQAAAgIAFRjLVFFRJ9oEgAAALAEAAANAAAAZGlyL8OpdMOpLnR4dMtIzcnJV8gYJUfJUXKUHPQkAFBLAwQUAAAAAABUYy1R" +
            "LoXPqggAAAAIAAAADAAAAC4uL3BsYWluLnR4dHByZWNpb3VzUEsDBBQAAAAAAFRjLVEAAAAAAAAAAAAAAAAEAAAAZGlyL1BLAQIU" +
            "AxQAAAgIAFRjLVFFRJ9oEgAAALAEAAANAAAAAAAAAAAAAACAAQAAAABkaXIvw6l0w6kudHh0UEsBAhQDFAAAAAAAVGMtUS6Fz6oI" +
            "AAAACAAAAAwAAAAAAAAAAAAAAIABPQAAAC4uL3BsYWluLnR4dFBLAQIUAxQAAAAAAFRjLVEAAAAAAAAAAAAAAAAEAAAAAAAAAAAA" +
            "AACAAW8AAABkaXIvUEsFBgAAAAADAAMApwAAAJEAAAAAAA=="
    }
}
