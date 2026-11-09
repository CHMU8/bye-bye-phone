package com.chmu.byephone.preview

import com.chmu.byephone.core.*
import com.chmu.byephone.jvm.JdbcDatabase
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.SecretKeySpec
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

private class PreviewClock:TimeAuthority {
    var offset=0L; val boot=opaqueId(); private val start=System.nanoTime()
    override fun now()=ClockMark(System.currentTimeMillis()+offset,(System.nanoTime()-start)/1_000_000+offset,boot)
}
private class FileVault(path:Path):SecretVault {
    private val key:SecretKeySpec
    init {
        if(!Files.exists(path)) {
            val bytes=KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().encoded
            Files.write(path,bytes,StandardOpenOption.CREATE_NEW); Files.setPosixFilePermissions(path,PosixFilePermissions.fromString("rw-------"))
        }
        key=SecretKeySpec(Files.readAllBytes(path),"AES")
    }
    override fun seal(plaintext:ByteArray):ByteArray=Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.ENCRYPT_MODE,key);iv+doFinal(plaintext) }
    override fun open(ciphertext:ByteArray):ByteArray=Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,ciphertext.copyOfRange(0,12)));doFinal(ciphertext.copyOfRange(12,ciphertext.size)) }
}
private class PreviewPolicy:PlatformPolicy {
    var generation:Int?=null;var restriction="allowed"
    override fun capabilities()=Capabilities("android","desktop-preview","simulation","foreground_interception",groupQuotaSupported=true,
        canOpenQuizFromShield=false,supportsManagedMode=false,unresolvedValidationIds=listOf("PREVIEW_HAS_NO_DEVICE_CONTROL"),developmentBuild=true)
    override fun perform(intent:PolicyIntent):PolicyReceipt {
        when(intent.kind) {
            "APPLY_RESTRICTION" -> restriction="restricted"
            "ARM_MONITOR" -> generation=intent.generation
            "RELEASE_RESTRICTION" -> { if(generation!=intent.generation) return PolicyReceipt(false);restriction="allowed" }
            "CLEAR_OWN_POLICIES" -> { generation=null;restriction="allowed" }
        }
        return PolicyReceipt(true,restriction,"requested",generation,"simulation")
    }
    override fun inspect(sessionId:String)=PolicyReceipt(true,restriction,"requested",generation,"simulation")
}
fun main(args:Array<String>) {
    require(args.isNotEmpty()) { "Pass the repository root as the first argument" }
    val root=Path.of(args[0]).toAbsolutePath();val data=root.resolve(".runtime/preview");Files.createDirectories(data)
    Files.setPosixFilePermissions(data,PosixFilePermissions.fromString("rwx------"))
    val path=data.resolve("state.sqlite");val fresh=!Files.exists(path);val db=JdbcDatabase(path.toString());val clock=PreviewClock()
    if(fresh) RuntimeSchema.initialize(db,Files.readString(root.resolve("docs/spec/schema-v1.sql")),clock.now().wallMs)
    if (RuntimeSchema.version(db) == 1) {
        db.execute("PRAGMA foreign_keys=OFF")
        try {
            val migration = Files.readString(root.resolve("docs/spec/migration-v2-durations.sql"))
            RuntimeSchema.migrateToV2(db, migration, clock.now().wallMs)
        } finally {
            db.execute("PRAGMA foreign_keys=ON")
        }
    }
    requireGuard(RuntimeSchema.version(db) == RuntimeSchema.CURRENT_VERSION, "STORAGE_UNAVAILABLE")
    val core=PolicyCoordinator(db,clock,QuestionBank(Files.readString(root.resolve("content/development/bundle.json")),true),PreviewPolicy(),FileVault(data.resolve("key")))
    val server=HttpServer.create(InetSocketAddress("127.0.0.1",4318),0)
    server.executor=Executors.newSingleThreadExecutor()
    server.createContext("/rpc") { exchange ->
        val origin=exchange.requestHeaders.getFirst("Origin")
        val valid=exchange.requestMethod=="POST" && exchange.requestHeaders.getFirst("X-ByePhone-Preview")=="1"
            && (origin==null || origin in setOf("http://127.0.0.1:4173","http://localhost:4173"))
        if(!valid) { exchange.sendResponseHeaders(403,-1);exchange.close();return@createContext }
        val bytes=exchange.requestBody.readNBytes(65537)
        val response=try {
            require(bytes.size<=65536)
            val body=JSONObject(String(bytes,Charsets.UTF_8));val method=body.getString("method");val input=body.optJSONObject("input") ?: JSONObject()
            when(method) {
                "pickManagedApplications" -> obj("code" to "OK","result" to obj("selectionId" to core.registerSelection("android",listOf("preview.game.a","preview.game.b")),"count" to 2))
                "requestPlatformAuthorization" -> obj("code" to "OK","result" to obj("previewOnly" to true))
                "previewExhaustUsage" -> {
                    val s=core.snapshot();val c=db.one("SELECT * FROM play_cycle WHERE id=?",s.getString("cycleId"))!!
                    core.observeUsage(s.getString("sessionId"),c.string("id"),c.int("monitor_generation"),c.long("budget_ms"))
                    obj("code" to "OK","snapshot" to core.snapshot())
                }
                "previewAdvanceRest" -> {
                    clock.offset += core.snapshot().getLong("restDurationSeconds") * 1000
                    core.reconcile()
                    obj("code" to "OK","snapshot" to core.snapshot())
                }
                else -> { if(method=="getSnapshot") core.reconcile();core.handle(method,input) }
            }
        } catch(e:GuardFailure) { obj("code" to e.code) } catch(_:Exception) { obj("code" to "INVALID_ARGUMENT") }
        val output=response.toString().toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.set("Content-Type","application/json; charset=utf-8");exchange.responseHeaders.set("Cache-Control","no-store")
        exchange.sendResponseHeaders(200,output.size.toLong());exchange.responseBody.use { it.write(output) };exchange.close()
    }
    server.start();println("Preview native core listening on http://127.0.0.1:4318. Device control is simulated.")
}
