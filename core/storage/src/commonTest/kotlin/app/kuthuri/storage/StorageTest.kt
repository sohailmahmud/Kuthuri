package app.kuthuri.storage

import app.kuthuri.domain.Change
import app.kuthuri.domain.ContentHash
import app.kuthuri.domain.DeviceId
import app.kuthuri.domain.FileId
import app.kuthuri.domain.FileVersion
import app.kuthuri.domain.MediaInfo
import app.kuthuri.domain.VersionId
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import okio.Buffer
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import okio.GzipSink
import okio.SYSTEM
import okio.buffer
import okio.use

class StorageTest {
    private fun manifest(name: String) = ObjectManifest(
        ManifestKind.OBJECT,
        FileVersion(
            id = VersionId("11111111-1111-4111-8111-111111111111"),
            fileId = FileId("22222222-2222-4222-8222-222222222222"),
            name = name,
            mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            hash = ContentHash("a".repeat(64)),
            sizeBytes = 2_000_000_000,
            modifiedAt = Instant.fromEpochMilliseconds(1_700_000_000_000),
            createdAt = Instant.fromEpochMilliseconds(1_800_000_000_123),
            deviceId = DeviceId("33333333-3333-4333-8333-333333333333"),
            media = MediaInfo(Instant.fromEpochMilliseconds(1_700_000_000_000), 12_000, 9_000, 36_000_000.milliseconds),
        ),
    )

    @Test
    fun readsManifestsWrittenBeforeMediaDetailsExisted() {
        val plain = manifest("a").let { it.copy(version = it.version.copy(media = null)) }
        val text = ManifestCodec.encode(plain)
        assertTrue("\"x\"" !in text)
        assertEquals(plain, ManifestCodec.decode(text))
    }

    @Test
    fun roundTripsTombstones() {
        val tombstone = Tombstone(
            FileId("22222222-2222-4222-8222-222222222222"),
            // As many as one may list.
            (100 until 100 + Tombstone.MAX_VERSIONS).map { VersionId("11111111-1111-4111-8111-111111111$it") }.toSet(),
            Instant.fromEpochMilliseconds(5),
            DeviceId("33333333-3333-4333-8333-333333333333"),
        )
        val text = ManifestCodec.encode(tombstone)
        assertEquals(tombstone, ManifestCodec.decode(text))
        assertNull(ManifestCodec.decode(text.replace("22222222-2222", "not-a-uuid")))
        assertNull(ManifestCodec.decode(text.replace("\"v\":1", "\"v\":2")))
    }

    @Test
    fun roundTripsJournalRecordsUpToTheInlineLimit() {
        val device = DeviceId("33333333-3333-4333-8333-333333333333")
        val inline = JournalRecord.Body.Inline(ByteArray(JournalRecord.MAX_INLINE_BYTES) { it.toByte() }.toByteString())
        for (record in listOf(
            JournalRecord(device, Long.MAX_VALUE, inline),
            JournalRecord(device, 0, JournalRecord.Body.Attached(ContentHash("a".repeat(64)), 5_000_000)),
        )) {
            assertEquals(record, ManifestCodec.decode(ManifestCodec.encode(record)))
        }
    }

    @Test
    fun journalPayloadsRoundTripAndDamageIsRefused() {
        val id = "22222222-2222-4222-8222-222222222222"
        val device = DeviceId("33333333-3333-4333-8333-333333333333")
        fun payload(id: String, stamp: Long) =
            JournalPayload(listOf(Change(id, "f.name", "কুঠুরি \u2028", stamp, device)), mapOf(device to 7))
        val bytes = JournalPayloadCodec.encode(payload(id, 5))
        assertEquals(payload(id, 5), JournalPayloadCodec.decode(bytes))
        assertNull(JournalPayloadCodec.decode(bytes.substring(0, bytes.size - 12)))
        assertNull(JournalPayloadCodec.decode("junk".encodeUtf8()))
        assertNull(JournalPayloadCodec.decode(JournalPayloadCodec.encode(payload("../x", 5))))
        assertNull(JournalPayloadCodec.decode(JournalPayloadCodec.encode(payload(id, Long.MAX_VALUE))))
    }

