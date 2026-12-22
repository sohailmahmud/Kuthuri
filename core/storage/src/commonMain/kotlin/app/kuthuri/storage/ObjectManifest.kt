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

/** Says that a file was deleted for good, so its earlier records must be ignored. */
data class Tombstone(val fileId: FileId, val deletedAt: Instant, val deviceId: DeviceId) : Manifest

/**
 * Text form of [Manifest]. The output is plain ASCII: messaging services normalise or strip some Unicode, which
 * would silently change file names, so names are Base64-encoded.
 */
object ManifestCodec {
    /** Telegram's caption limit for accounts without Premium, in UTF-16 units. */
    const val MAX_LENGTH = 1024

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
    )

    @Serializable
    private data class TombstoneWire(
        @SerialName("v") val schema: Int,
        @SerialName("k") val kind: String,
        @SerialName("f") val fileId: String,
        @SerialName("d") val deviceId: String,
        @SerialName("c") val deletedAt: Long,
    )

    /** @throws StorageException.Rejected if the metadata does not fit in [MAX_LENGTH]. */
    fun encode(manifest: Manifest): String = HEADER + "\n" + when (manifest) {
        is ObjectManifest -> encodeVersion(manifest)
        is Tombstone -> json.encodeToString(
            TombstoneWire.serializer(),
            TombstoneWire(
                VERSION, "d", manifest.fileId.value, manifest.deviceId.value, manifest.deletedAt.toEpochMilliseconds(),
            ),
        )
    }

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
            if (body["k"]?.jsonPrimitive?.content == "d") return decodeTombstone(body)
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
            deletedAt = Instant.fromEpochMilliseconds(wire.deletedAt),
            deviceId = DeviceId(Uuid.parse(wire.deviceId).toString()),
        )
    }
}
