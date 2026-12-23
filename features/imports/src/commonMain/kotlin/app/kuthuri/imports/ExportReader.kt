package app.kuthuri.imports

import app.kuthuri.transfers.SourceFile
import kotlin.time.Instant
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.okio.decodeFromBufferedSource
import okio.IOException
import okio.buffer
import okio.use

/**
 * Applies what exports from other services say about their files, such as when a photo was taken. Files it knows
 * nothing about are passed on as they are, so nothing is left out without a reason given here.
 */
class ExportReader(private val checkActive: () -> Unit = {}) {
    fun read(files: List<SourceFile>): List<SourceFile> = photosTakeout(telegram(files))

    // Google Photos, from Google Takeout. Next to each photo is a JSON file with the time it was taken.

    @Serializable
    private class Sidecar(val title: String? = null, val photoTakenTime: Time? = null) {
        @Serializable
        class Time(val timestamp: String? = null)

        val takenAt get() = photoTakenTime?.timestamp?.toLongOrNull()?.let(Instant::fromEpochSeconds)
    }

    /** The name a [Sidecar] is for, cut short if it is long, and the number that tells equal names apart. */
    private data class Subject(val name: String, val number: String)

    private class Dated(val file: SourceFile, val takenAt: Instant?)

    private fun photosTakeout(files: List<SourceFile>): List<SourceFile> {
        val isJson = { file: SourceFile -> file.name.endsWith(".json", ignoreCase = true) && (file.sizeBytes ?: 0) in 1..MAX_SIDECAR_BYTES }
        // Everything else would be read for nothing.
        val sidecarFolders = files.filterNot(isJson).mapTo(mutableSetOf()) { it.folders }
        val sidecars = files.filter { isJson(it) && it.folders in sidecarFolders }.mapNotNull { file ->
            checkActive()
            parse(file, Sidecar.serializer())?.takeIf { it.takenAt != null }?.let { file to it }
        }
        if (sidecars.isEmpty()) return files

        val used = mutableSetOf<String>()
        val byFolder = sidecars.groupBy { it.first.folders }.mapValues { (_, group) -> group.associateBy { subject(it.first.name) } }
        val sidecarKeys = sidecars.mapTo(mutableSetOf()) { it.first.key }
        val dated = files.filter { it.key !in sidecarKeys }.map { file ->
            val (source, sidecar) = byFolder[file.folders]?.let { find(file.name, it) } ?: return@map Dated(file, null)
            used += source.key
            Dated(file.with(name = fullName(file.name, sidecar.title), modifiedAt = sidecar.takenAt), sidecar.takenAt)
        }
        // One without its photo is kept: the photo may be in a part of the export that is missing.
        val unused = sidecars.map { it.first }.filter { it.key !in used }
        // Only albums have a description file, and an album may be called "Trip 2019".
        val albums = files.filter { isJson(it) && it.key !in sidecarKeys }.mapTo(mutableSetOf()) { it.folders }
        return (withoutYearCopies(dated, albums) + unused).map { it.with(folders = it.folders.dropTakeout()) }
    }

    private fun subject(sidecar: String): Subject {
        var name = sidecar.dropLast(".json".length)
        val number = NUMBER.find(name)?.let {
            name = name.removeRange(it.range)
            it.value
        }.orEmpty()
        // "photo.jpg.supplemental-metadata.json", of which any part may be missing at the end.
        val suffix = name.substringAfterLast('.', "")
        if (suffix.isNotEmpty() && SUPPLEMENT.startsWith(suffix) && '.' in name.dropLast(suffix.length + 1)) {
            name = name.dropLast(suffix.length + 1)
        }
        return Subject(name, number)
    }

    private fun <T : Any> find(name: String, sidecars: Map<Subject, T>): T? {
        sidecars[Subject(name, "")]?.let { return it }
        val stem = name.substringBeforeLast('.')
        val extension = name.drop(stem.length)
        // The number of "photo(1).jpg" is at the end of "photo.jpg(1).json".
        val number = NUMBER.find(stem)?.value.orEmpty()
        val plain = stem.removeSuffix(number)
        val original = EDITED.fold(plain) { rest, suffix -> rest.removeSuffix(suffix) }
        for (candidate in setOf(plain, original)) {
            sidecars[Subject(candidate + extension, number)]?.let { return it }
            // Names of sidecars are cut at 46 characters.
            sidecars.entries.filter { (subject) ->
                subject.number == number && subject.name.length >= MIN_CUT && (candidate + extension).startsWith(subject.name)
            }.singleOrNull()?.let { return it.value }
            // The moving part of a live photo has only the still part's sidecar.
            sidecars.entries.filter { (subject) ->
                subject.number == number && subject.name.substringBeforeLast('.') == candidate
            }.singleOrNull()?.let { return it.value }
        }
        return null
    }

