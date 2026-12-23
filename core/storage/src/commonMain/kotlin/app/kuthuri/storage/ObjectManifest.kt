package app.kuthuri.storage

import app.kuthuri.domain.ContentHash
import app.kuthuri.domain.DeviceId
import app.kuthuri.domain.FileId
import app.kuthuri.domain.FileVersion
import app.kuthuri.domain.MediaInfo
import app.kuthuri.domain.VersionId
import kotlin.io.encoding.Base64
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.ByteString
import okio.ByteString.Companion.toByteString

enum class ManifestKind {
    /** Attached to the content it describes. */
    OBJECT,

    /** Describes a version whose content is held by an [OBJECT] with the same hash. */
    REFERENCE,
}

/** A record in the remote store. Together they are sufficient to rebuild the local index on another device. */
sealed interface Manifest

/** Describes one version of a file. */
data class ObjectManifest(val kind: ManifestKind, val version: FileVersion) : Manifest

/**
 * Says that a file was deleted for good. It lists the versions its author knew of: any other was made independently
 * and must survive.
 */
data class Tombstone(
    val fileId: FileId,
    val versions: Set<VersionId>,
    val deletedAt: Instant,
    val deviceId: DeviceId,
) : Manifest {
    companion object {
        /** More versions than this need several tombstones. */
        const val MAX_VERSIONS = 90
    }
}

/** Carries changes to how files are organised. */
data class JournalRecord(
    val deviceId: DeviceId,
    /** The entry's number among this device's entries, or 0 for a snapshot, which stands for all entries it covers. */
    val sequence: Long,
    val body: Body,
) : Manifest {
    val isSnapshot get() = sequence == 0L

    /** An encoded [JournalPayload]. */
    sealed interface Body {
        data class Inline(val bytes: ByteString) : Body

        /** Too long for the record itself, so it is stored as the record's content. */
        data class Attached(val hash: ContentHash, val sizeBytes: Long) : Body
    }

    companion object {
        /** What fits in a Telegram text message after Base64. */
        const val MAX_INLINE_BYTES = 2_900
    }
}

/**
 * Text form of [Manifest]. The output is plain ASCII: messaging services normalise or strip some Unicode, which
 * would silently change file names, so names are Base64-encoded.
 */
object ManifestCodec {
    /** Telegram's caption limit for accounts without Premium, in UTF-16 units. */
    const val MAX_LENGTH = 1024

    /** Telegram's limit for a message without content. */
    private const val MAX_TEXT_LENGTH = 4096

    private const val HEADER = "#kuthuri"
    private const val VERSION = 1
    private val json = Json { ignoreUnknownKeys = true }
    private val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

    @Serializable
    private data class Wire(
        @SerialName("v") val schema: Int,
        @SerialName("k") val kind: String,
        @SerialName("f") val fileId: String,
        @SerialName("r") val versionId: String,
        @SerialName("d") val deviceId: String,
        @SerialName("n") val name: String,
        @SerialName("t") val mimeType: String,
        @SerialName("h") val hash: String,
        @SerialName("s") val sizeBytes: Long,
        @SerialName("c") val createdAt: Long,
        @SerialName("m") val modifiedAt: Long? = null,
        @SerialName("x") val takenAt: Long? = null,
        @SerialName("w") val width: Int? = null,
        @SerialName("y") val height: Int? = null,
        @SerialName("l") val durationMs: Long? = null,
        @SerialName("p") val parents: List<String>? = null,
        @SerialName("z") val sealed: String? = null,
    )

    @Serializable
    private data class TombstoneWire(
        @SerialName("v") val schema: Int,
        @SerialName("k") val kind: String,
        @SerialName("f") val fileId: String,
        @SerialName("d") val deviceId: String,
        @SerialName("c") val deletedAt: Long,
        @SerialName("r") val versions: List<String>,
    )

    @Serializable
    private data class JournalWire(
        @SerialName("v") val schema: Int,
        @SerialName("k") val kind: String,
        @SerialName("d") val deviceId: String,
        @SerialName("q") val sequence: Long,
        @SerialName("b") val inline: String? = null,
        @SerialName("h") val hash: String? = null,
        @SerialName("s") val sizeBytes: Long? = null,
    )

    /** @throws StorageException.Rejected if the metadata does not fit in [MAX_LENGTH]. */
    fun encode(manifest: Manifest): String = HEADER + "\n" + when (manifest) {
        is ObjectManifest -> encodeVersion(manifest)
        is Tombstone -> json.encodeToString(
            TombstoneWire.serializer(),
            TombstoneWire(
                VERSION, "d", manifest.fileId.value, manifest.deviceId.value, manifest.deletedAt.toEpochMilliseconds(),
                manifest.versions.map { it.value },
            ),
        )
        is JournalRecord -> {
            val inline = manifest.body as? JournalRecord.Body.Inline
            val attached = manifest.body as? JournalRecord.Body.Attached
            json.encodeToString(
                JournalWire.serializer(),
                JournalWire(
                    VERSION, "e", manifest.deviceId.value, manifest.sequence,
                    inline?.let { base64.encode(it.bytes.toByteArray()) }, attached?.hash?.hex, attached?.sizeBytes,
                ),
            )
        }
    }.also { check(HEADER.length + 1 + it.length <= MAX_TEXT_LENGTH) { "Record is too long" } }

