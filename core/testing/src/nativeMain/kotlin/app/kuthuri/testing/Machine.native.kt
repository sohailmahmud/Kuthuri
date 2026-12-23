package app.kuthuri.testing

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import kotlin.uuid.Uuid

actual fun memoryDriver(schema: SqlSchema<QueryResult.Value<Unit>>): SqlDriver =
    NativeSqliteDriver(schema, "test-${Uuid.random()}", onConfiguration = {
        it.copy(inMemory = true, extendedConfig = it.extendedConfig.copy(foreignKeyConstraints = true))
    })
