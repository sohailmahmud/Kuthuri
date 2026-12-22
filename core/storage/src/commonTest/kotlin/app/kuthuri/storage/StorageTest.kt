package app.kuthuri.storage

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
            Instant.fromEpochMilliseconds(5),
            DeviceId("33333333-3333-4333-8333-333333333333"),
        )
        val text = ManifestCodec.encode(tombstone)
        assertEquals(tombstone, ManifestCodec.decode(text))
        assertNull(ManifestCodec.decode(text.replace("22222222-2222", "not-a-uuid")))
        assertNull(ManifestCodec.decode(text.replace("\"v\":1", "\"v\":2")))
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
        ManifestCodec.encode(manifest("x".repeat(255)))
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
