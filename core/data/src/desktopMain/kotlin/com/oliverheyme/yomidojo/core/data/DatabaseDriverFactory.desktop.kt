package com.oliverheyme.yomidojo.core.data

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.oliverheyme.yomidojo.core.data.db.MangaDatabase
import java.io.File
import java.util.Properties

/** Desktop SQLite via JDBC (PLAN.md §12a). Passing the schema makes the driver create or
 * migrate the database by `PRAGMA user_version`, the same as AndroidSqliteDriver does. */
actual class DatabaseDriverFactory(private val databaseFile: File) {
    actual fun create(): SqlDriver {
        databaseFile.parentFile?.mkdirs()
        return JdbcSqliteDriver("jdbc:sqlite:${databaseFile.absolutePath}", Properties(), MangaDatabase.Schema)
    }
}