    private fun encodeVersion(manifest: ObjectManifest): String {
        val v = manifest.version
        val wire = Wire(
            schema = VERSION,
            kind = if (manifest.kind == ManifestKind.OBJECT) "o" else "r",
            fileId = v.fileId.value,
            versionId = v.id.value,
            deviceId = v.deviceId.value,
            name = base64.encode(v.name.encodeToByteArray()),
            mimeType = v.mimeType,
            hash = v.hash.hex,
            sizeBytes = v.sizeBytes,
            createdAt = v.createdAt.toEpochMilliseconds(),
            modifiedAt = v.modifiedAt?.toEpochMilliseconds(),
            takenAt = v.media?.takenAt?.toEpochMilliseconds(),
            width = v.media?.width,
            height = v.media?.height,
            durationMs = v.media?.duration?.inWholeMilliseconds,
            parents = v.parents.map { it.value }.takeIf { it.isNotEmpty() },
            sealed = v.sealed,
        )
        val text = json.encodeToString(Wire.serializer(), wire)
        if (HEADER.length + 1 + text.length > MAX_LENGTH) {
            throw StorageException.Rejected("File name is too long to store")
        }
        return text
    }

    /** Returns null for text this app did not write, a newer schema, or malformed data. */
    fun decode(text: String): Manifest? {
        if (!text.startsWith(HEADER + "\n")) return null
        return try {
            val body = json.parseToJsonElement(text.substring(HEADER.length + 1)).jsonObject
            when (body["k"]?.jsonPrimitive?.content) {
                "d" -> return decodeTombstone(body)
                "e" -> return decodeJournal(body)
            }
            val wire = json.decodeFromJsonElement(Wire.serializer(), body)
            if (wire.schema != VERSION || wire.sizeBytes < 0) return null
            ObjectManifest(
                kind = when (wire.kind) {
                    "o" -> ManifestKind.OBJECT
                    "r" -> ManifestKind.REFERENCE
                    else -> return null
                },
                version = FileVersion(
                    // Ids become local path segments, so anything but a UUID is refused.
                    id = VersionId(Uuid.parse(wire.versionId).toString()),
                    fileId = FileId(Uuid.parse(wire.fileId).toString()),
                    name = base64.decode(wire.name).decodeToString(throwOnInvalidSequence = true),
                    mimeType = wire.mimeType,
                    hash = ContentHash(wire.hash),
                    sizeBytes = wire.sizeBytes,
                    modifiedAt = wire.modifiedAt?.let(Instant::fromEpochMilliseconds),
                    createdAt = Instant.fromEpochMilliseconds(wire.createdAt),
                    deviceId = DeviceId(Uuid.parse(wire.deviceId).toString()),
                    media = MediaInfo(
                        takenAt = wire.takenAt?.let(Instant::fromEpochMilliseconds),
                        width = wire.width,
                        height = wire.height,
                        duration = wire.durationMs?.milliseconds,
                    ).takeIf { it != MediaInfo() },
                    parents = wire.parents.orEmpty().map { VersionId(Uuid.parse(it).toString()) },
                    sealed = wire.sealed,
                ),
            )
        } catch (_: IllegalArgumentException) {
            null // Covers SerializationException, bad Base64, bad UUIDs and bad hashes.
        } catch (_: CharacterCodingException) {
            null
        }
    }

    private fun decodeTombstone(body: JsonObject): Tombstone? {
        val wire = json.decodeFromJsonElement(TombstoneWire.serializer(), body)
        if (wire.schema != VERSION) return null
        return Tombstone(
            fileId = FileId(Uuid.parse(wire.fileId).toString()),
            versions = wire.versions.map { VersionId(Uuid.parse(it).toString()) }.toSet(),
            deletedAt = Instant.fromEpochMilliseconds(wire.deletedAt),
            deviceId = DeviceId(Uuid.parse(wire.deviceId).toString()),
        )
    }

    private fun decodeJournal(body: JsonObject): JournalRecord? {
        val wire = json.decodeFromJsonElement(JournalWire.serializer(), body)
        if (wire.schema != VERSION || wire.sequence < 0) return null
        return JournalRecord(
            deviceId = DeviceId(Uuid.parse(wire.deviceId).toString()),
            sequence = wire.sequence,
            body = when {
                wire.inline != null -> JournalRecord.Body.Inline(base64.decode(wire.inline).toByteString())
                wire.hash != null && wire.sizeBytes != null ->
                    JournalRecord.Body.Attached(ContentHash(wire.hash), wire.sizeBytes)
                else -> return null
            },
        )
    }
}
