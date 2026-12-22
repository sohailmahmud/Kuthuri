package app.kuthuri.storage

import app.kuthuri.domain.ContentHash
import app.kuthuri.domain.DeviceId
import app.kuthuri.domain.FileId
import app.kuthuri.domain.FileVersion
import app.kuthuri.domain.VersionId
import kotlin.io.encoding.Base64
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class ManifestKind {
    /** Attached to the content it describes. */
    OBJECT,

    /** Describes a version whose content is held by an [OBJECT] with the same hash. */
    REFERENCE,
}

/** Metadata stored beside each remote object, sufficient to rebuild the local index on another device. */
data class ObjectManifest(val kind: ManifestKind, val version: FileVersion)

/**
 * Text form of [ObjectManifest]. The output is plain ASCII: messaging services normalise or strip some Unicode, which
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
    )

    /** @throws StorageException.Rejected if the metadata does not fit in [MAX_LENGTH]. */
    fun encode(manifest: ObjectManifest): String {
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
        )
        val text = HEADER + "\n" + json.encodeToString(Wire.serializer(), wire)
        if (text.length > MAX_LENGTH) throw StorageException.Rejected("File name is too long to store")
        return text
    }

    /** Returns null for text this app did not write, a newer schema, or malformed data. */
    fun decode(text: String): ObjectManifest? {
        if (!text.startsWith(HEADER + "\n")) return null
        return try {
            val wire = json.decodeFromString(Wire.serializer(), text.substring(HEADER.length + 1))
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
                ),
            )
        } catch (_: IllegalArgumentException) {
            null // Covers SerializationException, bad Base64, bad UUIDs and bad hashes.
        } catch (_: CharacterCodingException) {
            null
        }
    }
}
