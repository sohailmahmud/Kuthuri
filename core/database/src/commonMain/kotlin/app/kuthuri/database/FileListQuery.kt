package app.kuthuri.database

import app.cash.sqldelight.Query
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.kuthuri.domain.AccountId
import app.kuthuri.domain.FileEntry
import app.kuthuri.domain.FileId
import app.kuthuri.domain.FileQuery
import app.kuthuri.domain.FileScope
import app.kuthuri.domain.FileSort
import app.kuthuri.domain.FolderId

/**
 * File listing with SQL assembled for the filters in use, because one fixed statement covering every combination
 * could not use the indexes. All values are bound, never spliced in.
 */
internal class FileListQuery(
    private val driver: SqlDriver,
    accountId: AccountId,
    query: FileQuery,
) : Query<FileEntry>(::toEntry) {
    private val arguments = mutableListOf<Any>()
    private val sql: String

    init {
        val conditions = mutableListOf("f.account_id = ?")
        arguments += accountId.value
        when (val scope = query.scope) {
            is FileScope.In -> {
                val folder = scope.folderId
                conditions += if (folder == null) "f.folder_id IS NULL" else "f.folder_id = ?"
                folder?.let { arguments += it.value }
                conditions += "f.trash_root IS NULL"
            }
            FileScope.Everywhere -> conditions += "f.trash_root IS NULL"
            FileScope.Trash -> conditions += "f.trash_root = f.id AND f.purging = 0"
            FileScope.Vault -> conditions += "f.category = '$SEALED' AND f.purging = 0"
            is FileScope.Only -> {
                conditions += "f.id = ?"
                arguments += scope.fileId.value
            }
        }
        if (query.scope !is FileScope.Vault && query.scope !is FileScope.Only) conditions += "f.category != '$SEALED'"
        if (query.mediaOnly) conditions += "f.category IN ('IMAGE', 'VIDEO')"
        for (word in query.text.lowercase().split(' ', '\t', '\n').filter { it.isNotEmpty() }) {
            conditions += "instr(f.search_text, ?) > 0"
            arguments += word
        }
        query.category?.let {
            conditions += "f.category = ?"
            arguments += it.name
        }
        if (query.favoritesOnly) conditions += "f.favorite = 1"
        if (query.conflictsOnly) conditions += "f.conflict = 1"
        query.tagId?.let {
            conditions += "f.id IN (SELECT file_id FROM file_tags WHERE account_id = ? AND tag_id = ?)"
            arguments += accountId.value
            arguments += it.value
        }
        val column = when (query.sort) {
            FileSort.NAME -> "name COLLATE NOCASE"
            FileSort.ADDED -> "added_at"
            FileSort.SIZE -> "size_bytes"
            FileSort.SHOWN -> "shown_at"
        }
        val direction = if (query.descending) "DESC" else "ASC"
        arguments += query.limit.toLong()
        // Joins happen after the limit, so their cost does not grow with the library.
        sql = """
            SELECT f.id, f.name, f.folder_id, f.favorite, v.id, v.name, v.mime_type, v.sha256, v.size_bytes,
                v.modified_at, v.created_at, v.device_id, v.taken_at, v.width, v.height, v.duration_ms, v.parents, v.sealed,
                f.conflict,
                EXISTS (
                    SELECT 1 FROM remote_objects o
                    WHERE o.account_id = f.account_id AND o.sha256 = v.sha256 AND o.size_bytes = v.size_bytes
                        AND o.status = 'AVAILABLE'
                )
            FROM (
                SELECT f.account_id, f.id, f.name, f.folder_id, f.favorite, f.current_version_id, f.added_at,
                    f.size_bytes, f.conflict, f.shown_at
                FROM files f WHERE ${conditions.joinToString(" AND ")}
                ORDER BY f.$column $direction, f.id LIMIT ?
            ) f
            JOIN file_versions v ON v.account_id = f.account_id AND v.id = f.current_version_id
            ORDER BY f.$column $direction, f.id
        """.trimIndent()
    }

    override fun <R> execute(mapper: (SqlCursor) -> QueryResult<R>): QueryResult<R> =
        // No identifier: the statement text varies, so it must not be cached under one key.
        driver.executeQuery(null, sql, mapper, arguments.size) {
            arguments.forEachIndexed { i, value -> if (value is Long) bindLong(i, value) else bindString(i, value as String) }
        }

    override fun addListener(listener: Listener) = driver.addListener(*TABLES, listener = listener)

    override fun removeListener(listener: Listener) = driver.removeListener(*TABLES, listener = listener)

    private companion object {
        val TABLES = arrayOf("files", "file_versions", "file_tags", "remote_objects")

        fun toEntry(c: SqlCursor): FileEntry {
            val id = c.getString(0)!!
            return FileEntry(
                id = FileId(id),
                name = c.getString(1)!!,
                folderId = c.getString(2)?.let(::FolderId),
                isFavorite = c.getLong(3) == 1L,
                version = fileVersion(
                    c.getString(4)!!, id, c.getString(5)!!, c.getString(6)!!, c.getString(7)!!, c.getLong(8)!!,
                    c.getLong(9), c.getLong(10)!!, c.getString(11)!!, c.getLong(12), c.getLong(13), c.getLong(14),
                    c.getLong(15), c.getString(16)!!, c.getString(17),
                ),
                isAvailable = c.getLong(19) == 1L,
                hasConflict = c.getLong(18) == 1L,
            )
        }
    }
}
