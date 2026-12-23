package app.kuthuri.storage

import app.kuthuri.domain.Change
import app.kuthuri.domain.DeviceId
import kotlin.uuid.Uuid
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.okio.decodeFromBufferedSource
import kotlinx.serialization.json.okio.encodeToBufferedSink
import okio.Buffer
import okio.ByteString
import okio.GzipSink
import okio.GzipSource
import okio.IOException
import okio.buffer
import okio.use

/** What a [JournalRecord] carries. [checkpoint] says which entries of each device a snapshot covers. */
data class JournalPayload(val changes: List<Change>, val checkpoint: Map<DeviceId, Long> = emptyMap())

/** Compressed JSON, read and written as a stream: a snapshot of a large library is tens of megabytes. */
@OptIn(ExperimentalSerializationApi::class)
object JournalPayloadCodec {
    private val json = Json { ignoreUnknownKeys = true }

    /** The end of the year 9999, so that a nonsensical clock cannot use up the range. */
    private const val MAX_STAMP = 253_402_300_799_999

    @Serializable
    private data class Wire(
        @SerialName("c") val changes: List<ChangeWire>,
        @SerialName("q") val checkpoint: Map<String, Long>? = null,
    )

    @Serializable
    private data class ChangeWire(
        @SerialName("e") val entityId: String,
        @SerialName("p") val property: String,
        @SerialName("v") val value: String,
        @SerialName("t") val stamp: Long,
        @SerialName("d") val deviceId: String,
    )

    fun encode(payload: JournalPayload): ByteString {
        val wire = Wire(
            payload.changes.map { ChangeWire(it.entityId, it.property, it.value, it.stamp, it.deviceId.value) },
            payload.checkpoint.mapKeys { it.key.value }.takeIf { it.isNotEmpty() },
        )
        val out = Buffer()
        GzipSink(out).buffer().use { json.encodeToBufferedSink(Wire.serializer(), wire, it) }
        return out.readByteString()
    }

    /** Returns null for damaged data. Properties this version does not know are kept, for the versions that do. */
    fun decode(bytes: ByteString): JournalPayload? = try {
        val wire = GzipSource(Buffer().write(bytes)).buffer().use { json.decodeFromBufferedSource(Wire.serializer(), it) }
        JournalPayload(
            wire.changes.map {
                require(it.stamp in 0..MAX_STAMP && it.property.isNotEmpty())
                Change(uuid(it.entityId), it.property, it.value, it.stamp, DeviceId(uuid(it.deviceId)))
            },
            wire.checkpoint.orEmpty().mapKeys { DeviceId(uuid(it.key)) },
        )
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun uuid(text: String) = Uuid.parse(text).toString()
}
