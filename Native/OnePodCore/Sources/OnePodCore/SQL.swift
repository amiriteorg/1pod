import CSQLite
import Foundation

final class SQL {
    private var db: OpaquePointer?

    init(path: String) throws {
        var opened: OpaquePointer?
        let flags = SQLITE_OPEN_CREATE | SQLITE_OPEN_READWRITE | SQLITE_OPEN_FULLMUTEX
        let rc = sqlite3_open_v2(path, &opened, flags, nil)
        guard rc == SQLITE_OK, let opened else { throw LibraryError.corruptIndex }
        db = opened
        try execute("PRAGMA foreign_keys = ON")
        try execute("PRAGMA synchronous = FULL")
        sqlite3_busy_timeout(opened, 2000)
    }

    /// SQLite in memory, which touches no disk. If even that cannot be had, every statement fails.
    init(memory: Void) {
        var opened: OpaquePointer?
        if sqlite3_open_v2(":memory:", &opened, SQLITE_OPEN_CREATE | SQLITE_OPEN_READWRITE | SQLITE_OPEN_FULLMUTEX, nil) == SQLITE_OK {
            db = opened
            try? execute("PRAGMA foreign_keys = ON")
        } else {
            sqlite3_close(opened)
        }
    }

    func close() {
        if let db {
            sqlite3_close(db)
            self.db = nil
        }
    }

    deinit { close() }

    func execute(_ sql: String) throws {
        try Self.check(sqlite3_exec(db, sql, nil, nil, nil), db)
    }

    func run(_ sql: String, _ bindings: [Bind] = []) throws {
        let statement = try prepare(sql, bindings)
        defer { sqlite3_finalize(statement) }
        let rc = sqlite3_step(statement)
        guard rc == SQLITE_DONE || rc == SQLITE_ROW else { throw LibraryError.corruptIndex }
    }

    func query(_ sql: String, _ bindings: [Bind] = []) throws -> [[Column]] {
        let statement = try prepare(sql, bindings)
        defer { sqlite3_finalize(statement) }
        var rows: [[Column]] = []
        while true {
            let rc = sqlite3_step(statement)
            if rc == SQLITE_DONE { break }
            guard rc == SQLITE_ROW else { throw LibraryError.corruptIndex }
            let count = sqlite3_column_count(statement)
            var row: [Column] = []
            var index: Int32 = 0
            while index < count {
            switch sqlite3_column_type(statement, index) {
            case SQLITE_NULL:
                row.append(.null)
            case SQLITE_INTEGER:
                row.append(.integer(sqlite3_column_int64(statement, index)))
            case SQLITE_BLOB:
                row.append(.blob(Self.blob(statement, index)))
            default:
                row.append(.text(Self.text(statement, index)))
            }
                index += 1
            }
            rows.append(row)
        }
        return rows
    }

    private func prepare(_ sql: String, _ bindings: [Bind]) throws -> OpaquePointer {
        var statement: OpaquePointer?
        try Self.check(sqlite3_prepare_v2(db, sql, -1, &statement, nil), db)
        guard let statement else { throw LibraryError.corruptIndex }
        var index: Int32 = 1
        for binding in bindings {
            let rc: Int32
            switch binding {
            case .null:
                rc = sqlite3_bind_null(statement, index)
            case .integer(let value):
                rc = sqlite3_bind_int64(statement, index, value)
            case .text(let value):
                rc = sqlite3_bind_text(statement, index, value, -1, transient)
            case .blob(let value):
                rc = value.withUnsafeBytes { raw in
                    sqlite3_bind_blob(statement, index, raw.baseAddress, Int32(raw.count), transient)
                }
            }
            if rc != SQLITE_OK {
                sqlite3_finalize(statement)
                throw LibraryError.corruptIndex
            }
            index += 1
        }
        return statement
    }

    private static func check(_ rc: Int32, _ db: OpaquePointer?) throws {
        if rc != SQLITE_OK { throw LibraryError.corruptIndex }
    }

    private static func text(_ statement: OpaquePointer, _ index: Int32) -> String {
        guard let pointer = sqlite3_column_text(statement, index) else { return "" }
        return String(cString: UnsafePointer<CChar>(OpaquePointer(pointer)))
    }

    private static func blob(_ statement: OpaquePointer, _ index: Int32) -> Data {
        let count = Int(sqlite3_column_bytes(statement, index))
        guard count > 0, let pointer = sqlite3_column_blob(statement, index) else { return Data() }
        return Data(bytes: pointer, count: count)
    }

    private var transient: sqlite3_destructor_type {
        unsafeBitCast(-1, to: sqlite3_destructor_type.self)
    }
}

enum Bind {
    case null
    case integer(Int64)
    case text(String)
    case blob(Data)
}

enum Column {
    case null
    case integer(Int64)
    case text(String)
    case blob(Data)

    var int: Int64 {
        if case .integer(let value) = self { return value }
        return 0
    }

    var string: String {
        if case .text(let value) = self { return value }
        return ""
    }

    var optionalString: String? {
        if case .text(let value) = self { return value }
        return nil
    }

    var optionalInt: Int64? {
        if case .integer(let value) = self { return value }
        return nil
    }

    var blob: Data {
        if case .blob(let value) = self { return value }
        return Data()
    }
}
