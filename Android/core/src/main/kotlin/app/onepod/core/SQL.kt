package app.onepod.core

import androidx.sqlite.SQLITE_DATA_BLOB
import androidx.sqlite.SQLITE_DATA_INTEGER
import androidx.sqlite.SQLITE_DATA_NULL
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_CREATE
import androidx.sqlite.driver.bundled.SQLITE_OPEN_FULLMUTEX
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE

// Ported from Native/OnePodCore/Sources/OnePodCore/SQL.swift, which wraps the SQLite C library.
// Here it is androidx.sqlite's bundled driver: the app carries its own SQLite, as the iPhone app
// does, and the same code runs on Android and on the JVM. Whatever SQLite refuses is
// `LibraryError.CorruptIndex`, as it is in Swift. The JVM has no deinit: call `close`.

internal class SQL private constructor(private var db: SQLiteConnection?, strict: Boolean) {
    constructor(path: String) : this(open(path), strict = true)

    init {
        try {
            execute("PRAGMA foreign_keys = ON")
            execute("PRAGMA synchronous = FULL")
            // What sqlite3_busy_timeout sets.
            execute("PRAGMA busy_timeout = 2000")
        } catch (error: LibraryError) {
            if (strict) {
                close()
                throw error
            }
        }
    }

    companion object {
        private const val flags = SQLITE_OPEN_CREATE or SQLITE_OPEN_READWRITE or SQLITE_OPEN_FULLMUTEX

        private fun open(path: String): SQLiteConnection = try {
            BundledSQLiteDriver().open(path, flags)
        } catch (_: SQLiteException) {
            throw LibraryError.CorruptIndex
        }

        /** SQLite in memory, which touches no disk. If even that cannot be had, every statement fails. */
        fun inMemory(): SQL = SQL(
            try {
                BundledSQLiteDriver().open(":memory:", flags)
            } catch (_: Exception) {
                null
            },
            strict = false,
        )
    }

    fun close() {
        db?.close()
        db = null
    }

    /** Runs every statement in the text, one after another, as sqlite3_exec does. */
    fun execute(sql: String) {
        val connection = db ?: throw LibraryError.CorruptIndex
        for (text in statements(sql)) {
            val statement = try { connection.prepare(text) } catch (_: SQLiteException) { throw LibraryError.CorruptIndex }
            statement.use {
                try {
                    while (it.step()) continue
                } catch (_: SQLiteException) {
                    throw LibraryError.CorruptIndex
                }
            }
        }
    }

    fun run(sql: String, bindings: List<Bind> = emptyList()) {
        prepare(sql, bindings).use {
            try {
                it.step()
            } catch (_: SQLiteException) {
                throw LibraryError.CorruptIndex
            }
        }
    }

    fun query(sql: String, bindings: List<Bind> = emptyList()): List<List<Column>> {
        prepare(sql, bindings).use { statement ->
            val rows = mutableListOf<List<Column>>()
            try {
                while (statement.step()) {
                    val count = statement.getColumnCount()
                    val row = ArrayList<Column>(count)
                    for (index in 0 until count) {
                        row += when (statement.getColumnType(index)) {
                            SQLITE_DATA_NULL -> Column.Null
                            SQLITE_DATA_INTEGER -> Column.Integer(statement.getLong(index))
                            SQLITE_DATA_BLOB -> Column.Blob(statement.getBlob(index))
                            else -> Column.Text(statement.getText(index))
                        }
                    }
                    rows += row
                }
            } catch (_: SQLiteException) {
                throw LibraryError.CorruptIndex
            }
            return rows
        }
    }

