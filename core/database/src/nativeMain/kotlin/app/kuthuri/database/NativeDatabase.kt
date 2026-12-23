package app.kuthuri.database

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import okio.Path

/** Opens the index in [directory], which has to exist, and upgrades it if an earlier version of the app made it. */
fun openNativeDriver(directory: Path): SqlDriver =
    NativeSqliteDriver(
        schema = KuthuriDatabase.Schema,
        name = "index.db",
        onConfiguration = {
            it.copy(extendedConfig = it.extendedConfig.copy(foreignKeyConstraints = true, basePath = directory.toString()))
        },
    )
