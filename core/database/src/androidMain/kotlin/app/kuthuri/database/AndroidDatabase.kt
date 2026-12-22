package app.kuthuri.database

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver

fun openAndroidDriver(context: Context): SqlDriver =
    AndroidSqliteDriver(
        schema = KuthuriDatabase.Schema,
        context = context,
        name = "index.db",
        callback = object : AndroidSqliteDriver.Callback(KuthuriDatabase.Schema) {
            override fun onConfigure(db: SupportSQLiteDatabase) {
                db.setForeignKeyConstraintsEnabled(true)
            }
        },
    )
