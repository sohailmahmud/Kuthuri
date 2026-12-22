package app.kuthuri.database

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.driver.android.AndroidSqliteDriver

fun openAndroidDatabase(context: Context): KuthuriDatabase {
    val driver = AndroidSqliteDriver(
        schema = KuthuriDatabase.Schema,
        context = context,
        name = "index.db",
        callback = object : AndroidSqliteDriver.Callback(KuthuriDatabase.Schema) {
            override fun onConfigure(db: SupportSQLiteDatabase) {
                db.setForeignKeyConstraintsEnabled(true)
            }
        },
    )
    return KuthuriDatabase(driver)
}
