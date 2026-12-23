package app.kuthuri.imports

import app.kuthuri.transfers.SourceFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant
import okio.Buffer
import okio.buffer
import okio.use

class ImportTest {
    private fun file(path: String, text: String = "content") = SourceFile(
        path, path.split('/').dropLast(1), path.substringAfterLast('/'), "x/y", text.length.toLong(), Instant.fromEpochSeconds(1),
    ) { Buffer().writeUtf8(text) }

    private fun sidecar(path: String, seconds: Long, title: String = "") =
        file(path, """{"title":"$title","description":"","photoTakenTime":{"timestamp":"$seconds","formatted":"x"},"url":"u"}""")

    /** Path to time, in seconds. */
    private fun read(vararg files: SourceFile) = ExportReader().read(files.toList())
        .associate { (it.folders + it.name).joinToString("/") to it.modifiedAt?.epochSeconds }

    @Test
    fun findsTheSidecarHoweverTakeoutNamedIt() {
        val long = "a".repeat(47)
        val g = "Takeout/Google Photos/Photos from 2019"
        val out = read(
            file("$g/old.jpg"), sidecar("$g/old.jpg.json", 10),
            file("$g/new.jpg"), sidecar("$g/new.jpg.supplemental-metadata.json", 11),
            file("$g/cut.jpg"), sidecar("$g/cut.jpg.supplemen.json", 12),
            file("$g/new(1).jpg"), sidecar("$g/new.jpg.supplemental-metadata(1).json", 13),
            file("$g/old(2).jpg"), sidecar("$g/old.jpg(2).json", 14),
            file("$g/new-edited.jpg"),
            file("$g/live.HEIC"), file("$g/live.MP4"), sidecar("$g/live.HEIC.json", 15),
            file("$g/$long.jpg"), sidecar("$g/${long.take(46)}.json", 16, "${long}bcd.jpg"),
            file("$g/own(3).jpg"), sidecar("$g/own(3).jpg.json", 17),
            file("$g/alone.jpg"), sidecar("$g/lost.jpg.json", 18),
        )
        val p = "Google Photos/Photos from 2019"
        assertEquals(
            mapOf(
                "$p/old.jpg" to 10L, "$p/new.jpg" to 11L, "$p/cut.jpg" to 12L, "$p/new(1).jpg" to 13L, "$p/old(2).jpg" to 14L,
                "$p/new-edited.jpg" to 11L, "$p/live.HEIC" to 15L, "$p/live.MP4" to 15L, "$p/${long}bcd.jpg" to 16L,
                "$p/own(3).jpg" to 17L, "$p/alone.jpg" to 1L, "$p/lost.jpg.json" to 1L,
            ),
            out,
        )
    }

    @Test
    fun aPhotoInAnAlbumIsNotRepeatedInItsYear() {
        val (year, album) = "T/Photos from 2019" to "T/Trip 2019"
        val out = read(
            file("$year/a.jpg"), sidecar("$year/a.jpg.json", 10), file("$album/a.jpg"), sidecar("$album/a.jpg.json", 10),
            // The same name, but another photo.
            file("$year/b.jpg", "one"), sidecar("$year/b.jpg.json", 10), file("$album/b.jpg", "other"), sidecar("$album/b.jpg.json", 10),
            file("$year/c.jpg"), sidecar("$year/c.jpg.json", 10), file("$album/c.jpg"), sidecar("$album/c.jpg.json", 11),
            file("$album/metadata.json", """{"title":"Trip 2019"}"""),
        )
        assertEquals(
            setOf("$year/b.jpg", "$year/c.jpg", "$album/a.jpg", "$album/b.jpg", "$album/c.jpg", "$album/metadata.json"), out.keys,
        )
    }

    @Test
    fun readsATelegramExport() {
        val single = """{"name":"Mum / Dad","type":"personal_chat","messages":[
            {"id":1,"type":"message","date":"2020","date_unixtime":"20","text":["a",{"type":"bold","text":"b"}],"photo":"photos/p.jpg","width":1},
            {"id":2,"date_unixtime":"21","file":"files/x_1.pdf","file_name":"tax.pdf","mime_type":"application/pdf","thumbnail":"files/x_1.pdf_thumb.jpg"},
            {"id":3,"date_unixtime":"22","file":"(File not included. Change data exporting settings to download.)"}]}"""
        val out = read(
            file("Export/result.json", single), file("Export/photos/p.jpg"), file("Export/files/x_1.pdf"),
            file("Export/files/x_1.pdf_thumb.jpg"), file("Export/files/unknown.bin"),
        )
        assertEquals(
            mapOf(
                "Export/result.json" to 1L, "Export/Mum / Dad/p.jpg" to 20L, "Export/Mum / Dad/tax.pdf" to 21L,
                "Export/files/unknown.bin" to 1L,
            ),
            out,
        )
        val all = """{"about":"x","chats":{"about":"y","list":[{"name":null,"messages":[{"date_unixtime":"30","photo":"chats/chat_1/photos/p.jpg"}]}]}}"""
        assertEquals(30L, read(file("result.json", all), file("chats/chat_1/photos/p.jpg"))["Chat/p.jpg"])
    }

    @Test
    fun otherFilesAreLeftAlone() {
        val files = arrayOf(file("a/result.json", "not json"), file("a/data.json", """{"x":1}"""), file("a/b.txt"))
        assertEquals(files.map { it.key }.toSet(), read(*files).keys)
    }

