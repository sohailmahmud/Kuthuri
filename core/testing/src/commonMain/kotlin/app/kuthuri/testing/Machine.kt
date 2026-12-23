package app.kuthuri.testing

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import kotlin.uuid.Uuid
import okio.FileSystem
import okio.Path

/** An empty database that goes when the test does. */
expect fun memoryDriver(schema: SqlSchema<QueryResult.Value<Unit>>): SqlDriver

fun temporaryDirectory(): Path =
    (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kuthuri-${Uuid.random()}").also { FileSystem.SYSTEM.createDirectories(it) }