    private fun prepare(sql: String, bindings: List<Bind>): SQLiteStatement {
        val connection = db ?: throw LibraryError.CorruptIndex
        val statement = try { connection.prepare(sql) } catch (_: SQLiteException) { throw LibraryError.CorruptIndex }
        try {
            bindings.forEachIndexed { offset, binding ->
                val index = offset + 1
                when (binding) {
                    Bind.Null -> statement.bindNull(index)
                    is Bind.Integer -> statement.bindLong(index, binding.value)
                    is Bind.Text -> statement.bindText(index, binding.value)
                    is Bind.Blob -> statement.bindBlob(index, binding.value)
                }
            }
        } catch (_: SQLiteException) {
            statement.close()
            throw LibraryError.CorruptIndex
        }
        return statement
    }
}

internal sealed interface Bind {
    data object Null : Bind
    data class Integer(val value: Long) : Bind
    data class Text(val value: String) : Bind
    class Blob(val value: ByteArray) : Bind {
        override fun equals(other: Any?): Boolean = other is Blob && other.value.contentEquals(value)
        override fun hashCode(): Int = value.contentHashCode()
    }
}

internal sealed interface Column {
    data object Null : Column
    data class Integer(val value: Long) : Column
    data class Text(val value: String) : Column
    class Blob(val value: ByteArray) : Column {
        override fun equals(other: Any?): Boolean = other is Blob && other.value.contentEquals(value)
        override fun hashCode(): Int = value.contentHashCode()
    }

    val int: Long get() = (this as? Integer)?.value ?: 0
    val string: String get() = (this as? Text)?.value ?: ""
    val optionalString: String? get() = (this as? Text)?.value
    val optionalInt: Long? get() = (this as? Integer)?.value
    val blob: ByteArray get() = (this as? Blob)?.value ?: ByteArray(0)
}

/**
 * The statements in a piece of SQL, in order, as sqlite3_exec finds them: a semicolon ends one
 * unless it is in quotes, in a comment, or in the body of a CREATE TRIGGER, which ends at END.
 * A statement of nothing but blanks and comments is left out, as sqlite3_exec skips it.
 * androidx.sqlite prepares one statement at a time, so `execute` needs them apart.
 */
private fun statements(sql: String): List<String> {
    val found = mutableListOf<String>()
    var start = 0
    var index = 0
    var content = false
    val leading = mutableListOf<String>()
    var lastWord = ""
    fun trigger(): Boolean =
        leading.size >= 2 && leading[0] == "CREATE" &&
            (leading[1] == "TRIGGER" || (leading.size >= 3 && leading[1] in setOf("TEMP", "TEMPORARY") && leading[2] == "TRIGGER"))
    while (index < sql.length) {
        val character = sql[index]
        when {
            character == '\'' || character == '"' || character == '`' || character == '[' -> {
                val close = if (character == '[') ']' else character
                index += 1
                while (index < sql.length) {
                    if (sql[index] == close) {
                        // A doubled quote is a quote inside the text.
                        if (close != ']' && index + 1 < sql.length && sql[index + 1] == close) {
                            index += 2
                            continue
                        }
                        break
                    }
                    index += 1
                }
                index += 1
                content = true
                lastWord = ""
            }
            character == '-' && index + 1 < sql.length && sql[index + 1] == '-' -> {
                while (index < sql.length && sql[index] != '\n') index += 1
            }
            character == '/' && index + 1 < sql.length && sql[index + 1] == '*' -> {
                val close = sql.indexOf("*/", index + 2)
                index = if (close < 0) sql.length else close + 2
            }
            character == ';' -> {
                index += 1
                if (trigger() && lastWord != "END") {
                    lastWord = ""
                    continue
                }
                if (content) found += sql.substring(start, index)
                start = index
                content = false
                leading.clear()
                lastWord = ""
            }
            character.isLetterOrDigit() || character == '_' || character == '$' -> {
                val from = index
                while (index < sql.length && (sql[index].isLetterOrDigit() || sql[index] == '_' || sql[index] == '$')) index += 1
                val word = sql.substring(from, index).uppercase()
                if (leading.size < 3) leading += word
                lastWord = word
                content = true
            }
            character.isWhitespace() -> index += 1
            else -> {
                index += 1
                content = true
                lastWord = ""
            }
        }
    }
    if (content) found += sql.substring(start)
    return found
}