    private fun zip(vararg entries: Pair<String, String>) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            for ((name, text) in entries) {
                zip.putNextEntry(ZipEntry(name).apply { time = 1_600_000_000_000 })
                zip.write(text.encodeToByteArray())
            }
        }
    }.toByteArray()

    private fun open(file: File) = ZipArchive(ChannelFileHandle(FileInputStream(file).channel)) { "type of $it" }

    private fun open(bytes: ByteArray) = open(File.createTempFile("test", ".zip").apply {
        deleteOnExit()
        writeBytes(bytes)
    })

    private fun SourceFile.text() = open().buffer().use { it.readUtf8() }

    @Test
    fun readsZipFilesWithoutTrustingThem() {
        val text = "hello ".repeat(1_000)
        val bytes = zip("dir/" to "", "dir/été.txt" to text, "../../etc/passwd" to "x", "/abs\\win.txt" to "y")
        open(bytes).use { archive ->
            val files = archive.files("0/")
            assertEquals(listOf("dir/été.txt", "etc/passwd", "abs/win.txt"), files.map { (it.folders + it.name).joinToString("/") })
            val first = files.first()
            assertEquals(text, first.text())
            assertEquals(listOf<Any?>(6_000L, 1_600_000_000L, "type of été.txt"), listOf(first.sizeBytes, first.modifiedAt?.epochSeconds, first.mimeType))
        }
        assertFailsWith<IOException> { open(bytes.copyOf(bytes.size / 2)) }
        assertFailsWith<IOException> { open("no zip".encodeToByteArray()) }
        // A changed byte in stored content, which nothing else would notice.
        val stored = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.setLevel(0)
                zip.putNextEntry(ZipEntry("a"))
                zip.write("precious".encodeToByteArray())
            }
        }.toByteArray()
        stored[String(stored, Charsets.ISO_8859_1).indexOf("precious")] = 'P'.code.toByte()
        open(stored).use { archive -> assertFailsWith<IOException> { archive.files("").single().text() } }
    }

    /** Archives by another program: more files than the original format allows, and a password. */
    @Test
    fun readsWhatOtherProgramsWrite() {
        val dir = createTempDirectory("zip").toFile()
        try {
            val script = """
import zipfile, sys
with zipfile.ZipFile(sys.argv[1] + '/many.zip', 'w', zipfile.ZIP_DEFLATED) as z:
    for i in range(70000): z.writestr('d/%d.txt' % i, 'n%d' % i)
    z.comment = b'a comment'
with zipfile.ZipFile(sys.argv[1] + '/large.zip', 'w') as z:
    with z.open('streamed.bin', 'w', force_zip64=True) as f: f.write(b'x' * 100000)
with zipfile.ZipFile(sys.argv[1] + '/lzma.zip', 'w', zipfile.ZIP_LZMA) as z: z.writestr('a', 'text')
""".trim()
            val python = try {
                ProcessBuilder("python3", "-c", script, dir.path).inheritIO().start().waitFor()
            } catch (_: IOException) {
                return println("Skipped: needs python3")
            }
            assertEquals(0, python)
            open(File(dir, "many.zip")).use { archive ->
                val files = archive.files("")
                assertEquals(70_000, files.size)
                assertEquals("n69999", files.last().text())
            }
            open(File(dir, "large.zip")).use { assertEquals(100_000, it.files("").single().text().length) }
            open(File(dir, "lzma.zip")).use { archive -> assertFailsWith<IOException> { archive.files("").single().text() } }
            val locked = zip("a" to "secret")
            // The flag for encryption, in the directory.
            locked[String(locked, Charsets.ISO_8859_1).indexOf("PK\u0001\u0002") + 8] = 9
            open(locked).use { archive -> assertFailsWith<IOException> { archive.files("").single().text() } }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun neverCrashesOnDamage() {
        val good = zip("dir/a.txt" to "hello ".repeat(50), "b" to "x")
        val random = Random(1)
        repeat(3_000) {
            val bytes = good.copyOf()
            repeat(1 + random.nextInt(4)) { bytes[random.nextInt(bytes.size)] = random.nextInt().toByte() }
            try {
                open(bytes).use { archive -> archive.files("").forEach { it.text() } }
            } catch (_: IOException) {
                // The only thing callers expect.
            }
        }
    }

    /** An export can be cut short or altered, and a ZIP can be made to do harm. */
    @Test
    fun damagedArchivesOnlyEverFailAsUnreadable() {
        val directory = createTempDirectory("zip").toFile()
        try {
            val good = ByteArrayOutputStream().also { out ->
                ZipOutputStream(out).use { zip ->
                    for (name in listOf("a/b.txt", "../../c.txt", "result.json")) {
                        zip.putNextEntry(ZipEntry(name))
                        zip.write("""{"name":"x","messages":[{"id":1,"file":"a/b.txt"}]}""".toByteArray())
                        zip.closeEntry()
                    }
                }
            }.toByteArray()
            val random = Random(3)
            var readable = 0
            repeat(3_000) {
                val bytes = good.copyOf(if (it % 5 == 0) random.nextInt(good.size) else good.size)
                repeat(random.nextInt(1, 5)) { if (bytes.isNotEmpty()) bytes[random.nextInt(bytes.size)] = random.nextInt().toByte() }
                val file = File(directory, "x.zip").apply { writeBytes(bytes) }
                try {
                    ZipArchive(ChannelFileHandle(FileInputStream(file).channel)) { "x/y" }.use { archive ->
                        for (source in ExportReader().read(archive.files(""))) {
                            assertEquals(emptyList(), source.folders.filter { it == ".." })
                            source.open().buffer().use { it.request(10_000_000) }
                        }
                    }
                    readable++
                } catch (_: IOException) {
                    // What callers expect.
                }
            }
            println("$readable of 3000 damaged archives were still readable")
        } finally {
            directory.deleteRecursively()
        }
    }
}
