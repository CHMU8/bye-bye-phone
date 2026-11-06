package com.chmu.byephone.jvm

import com.chmu.byephone.core.*
import java.sql.DriverManager

class JdbcDatabase(path: String) : SqlDatabase, AutoCloseable {
    private val connection = DriverManager.getConnection("jdbc:sqlite:$path")
    private var depth = 0
    init {
        connection.createStatement().use { it.execute("PRAGMA foreign_keys=ON"); it.execute("PRAGMA busy_timeout=5000"); it.execute("PRAGMA journal_mode=WAL") }
    }
    @Synchronized override fun query(sql: String, args: List<Any?>): List<Row> = connection.prepareStatement(sql).use { statement ->
        args.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
        statement.executeQuery().use { rs ->
            val rows = mutableListOf<Row>()
            while (rs.next()) rows += (1..rs.metaData.columnCount).associate { rs.metaData.getColumnLabel(it) to rs.getObject(it) }
            rows
        }
    }
    @Synchronized override fun execute(sql: String, args: List<Any?>) {
        connection.prepareStatement(sql).use { statement -> args.forEachIndexed { index, value -> statement.setObject(index + 1, value) }; statement.execute() }
    }
    @Synchronized override fun <T> transaction(block: () -> T): T {
        if (depth > 0) return block()
        connection.createStatement().use { it.execute("BEGIN IMMEDIATE") }; depth++
        try { val value = block(); connection.createStatement().use { it.execute("COMMIT") }; return value }
        catch (e: Throwable) { connection.createStatement().use { it.execute("ROLLBACK") }; throw e }
        finally { depth-- }
    }
    override fun close() = connection.close()
}
