package com.chmu.byephone.core

typealias Row = Map<String, Any?>
interface SqlDatabase {
    fun query(sql: String, args: List<Any?> = emptyList()): List<Row>
    fun execute(sql: String, args: List<Any?> = emptyList())
    fun <T> transaction(block: () -> T): T
}
fun SqlDatabase.one(sql: String, vararg args: Any?): Row? = query(sql, args.toList()).firstOrNull()
fun SqlDatabase.run(sql: String, vararg args: Any?) = execute(sql, args.toList())
fun Row.string(key: String): String = this[key] as? String ?: throw GuardFailure("STORAGE_UNAVAILABLE")
fun Row.optionalString(key: String): String? = this[key] as? String
fun Row.long(key: String): Long = (this[key] as? Number)?.toLong() ?: throw GuardFailure("STORAGE_UNAVAILABLE")
fun Row.int(key: String): Int = long(key).toInt()
fun Row.bytes(key: String): ByteArray = this[key] as? ByteArray ?: throw GuardFailure("STORAGE_UNAVAILABLE")

object RuntimeSchema {
    const val CURRENT_VERSION = 2

    val EXTRA_STATEMENTS = listOf(
        "ALTER TABLE policy_operation ADD COLUMN next_retry_mono_ms INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE policy_operation ADD COLUMN retry_boot_id TEXT",
        """CREATE TABLE parent_credential (
            singleton_id INTEGER PRIMARY KEY CHECK (singleton_id = 1),
            protected_record BLOB NOT NULL, updated_at_ms INTEGER NOT NULL
        )""",
        """CREATE TABLE parent_auth_throttle (
            singleton_id INTEGER PRIMARY KEY CHECK (singleton_id = 1),
            failures INTEGER NOT NULL DEFAULT 0, lock_level INTEGER NOT NULL DEFAULT 0,
            wait_started_mono_ms INTEGER, wait_duration_ms INTEGER NOT NULL DEFAULT 0, boot_id TEXT
        )""",
        """CREATE TABLE parent_action_ticket (
            token_hash TEXT PRIMARY KEY, action TEXT NOT NULL, session_id TEXT,
            state_version INTEGER NOT NULL, issued_mono_ms INTEGER NOT NULL,
            boot_id TEXT NOT NULL, consumed INTEGER NOT NULL DEFAULT 0 CHECK (consumed IN (0,1))
        )""",
        """CREATE TABLE native_monitor (
            session_id TEXT PRIMARY KEY REFERENCES control_session(id),
            cycle_id TEXT NOT NULL, generation INTEGER NOT NULL, protected_selection BLOB NOT NULL,
            desired_restriction TEXT NOT NULL CHECK (desired_restriction IN ('restricted','allowed','clear_own')),
            cursor_json TEXT, monitor_active INTEGER NOT NULL DEFAULT 0 CHECK (monitor_active IN (0,1)),
            updated_at_ms INTEGER NOT NULL
        )""",
        """CREATE TABLE session_sequence (
            singleton_id INTEGER PRIMARY KEY CHECK (singleton_id = 1),
            last_state_version INTEGER NOT NULL DEFAULT 0
        )""",
        "INSERT INTO session_sequence(singleton_id,last_state_version) VALUES(1,0)",
        "INSERT INTO parent_auth_throttle(singleton_id) VALUES(1)",
    )
    fun initialize(db: SqlDatabase, baseSchema: String, wallMs: Long) {
        db.transaction {
            executeScript(db, baseSchema)
            EXTRA_STATEMENTS.forEach { db.execute(it) }
            db.run("INSERT INTO schema_migration(version,migration_hash,applied_at_ms) VALUES(1,?,?)",
                sha256(baseSchema + EXTRA_STATEMENTS.joinToString(";")), wallMs)
        }
    }

    fun version(db: SqlDatabase): Int = db.one("SELECT MAX(version) AS version FROM schema_migration")!!.int("version")

    fun migrateToV2(db: SqlDatabase, migration: String, wallMs: Long) {
        requireGuard(db.one("PRAGMA foreign_keys")?.long("foreign_keys") == 0L, "STORAGE_UNAVAILABLE")
        db.transaction {
            requireGuard(version(db) == 1, "STORAGE_UNAVAILABLE")
            executeScript(db, migration)
            requireGuard(db.query("PRAGMA foreign_key_check").isEmpty(), "STORAGE_UNAVAILABLE")
            db.run("INSERT INTO schema_migration(version,migration_hash,applied_at_ms) VALUES(?,?,?)",
                CURRENT_VERSION, sha256(migration), wallMs)
        }
    }

    private fun executeScript(db: SqlDatabase, sql: String) {
        sql.lineSequence().filterNot { it.trimStart().startsWith("--") }
            .joinToString("\n").split(';').map { it.trim() }.filter { it.isNotEmpty() }
            .forEach { db.execute(it) }
    }
}