    /** Takeout cuts long names, and keeps the whole one in the sidecar. */
    private fun fullName(name: String, title: String?): String {
        val stem = name.substringBeforeLast('.')
        val extension = name.drop(stem.length)
        val isCut = stem.length >= MIN_CUT && title != null && title.length > name.length && title.startsWith(stem) &&
            title.endsWith(extension, ignoreCase = true) && '/' !in title
        return if (isCut) title else name
    }

    /** Takeout puts photos that are in an album into a folder for their year as well. */
    private fun withoutYearCopies(files: List<Dated>, albums: Set<List<String>>): List<SourceFile> {
        fun Dated.identity() = Triple(file.name, file.sizeBytes, takenAt)
        val (inYears, elsewhere) = files.partition {
            it.takenAt != null && it.file.folders !in albums && YEAR_FOLDER.matches(it.file.folders.lastOrNull().orEmpty())
        }
        val inAlbums = elsewhere.filter { it.takenAt != null }.mapTo(mutableSetOf()) { it.identity() }
        return (elsewhere + inYears.filter { it.identity() !in inAlbums }).map { it.file }
    }

    private fun List<String>.dropTakeout() = if (firstOrNull() == "Takeout") drop(1) else this

    // Telegram Desktop's export in JSON format.

    @Serializable
    private class Export(
        val name: String? = null,
        val messages: List<Message> = emptyList(),
        val chats: Chats? = null,
        @SerialName("left_chats") val leftChats: Chats? = null,
    )

    @Serializable
    private class Chats(val list: List<Chat> = emptyList())

    @Serializable
    private class Chat(val name: String? = null, val messages: List<Message> = emptyList())

    @Serializable
    private class Message(
        @SerialName("date_unixtime") val date: String? = null,
        val file: String? = null,
        val photo: String? = null,
        val thumbnail: String? = null,
        @SerialName("file_name") val fileName: String? = null,
        @SerialName("mime_type") val mimeType: String? = null,
    )

    private fun telegram(files: List<SourceFile>): List<SourceFile> {
        val exports = files.filter { it.name == "result.json" }.mapNotNull { file ->
            checkActive()
            val export = parse(file, Export.serializer()) ?: return@mapNotNull null
            val chats = listOf(Chat(export.name, export.messages)) + export.chats?.list.orEmpty() + export.leftChats?.list.orEmpty()
            chats.filter { it.messages.isNotEmpty() }.ifEmpty { null }?.let { file.folders to it }
        }
        if (exports.isEmpty()) return files
        val known = mutableMapOf<String, Pair<Chat, Message>>()
        val thumbnails = mutableSetOf<String>()
        for ((folder, chats) in exports) {
            val prefix = folder.joinToString("") { "$it/" }
            for (chat in chats) for (message in chat.messages) {
                (message.file ?: message.photo)?.let { known.getOrPut(prefix + it) { chat to message } }
                message.thumbnail?.let { thumbnails += prefix + it }
            }
        }
        return files.mapNotNull { file ->
            val path = (file.folders + file.name).joinToString("/")
            val (chat, message) = known[path] ?: return@mapNotNull file.takeIf { path !in thumbnails }
            val folder = exports.map { it.first }.filter { file.folders.take(it.size) == it }.maxBy { it.size }
            file.with(
                folders = folder + chat.name.orEmpty().ifBlank { "Chat" },
                name = message.fileName?.takeIf { it.isNotBlank() && '/' !in it } ?: file.name,
                modifiedAt = message.date?.toLongOrNull()?.let(Instant::fromEpochSeconds) ?: file.modifiedAt,
                mimeType = message.mimeType ?: file.mimeType,
            )
        }
    }

    /** Null if it is something else that happens to have the name. */
    @OptIn(ExperimentalSerializationApi::class)
    private fun <T> parse(file: SourceFile, type: KSerializer<T>): T? = try {
        file.open().buffer().use { JSON.decodeFromBufferedSource(type, it) }
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IOException) {
        null // Reported when it is this file's turn to be stored.
    }

    private fun SourceFile.with(
        folders: List<String> = this.folders,
        name: String = this.name,
        modifiedAt: Instant? = this.modifiedAt,
        mimeType: String = this.mimeType,
    ) = SourceFile(key, folders, name, mimeType, sizeBytes, modifiedAt, open)

    private companion object {
        val JSON = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }
        const val SUPPLEMENT = "supplemental-metadata"
        const val MAX_SIDECAR_BYTES = 1_000_000L

        /** Shorter names are never cut. */
        const val MIN_CUT = 40
        val NUMBER = Regex("""\(\d+\)$""")
        val YEAR_FOLDER = Regex("""\S.* (19|20)\d\d""")
        val EDITED = listOf("-edited", "-bearbeitet", "-editado", "-editada", "-modifié", "-modificato", "-bewerkt")
    }
}
