package app.kuthuri.storage

import app.kuthuri.domain.Change
import app.kuthuri.domain.ContentHash
import app.kuthuri.domain.DeviceId
import app.kuthuri.domain.FileId
import app.kuthuri.domain.FileVersion
import app.kuthuri.domain.MediaInfo
import app.kuthuri.domain.VersionId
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
import okio.SYSTEM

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