    @Test
    fun roundTripsNamesThatMessagingServicesWouldAlter() {
        for (name in listOf("a.txt", "কুঠুরি.pdf", "\"q\"\\ \n x", "e\u0301\u200E\u2028.jpg", "👩‍👩‍👧.png", "")) {
            val text = ManifestCodec.encode(manifest(name))
            assertTrue(text.all { it.code < 128 })
            assertEquals(manifest(name), ManifestCodec.decode(text))
        }
    }

    @Test
    fun longestFileSystemNameFits() {
        val longest = manifest("x".repeat(255))
        val merged = longest.version.copy(parents = List(4) { VersionId("11111111-1111-4111-8111-111111111111") })
        assertEquals(longest.copy(version = merged), ManifestCodec.decode(ManifestCodec.encode(longest.copy(version = merged))))
        assertFailsWith<StorageException.Rejected> { ManifestCodec.encode(manifest("x".repeat(700))) }
    }

    @Test
    fun rejectsForeignMalformedAndHostileText() {
        val good = ManifestCodec.encode(manifest("a"))
        assertNotNull(ManifestCodec.decode(good))
        for (bad in listOf(
            "",
            "hello",
            "#kuthuri\n{}",
            "#kuthuri\nnot json",
            good.dropLast(1),
            good.replace("\"v\":1", "\"v\":2"),
            good.replace("\"k\":\"o\"", "\"k\":\"z\""),
            good.replace("11111111-1111-4111-8111-111111111111", "../../databases/index"),
            good.replace("a".repeat(64), "A".repeat(64)),
            good.replace("\"s\":2000000000", "\"s\":-1"),
        )) {
            assertNull(ManifestCodec.decode(bad), bad)
        }
    }

    /** Whatever is in the channel, reading it must not stop the app: it would fail again at every start. */
    @Test
    fun randomDamageNeverThrows() {
        val random = Random(7)
        val device = DeviceId("33333333-3333-4333-8333-333333333333")
        val texts = listOf(
            ManifestCodec.encode(manifest("a.txt")),
            ManifestCodec.encode(Tombstone(manifest("a").version.fileId, setOf(manifest("a").version.id), Instant.fromEpochMilliseconds(5), device)),
            ManifestCodec.encode(JournalRecord(device, 5, JournalRecord.Body.Inline("abc".encodeUtf8()))),
        )
        val pieces = listOf("null", "-1", "9".repeat(30), "1e400", "[", "{", "\"", "\\ud800", "\u0000", "true", "[".repeat(3_000), "0")
        repeat(30_000) {
            val text = StringBuilder(texts[it % texts.size])
            repeat(random.nextInt(1, 4)) {
                val at = random.nextInt(9, text.length)
                val end = minOf(text.length, at + random.nextInt(0, 12))
                text.setRange(at, end, if (random.nextBoolean()) pieces.random(random) else random.nextInt(32, 127).toChar().toString())
            }
            ManifestCodec.decode(text.toString())
        }

        val change = Change(manifest("a").version.fileId.value, "f.name", "name", 5, device)
        val payload = JournalPayloadCodec.encode(JournalPayload(List(20) { change.copy(stamp = it.toLong()) })).toByteArray()
        repeat(20_000) {
            val damaged = payload.copyOf(if (it % 4 == 0) random.nextInt(payload.size) else payload.size)
            repeat(random.nextInt(0, 4)) { if (damaged.isNotEmpty()) damaged[random.nextInt(damaged.size)] = random.nextInt().toByte() }
            JournalPayloadCodec.decode(damaged.toByteString())
        }
        // Text that is damaged but compressed correctly, which the checksum lets through.
        for (piece in pieces + listOf("{}", "{\"c\":[{}]}", "{\"c\":[],\"q\":{\"x\":1}}", "")) {
            val out = Buffer()
            GzipSink(out).buffer().use { it.writeUtf8(piece) }
            assertNull(JournalPayloadCodec.decode(out.readByteString()), piece)
        }
    }

    @Test
    fun hashesWhatItWrites() {
        val target = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kuthuri-hash-test"
        val copy = FileSystem.SYSTEM.copyHashing(Buffer().writeUtf8("abc"), target)
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", copy.hash.hex)
        assertEquals(3, copy.sizeBytes)
        assertEquals("abc", FileSystem.SYSTEM.read(target) { readUtf8() })
        FileSystem.SYSTEM.delete(target)
    }
}
