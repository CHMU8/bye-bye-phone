package com.chmu.byephone.guard

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.chmu.byephone.core.*
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class AndroidDatabase(context: Context) : SqlDatabase {
    private val database: SQLiteDatabase
    init {
        val path=context.getDatabasePath("guard-v1.sqlite"); path.parentFile?.mkdirs()
        database=SQLiteDatabase.openOrCreateDatabase(path,null)
        database.enableWriteAheadLogging()
        val version = database.version
        requireGuard(version in 0..RuntimeSchema.CURRENT_VERSION, "STORAGE_UNAVAILABLE")
        if (version < RuntimeSchema.CURRENT_VERSION) {
            database.setForeignKeyConstraintsEnabled(false)
            transaction {
                val now = System.currentTimeMillis()
                if (version == 0) {
                    val existing = query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name <> 'android_metadata'")
                    requireGuard(existing.isEmpty(), "STORAGE_UNAVAILABLE")
                    val base = context.assets.open("schema-v1.sql").bufferedReader().use { it.readText() }
                    RuntimeSchema.initialize(this, base, now)
                }
                val migration = context.assets.open("migration-v2-durations.sql").bufferedReader().use { it.readText() }
                RuntimeSchema.migrateToV2(this, migration, now)
                database.version = RuntimeSchema.CURRENT_VERSION
            }
        }
        database.setForeignKeyConstraintsEnabled(true)
    }
    @Synchronized override fun query(sql:String,args:List<Any?>):List<Row> = database.rawQuery(sql,args.map { it?.toString() }.toTypedArray()).use { cursor ->
        val rows=mutableListOf<Row>()
        while(cursor.moveToNext()) rows += (0 until cursor.columnCount).associate { i -> cursor.getColumnName(i) to when(cursor.getType(i)) {
            android.database.Cursor.FIELD_TYPE_NULL -> null
            android.database.Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(i)
            android.database.Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(i)
            android.database.Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(i)
            else -> cursor.getString(i)
        }}
        rows
    }
    @Synchronized override fun execute(sql:String,args:List<Any?>) { if(args.isEmpty()) database.execSQL(sql) else database.execSQL(sql,args.toTypedArray()) }
    @Synchronized override fun <T> transaction(block:()->T):T {
        if(database.inTransaction()) return block()
        database.beginTransactionNonExclusive()
        try { val value=block(); database.setTransactionSuccessful(); return value } finally { database.endTransaction() }
    }
}
class AndroidClock(private val context:Context):TimeAuthority {
    override fun now():ClockMark {
        val boot=Settings.Global.getInt(context.contentResolver,Settings.Global.BOOT_COUNT,-1)
        requireGuard(boot>=0,"CLOCK_UNTRUSTED")
        return ClockMark(System.currentTimeMillis(),SystemClock.elapsedRealtime(),boot.toString())
    }
}
class AndroidVault : SecretVault {
    private val key:SecretKey
        get() {
            val store=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (store.getKey("byephone.local.v1",null) as? SecretKey)?.let { return it }
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder("byephone.local.v1",KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true).setUserAuthenticationRequired(false).build()); generateKey()
            }
        }
    override fun seal(plaintext:ByteArray):ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.ENCRYPT_MODE,key); iv+doFinal(plaintext) }
    override fun open(ciphertext:ByteArray):ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,ciphertext.copyOfRange(0,12))); doFinal(ciphertext.copyOfRange(12,ciphertext.size))
    }
}
