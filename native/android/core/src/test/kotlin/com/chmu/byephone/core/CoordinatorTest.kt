package com.chmu.byephone.core

import com.chmu.byephone.jvm.JdbcDatabase
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.DynamicTest.dynamicTest
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.CountDownLatch
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import kotlin.test.*

private val root = Path.of(System.getProperty("project.root"))
private val rawBundle = Files.readString(root.resolve("content/development/bundle.json"))
private val vectors = JSONObject(Files.readString(root.resolve("docs/spec/acceptance-vectors-v1.json")))

private fun migrateDurations(db: SqlDatabase, now: Long) {
    db.execute("PRAGMA foreign_keys=OFF")
    try {
        val migration = Files.readString(root.resolve("docs/spec/migration-v2-durations.sql"))
        RuntimeSchema.migrateToV2(db, migration, now)
    } finally {
        db.execute("PRAGMA foreign_keys=ON")
    }
}
private class TestClock : TimeAuthority {
    var mono = 1000L; var wall = 1_800_000_000_000L; var boot = "b1"
    override fun now() = ClockMark(wall, mono, boot)
    fun advance(ms: Long) { mono += ms; wall += ms }
}
private class TestVault : SecretVault {
    val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    override fun seal(plaintext: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.ENCRYPT_MODE, key); iv + doFinal(plaintext)
    }
    override fun open(ciphertext: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, ciphertext.copyOfRange(0,12))); doFinal(ciphertext.copyOfRange(12,ciphertext.size))
    }
}
private class TestPlatform : PlatformPolicy {
    var monitor: Int? = null; var restricted = false; var fail: String? = null; var releaseAttempts = 0
    var permissions = emptyList<String>()
    val calls = mutableListOf<String>()
    override fun capabilities() = Capabilities("android","test","test","foreground_interception",groupQuotaSupported=true,
        canOpenQuizFromShield=true,supportsManagedMode=false,missingPermissions=permissions,developmentBuild=true)
    override fun perform(intent: PolicyIntent): PolicyReceipt {
        calls += intent.kind
        if (intent.kind == "RELEASE_RESTRICTION") releaseAttempts++
        if (intent.kind == fail) return PolicyReceipt(false)
        when (intent.kind) {
            "APPLY_RESTRICTION" -> restricted = true
            "ARM_MONITOR" -> monitor = intent.generation
            "RELEASE_RESTRICTION" -> { if (monitor != intent.generation) return PolicyReceipt(false); restricted=false }
            "CLEAR_OWN_POLICIES" -> { restricted=false; monitor=null }
        }
        return PolicyReceipt(true,if(restricted) "restricted" else "allowed","query_verified",monitor,"test-monitor")
    }
    override fun inspect(sessionId: String) = PolicyReceipt(true,if(restricted) "restricted" else "allowed","query_verified",monitor)
}
private class FaultBank : QuestionBank(rawBundle, true) {
    var shortExtras = false
    override fun extras(current: JSONObject, stage: String, grade: String?, used: Set<String>, seed: String): List<JSONObject> =
        super.extras(current,stage,grade,used,seed).let { if(shortExtras) it.take(1) else it }
}
private class FaultDatabase(val inner: JdbcDatabase) : SqlDatabase {
    var writesUntilFailure: Int? = null
    override fun query(sql: String,args: List<Any?>) = inner.query(sql,args)
    override fun execute(sql: String,args: List<Any?>) {
        writesUntilFailure?.let { if(it == 0) { writesUntilFailure=null; throw IllegalStateException("injected transaction interruption") }; writesUntilFailure=it-1 }
        inner.execute(sql,args)
    }
    override fun <T> transaction(block: () -> T): T = inner.transaction(block)
}
private class Fixture : AutoCloseable {
    val path = Files.createTempFile("byephone-contract-", ".sqlite")
    val jdbc = JdbcDatabase(path.toString()); val db = FaultDatabase(jdbc); val clock=TestClock(); val vault=TestVault(); val platform=TestPlatform(); val bank=FaultBank()
    lateinit var core: PolicyCoordinator
    val saved = mutableMapOf<String,JSONObject>()
    var recoveryCode = ""
    init {
        RuntimeSchema.initialize(db,Files.readString(root.resolve("docs/spec/schema-v1.sql")),clock.wall)
        migrateDurations(db, clock.wall)
        core=PolicyCoordinator(db,clock,bank,platform,vault,false)
        recoveryCode=ok(core.handle("initializeParentSecret",obj("password" to "613579"))).getString("recoveryCode")
        val selection=core.registerSelection("android", listOf("test.game"))
        command("saveConfiguration",obj("expectedConfigRevision" to 0,"schoolStage" to "primary","gradeTag" to null,"deviceScenario" to "child_own","controlMode" to "standard","selectedAppSetId" to selection,"authorizationTicket" to ticket("saveConfiguration"))).also(::ok)
        command("startSession",obj("configRevision" to 1,"authorizationTicket" to ticket("startSession"))).also(::ok)
        core.drainPolicyOperations()
        assertEquals("PLAYING",core.snapshot().getString("phase"))
    }
    fun ok(response: JSONObject): JSONObject { assertEquals("OK",response.getString("code"),response.toString()); return response.getJSONObject("result") }
    fun ticket(action: String): String = ok(core.handle("verifyParentSecret",obj("password" to "613579","action" to action,"sessionId" to core.snapshot().nullableString("sessionId"),"expectedStateVersion" to core.snapshot().getInt("stateVersion")))).getString("authorizationTicket")
    fun envelope(p: JSONObject,id: String=opaqueId()): JSONObject = obj("requestId" to id,"sessionId" to core.snapshot().nullableString("sessionId"),"expectedStateVersion" to core.snapshot().getInt("stateVersion"),"payload" to p)
    fun command(name: String,p: JSONObject,id: String=opaqueId()): JSONObject = core.handle(name,saved.getOrPut(id){envelope(p,id)})
    fun paper(): Row = db.one("SELECT * FROM paper ORDER BY rowid DESC LIMIT 1")!!
    fun current(): Row = db.one("SELECT * FROM paper_question WHERE instance_id=?",paper().string("focus_instance_id"))!!
    fun paperPayload() = obj("paperId" to paper().string("id"),"expectedPaperRevision" to paper().int("revision"))
    fun exam() {
        val s=core.snapshot(); val cycle=db.one("SELECT * FROM play_cycle WHERE id=?",s.getString("cycleId"))!!
        core.thresholdReached(s.getString("sessionId"),s.getString("cycleId"),cycle.int("monitor_generation"),opaqueId())
        core.drainPolicyOperations(); assertEquals("EXAM",core.snapshot().getString("phase"))
    }
    fun answer(correct: Boolean,id: String=opaqueId()): JSONObject {
        if(saved.containsKey(id)) return core.handle("submitAnswer",saved.getValue(id))
        val q=current(); val d=JSONObject(q.string("question_snapshot_json"))
        val value=if(d.getString("answerType")=="english_select2") {
            val answers=d.getJSONArray("correctOptionIds").strings()
            val wrong=(0 until d.getJSONArray("options").length()).map { d.getJSONArray("options").getJSONObject(it).getString("id") }.first { it !in answers }
            obj("optionIds" to JSONArray(if(correct)answers else listOf(answers.first(),wrong)))
        } else obj("text" to if(correct)d.getJSONArray("acceptedAnswers").getString(0) else if(d.getString("answerType")=="poem_text") "错误答案" else "999999")
        return command("submitAnswer",paperPayload().put("questionInstanceId",q.string("instance_id")).put("answer",value),id)
    }
    fun closeExplanation() = command("closeExplanation",paperPayload().put("questionInstanceId",current().string("instance_id")))
    fun count(table:String)=db.one("SELECT COUNT(*) AS n FROM $table")!!.int("n")
    override fun close() { jdbc.close(); Files.deleteIfExists(path); Files.deleteIfExists(Path.of("$path-wal")); Files.deleteIfExists(Path.of("$path-shm")) }
}

class CoordinatorTest {
    @TestFactory fun gradingVectors() = vectors.getJSONArray("gradingVectors").let { cases -> (0 until cases.length()).map { i ->
        val v=cases.getJSONObject(i)
        dynamicTest(v.getString("id")) {
            val q=obj("normalizationVersion" to "1.0.0","answerType" to v.getString("kind"))
            val answer=if(v.getString("kind")=="english_select2") {
                q.put("options",JSONArray(v.getJSONArray("options").strings().map { obj("id" to it,"text" to it) })).put("correctOptionIds",v.getJSONArray("correct"))
                obj("optionIds" to v.get("input"))
            } else {
                q.put("acceptedAnswers",v.getJSONArray("accepted")).put("mathAnswerMode",v.optString("mode","token")).put("caseSensitive",v.optBoolean("caseSensitive",true))
                obj("text" to v.get("input"))
            }
            val actual=try { if(GradingEngine.grade(q,answer).correct) "CORRECT" else "INCORRECT" } catch(e:GuardFailure){e.code}
            assertEquals(v.getString("expected"),actual)
        }
    }}
    @TestFactory fun stateVectors() = vectors.getJSONArray("stateVectors").let { cases -> (0 until cases.length()).map { i ->
        val v=cases.getJSONObject(i)
        dynamicTest(v.getString("id")+" "+v.getString("description")) { Fixture().use { f ->
            val initial=v.getJSONObject("initial"); val phase=initial.getString("phase")
            if(phase in setOf("EXAM","RESTING")) {
                f.exam()
                repeat(initial.optInt("incorrect",0)) { f.ok(f.answer(false)); if(initial.optString("questionState")!="EXPLANATION" || it<initial.optInt("incorrect")-1) f.ok(f.closeExplanation()) }
                repeat(initial.optInt("correct",0)){f.ok(f.answer(true))}
                if(phase=="RESTING") f.ok(f.command("requestRest",f.paperPayload()))
            }
            if(phase=="PLAYING") f.db.run("UPDATE play_cycle SET observed_used_ms=?,monitor_generation=? WHERE status='ACTIVE'",initial.optLong("usedSeconds",0)*1000,initial.optInt("generation",1))
            if(phase=="STOPPING") f.ok(f.command("endSession",obj("authorizationTicket" to f.ticket("endSession"))))
            if(phase=="ARMING_PLAY") {
                f.exam(); f.ok(f.command("parentRelease",obj("authorizationTicket" to f.ticket("parentRelease"))))
                f.platform.fail="ARM_MONITOR"
            }
            val originalPaper=f.db.one("SELECT id FROM paper ORDER BY rowid DESC LIMIT 1")?.string("id")
            val baseGrants=f.count("play_cycle"); val baseRest=f.count("rest_session"); val basePapers=f.count("paper"); val baseAttempts=f.count("answer_attempt")
            val baseRelease=f.platform.releaseAttempts
            var error:String?=null; var eventOutcome:String?=null
            val events=v.getJSONArray("events")
            for(k in 0 until events.length()) {
                val e=events.getJSONObject(k); val request=e.optString("requestId",opaqueId())
                val response:JSONObject?=when(e.getString("type")) {
                    "TRUSTED_GRADE" -> f.answer(e.getString("result")=="CORRECT",request)
                    "CLOSE_EXPLANATION" -> f.closeExplanation()
                    "REQUEST_REST" -> { f.clock.mono=e.optLong("monotonicMs",f.clock.mono); f.command("requestRest",f.paperPayload(),request) }
                    "RECONCILE" -> { f.clock.boot=e.optString("bootId",f.clock.boot); f.clock.mono=e.optLong("monotonicMs",f.clock.mono); f.core.reconcile(); null }
                    "REST_EXPIRED" -> { f.clock.mono=1000+Rules.REST_MS; f.core.reconcile(); null }
                    "PARENT_RELEASE" -> f.command("parentRelease",obj("authorizationTicket" to null),request)
                    "SUBMIT_WITH_CONTENT_FAILURE" -> { f.bank.shortExtras=true; f.answer(false,request) }
                    "SUBMIT_ANSWER" -> f.command("submitAnswer",f.paperPayload().put("questionInstanceId",f.current().string("instance_id")).put("answer",obj("text" to "x")),request)
                    "USAGE_THRESHOLD_REACHED" -> { val s=f.core.snapshot(); eventOutcome=f.core.thresholdReached(s.getString("sessionId"),s.getString("cycleId"),e.getInt("generation"),opaqueId()); null }
                    "MONITOR_REGISTRATION_FAILED" -> { f.core.drainPolicyOperations(); null }
                    "POLICY_CLEAR_FAILED" -> { f.platform.fail="CLEAR_OWN_POLICIES"; f.core.drainPolicyOperations(); error="POLICY_CLEANUP_PENDING"; null }
                    "ELAPSED" -> { f.clock.advance(e.getLong("seconds")*1000); f.core.reconcile(); null }
                    "SCREEN_LOCK", "LOCAL_MIDNIGHT" -> { f.core.reconcile(); null }
                    else -> error("Unhandled vector event")
                }
                if(response!=null && response.getString("code")!="OK") error=response.getString("code")
            }
            val s=f.core.snapshot(); val p=originalPaper?.let { f.db.one("SELECT * FROM paper WHERE id=?",it) }
            val q=p?.optionalString("focus_instance_id")?.let { f.db.one("SELECT status FROM paper_question WHERE instance_id=?",it) }
            val r=f.db.one("SELECT * FROM rest_session ORDER BY rowid DESC LIMIT 1")
            val result=obj("phase" to s.getString("phase"),"total" to p?.int("question_count"),"correct" to p?.int("correct_count"),"incorrect" to p?.int("incorrect_count"),
                "newGrantCount" to f.count("play_cycle")-baseGrants,"newBudgetSeconds" to f.db.one("SELECT budget_ms FROM play_cycle ORDER BY rowid DESC LIMIT 1")!!.long("budget_ms")/1000,"questionState" to q?.string("status"),
                "attemptCount" to f.count("answer_attempt")-baseAttempts,"restSeconds" to r?.long("duration_ms")?.div(1000),"paperStatus" to p?.string("status"),"newRestCount" to f.count("rest_session")-baseRest,
                "usedSeconds" to s.opt("observedUsedSeconds"),"restRemainingSeconds" to s.opt("restRemainingSeconds"),"requiresOldPaper" to (s.nullableString("paperId")!=null),"requiresImmediateNewPaper" to (s.getString("phase")=="EXAM"),
                "newPaperCount" to f.count("paper")-basePapers,"eventOutcome" to eventOutcome,"restStartMonotonicMs" to r?.long("started_monotonic_ms"),"error" to error,
                "dailyLimitApplied" to (f.db.one("SELECT daily_limit_seconds FROM app_config")!!["daily_limit_seconds"]!=null),"runtimeHold" to s.opt("runtimeHold"),"releaseAttemptCount" to f.platform.releaseAttempts-baseRelease)
            val expected=v.getJSONObject("expected")
            expected.keys().forEach { key -> assertEquals(expected.get(key).toString(),result.opt(key)?.toString(),"${v.getString("id")} field $key; $result") }
        }}
    }}

    @Test fun requestIdConflictAndNoAnswerLeak() = Fixture().use { f ->
        f.exam(); val original=f.paperPayload().put("questionInstanceId",f.current().string("instance_id")).put("answer",obj("optionIds" to JSONArray(listOf("bad","worse"))))
        val envelope=f.envelope(original,"same-id")
        assertEquals("INVALID_ANSWER_FORMAT",f.core.handle("submitAnswer",envelope).getString("code"))
        envelope.getJSONObject("payload").put("answer",obj("optionIds" to JSONArray(listOf("apple","banana"))))
        assertEquals("REQUEST_ID_CONFLICT",f.core.handle("submitAnswer",envelope).getString("code"))
        val json=f.core.handle("getCurrentPaper",obj("paperId" to f.paper().string("id"))).toString()
        assertFalse(json.contains("acceptedAnswers")); assertFalse(json.contains("correctOptionIds")); assertFalse(json.contains("explanation"))
        assertEquals(0,f.count("answer_attempt"))
    }
    @Test fun transactionInterruptionCannotCommitHalfPenalty() {
        for(point in 0..9) Fixture().use { f ->
            f.exam(); val before=f.core.snapshot().toString(); f.db.writesUntilFailure=point
            val result=f.answer(false)
            if(result.getString("code")!="OK") {
                assertEquals(0,f.count("answer_attempt")); assertEquals(6,f.count("paper_question")); assertEquals(0,f.paper().int("incorrect_count"))
                assertEquals(before,f.core.snapshot().toString())
            } else { assertEquals(1,f.count("answer_attempt")); assertEquals(8,f.count("paper_question")) }
        }
    }
    @Test fun finalAnswerAndRestRaceHaveOneWinner() = Fixture().use { f ->
        f.exam(); repeat(5){f.ok(f.answer(true))}
        val q=f.current(); val d=JSONObject(q.string("question_snapshot_json")); val answer=obj("text" to d.getJSONArray("acceptedAnswers").getString(0))
        val submit=f.envelope(f.paperPayload().put("questionInstanceId",q.string("instance_id")).put("answer",answer))
        val rest=f.envelope(f.paperPayload()); val secondDb=JdbcDatabase(f.path.toString())
        val second=PolicyCoordinator(secondDb,f.clock,f.bank,f.platform,f.vault,false)
        val start=CountDownLatch(1); val pool=Executors.newFixedThreadPool(2)
        val a=pool.submit<String>{start.await();f.core.handle("submitAnswer",submit).getString("code")}
        val b=pool.submit<String>{start.await();second.handle("requestRest",rest).getString("code")}
        start.countDown(); assertEquals(setOf("OK","STALE_STATE"),setOf(a.get(),b.get()))
        assertEquals(1,(f.count("play_cycle")-1)+f.count("rest_session")); pool.shutdown(); secondDb.close()
    }
    @Test fun parentRateLimitAndRecoverySurviveReopen() = Fixture().use { f ->
        fun wrong()=f.core.handle("verifyParentSecret",obj("password" to "000000","action" to "endSession","sessionId" to f.core.snapshot().getString("sessionId"),"expectedStateVersion" to f.core.snapshot().getInt("stateVersion")))
        repeat(4){assertEquals("PARENT_AUTH_FAILED",wrong().getString("code"))}; assertEquals("PARENT_AUTH_RATE_LIMITED",wrong().getString("code"))
        f.core=PolicyCoordinator(f.db,f.clock,f.bank,f.platform,f.vault,false)
        assertEquals("PARENT_AUTH_RATE_LIMITED",wrong().getString("code")); f.clock.advance(300_000)
        assertShortRecoveryCode(f.recoveryCode)
        val newCode=f.ok(f.core.handle("recoverParentSecret",obj("recoveryCode" to f.recoveryCode.lowercase(),"newPassword" to "927461"))).getString("recoveryCode")
        assertShortRecoveryCode(newCode)
        assertNotEquals(f.recoveryCode,newCode)
        assertEquals("PARENT_AUTH_FAILED",f.core.handle("recoverParentSecret",obj("recoveryCode" to f.recoveryCode,"newPassword" to "927461")).getString("code"))
    }
    private fun assertShortRecoveryCode(code: String) {
        assertTrue(code.matches(Regex("[23456789ABCDEFGHJKMNPQRSTUVWXYZ]{10}")))
        assertTrue(code.any(Char::isLetter) && code.any(Char::isDigit))
    }

    @Test fun legacyGroupedRecoveryCodeStillResetsPasswordAfterUpgrade() = Fixture().use { f ->
        val legacy = "0123456789abcdef".repeat(3).take(40)
        val row = f.db.one("SELECT protected_record FROM parent_credential WHERE singleton_id=1")!!
        val record = JSONObject(String(f.vault.open(row.bytes("protected_record")), Charsets.UTF_8))
        val salt = Base64.getUrlDecoder().decode(record.getString("recoverySalt"))
        val spec = PBEKeySpec(legacy.uppercase().toCharArray(), salt, record.getInt("iterations"), 256)
        val derived = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
            finally { spec.clearPassword() }
        record.put("recoveryDerived", Base64.getUrlEncoder().withoutPadding().encodeToString(derived))
        f.db.run("UPDATE parent_credential SET protected_record=? WHERE singleton_id=1",
            f.vault.seal(record.toString().toByteArray(Charsets.UTF_8)))

        val input = obj("recoveryCode" to legacy.chunked(5).joinToString("-"), "newPassword" to "927461")
        val replacement = f.ok(f.core.handle("recoverParentSecret", input)).getString("recoveryCode")
        assertShortRecoveryCode(replacement)
        assertEquals("PARENT_AUTH_FAILED", f.core.handle("recoverParentSecret", input).getString("code"))
    }

    @Test fun rotateRecoveryCodeUsesScopedTicketWithoutChangingPasswordOrSession() = Fixture().use { f ->
        val before = f.core.snapshot()
        val originalReceipts = f.count("command_result")
        fun rotate(ticket: String?) = f.core.handle("rotateRecoveryCode", obj("authorizationTicket" to ticket))

        assertEquals("PARENT_AUTH_REQUIRED", rotate(null).getString("code"))
        assertEquals("PARENT_AUTH_REQUIRED", rotate(f.ticket("endSession")).getString("code"))
        val ticket = f.ticket("rotateRecoveryCode")
        val code = f.ok(rotate(ticket)).getString("recoveryCode")
        assertShortRecoveryCode(code)
        assertNotEquals(f.recoveryCode, code)
        assertEquals("PARENT_AUTH_REQUIRED", rotate(ticket).getString("code"))
        assertEquals("PARENT_AUTH_FAILED", f.core.handle("recoverParentSecret",
            obj("recoveryCode" to f.recoveryCode, "newPassword" to "927461")).getString("code"))
        f.ticket("endSession")
        assertEquals(before.toString(), f.core.snapshot().toString())
        assertEquals(originalReceipts, f.count("command_result"))
    }

    @Test fun outboxReopenNeverCreatesSecondGrant() = Fixture().use { f ->
        f.exam(); f.ok(f.command("parentRelease",obj("authorizationTicket" to f.ticket("parentRelease"))))
        f.platform.fail="RELEASE_RESTRICTION"; f.core.drainPolicyOperations(); assertEquals("ARMING_PLAY",f.core.snapshot().getString("phase"))
        f.core=PolicyCoordinator(f.db,f.clock,f.bank,f.platform,f.vault,false); f.platform.fail=null
        f.core.drainPolicyOperations(true); f.core.drainPolicyOperations(true)
        assertEquals("PLAYING",f.core.snapshot().getString("phase")); assertEquals(2,f.count("play_cycle"))
    }
    @Test fun parentTicketIsScopedAndOneUse() = Fixture().use { f ->
        f.exam(); val token=f.ticket("endSession")
        assertEquals("PARENT_AUTH_REQUIRED",f.command("parentRelease",obj("authorizationTicket" to token)).getString("code"))
        val id=opaqueId(); f.ok(f.command("endSession",obj("authorizationTicket" to token),id)); f.ok(f.command("endSession",obj("authorizationTicket" to token),id))
        f.core.drainPolicyOperations(); assertEquals("IDLE",f.core.snapshot().getString("phase"))
    }
    @Test fun releaseBankCannotUsePendingReviewContent() { assertFailsWith<GuardFailure>{QuestionBank(rawBundle,false)} }
    @Test fun permissionRestoreReconcilesHealthWithoutAnotherGrant() = Fixture().use { f ->
        val before=f.core.snapshot(); val grants=f.count("play_cycle")
        f.core.observeUsage(before.getString("sessionId"),before.getString("cycleId"),1,300000)
        f.platform.permissions=listOf("usage_access")
        f.core.reconcile()
        assertEquals("UNAVAILABLE",f.core.snapshot().getString("health"))
        assertEquals("unknown",f.core.snapshot().getString("restrictionStatus"))
        f.platform.permissions=emptyList()
        f.core.reconcile()
        val after=f.core.snapshot()
        assertEquals("ACTIVE",after.getString("health"))
        assertEquals("allowed",after.getString("restrictionStatus"))
        assertEquals(before.getString("cycleId"),after.getString("cycleId"))
        assertEquals(300,after.getInt("observedUsedSeconds"))
        assertEquals(grants,f.count("play_cycle"))
    }
    @Test fun restrictionSnapshotTracksNativeObservation() = Fixture().use { f ->
        f.exam(); f.platform.restricted=false; f.core.reconcile()
        assertEquals("allowed",f.core.snapshot().getString("restrictionStatus"))
        f.platform.restricted=true; f.core.reconcile()
        assertEquals("restricted",f.core.snapshot().getString("restrictionStatus"))
    }
    @Test fun v1UpgradePreservesExistingConfigurationAndActiveRest() {
        JdbcDatabase(":memory:").use { db ->
            RuntimeSchema.initialize(db, Files.readString(root.resolve("docs/spec/schema-v1.sql")), 1000)
            db.run("INSERT INTO selected_app_set VALUES('set','android','selected_apps',?,'hash','1.0.0',1000)",
                byteArrayOf(1))
            db.run("""INSERT INTO app_config(singleton_id,rule_version,school_stage,device_scenario,control_mode,
                selected_app_set_id,revision,updated_at_ms) VALUES(1,'1.0.0','junior','child_own','standard','set',4,1000)""")
            db.run("INSERT INTO content_bundle VALUES('bank','1','hash','test',1,'active','fixture',1000,1000)")
            db.run("""INSERT INTO control_session(id,rule_version,config_snapshot_json,phase,health,current_cycle_id,
                current_paper_id,current_rest_id,selected_app_set_id,started_at_ms,updated_at_ms)
                VALUES('session','1.0.0',?,'RESTING','ACTIVE','cycle','paper','rest','set',1000,2000)""",
                obj("schoolStage" to "junior", "controlMode" to "standard", "measurementPrecision" to "estimated").toString())
            db.run("""INSERT INTO play_cycle(id,session_id,ordinal,budget_ms,observed_used_ms,measurement_precision,
                grant_source,grant_key,monitor_generation,status,prepared_at_ms)
                VALUES('cycle','session',1,1200000,1200000,'estimated','session_start','grant',1,'EXHAUSTED',1000)""")
            db.run("""INSERT INTO paper(id,session_id,source_cycle_id,rule_version,bundle_id,seed,school_stage,status,created_at_ms)
                VALUES('paper','session','cycle','1.0.0','bank','seed','junior','ABANDONED_REST',2000)""")
            db.run("""INSERT INTO rest_session(id,session_id,source_paper_id,trigger_reason,duration_ms,started_wall_ms,
                started_monotonic_ms,boot_session_id,expected_wall_deadline_ms,status)
                VALUES('rest','session','paper','voluntary',3600000,2000,2000,'b1',3602000,'ACTIVE')""")

            migrateDurations(db, 3000)

            val config = db.one("SELECT * FROM app_config")!!
            assertEquals("junior", config.string("school_stage"))
            assertEquals(4, config.int("revision"))
            assertEquals("set", config.string("selected_app_set_id"))
            assertEquals(20, config.int("entertainment_minutes"))
            assertEquals(60, config.int("rest_minutes"))
            val snapshot = ControlStore(db, TestClock().apply { mono = 3000; wall = 3000 }).snapshot()
            assertEquals("RESTING", snapshot.getString("phase"))
            assertEquals("rest", snapshot.getString("restId"))
            assertEquals(1200, snapshot.getInt("budgetSeconds"))
            assertEquals(3600, snapshot.getInt("restDurationSeconds"))
            assertEquals(3599, snapshot.getInt("restRemainingSeconds"))
            assertEquals("cycle", db.one("SELECT source_cycle_id FROM paper")!!.string("source_cycle_id"))
            assertEquals(1L, db.one("PRAGMA foreign_keys")!!.long("foreign_keys"))
            assertTrue(db.query("PRAGMA foreign_key_check").isEmpty())
        }
    }

    @Test fun oneMinuteDurationsApplyAtBoundariesAndSurviveCoordinatorReopen() = Fixture().use { f ->
        f.ok(f.command("endSession", obj("authorizationTicket" to f.ticket("endSession"))))
        f.core.drainPolicyOperations()
        val config = f.ok(f.core.handle("getConfiguration"))
        fun save(entertainment: Any, rest: Any) = f.command("saveConfiguration", obj(
            "expectedConfigRevision" to config.getInt("revision"), "schoolStage" to config.getString("schoolStage"),
            "deviceScenario" to config.getString("deviceScenario"), "controlMode" to config.getString("controlMode"),
            "selectedAppSetId" to config.getString("selectedAppSetId"), "entertainmentMinutes" to entertainment,
            "restMinutes" to rest, "authorizationTicket" to f.ticket("saveConfiguration"),
        ))
        assertEquals("INVALID_ARGUMENT", save(0, 1).getString("code"))
        assertEquals("INVALID_ARGUMENT", save(1, 1.5).getString("code"))
        assertEquals("INVALID_ARGUMENT", save(121, 1).getString("code"))
        val revision = f.ok(save(1, 1)).getInt("configRevision")
        assertEquals(60, f.core.snapshot().getInt("budgetSeconds"))
        val started = f.ok(f.command("startSession", obj("configRevision" to revision,
            "authorizationTicket" to f.ticket("startSession"))))
        f.core.drainPolicyOperations()
        val session = started.getString("sessionId")
        val cycle = started.getString("cycleId")
        val generation = f.db.one("SELECT monitor_generation FROM play_cycle WHERE id=?", cycle)!!.int("monitor_generation")
        assertEquals("INVALID_PHASE", save(2, 2).getString("code"))
        f.core.observeUsage(session, cycle, generation, 59_999)
        assertEquals("PLAYING", f.core.snapshot().getString("phase"))
        f.core.observeUsage(session, cycle, generation, 60_000)
        f.core.drainPolicyOperations()
        assertEquals("EXAM", f.core.snapshot().getString("phase"))
        assertEquals(60, f.ok(f.command("requestRest", f.paperPayload())).getInt("restSeconds"))

        f.clock.advance(59_999)
        f.core = PolicyCoordinator(f.db, f.clock, f.bank, f.platform, f.vault, false)
        f.core.reconcile()
        assertEquals("RESTING", f.core.snapshot().getString("phase"))
        assertEquals(1, f.core.snapshot().getInt("restRemainingSeconds"))
        f.clock.advance(1)
        val previousCount = f.count("play_cycle")
        repeat(2) {
            f.core.reconcile()
            f.core.drainPolicyOperations()
        }
        val snapshot = f.core.snapshot()
        assertEquals("PLAYING", snapshot.getString("phase"))
        assertEquals(60, snapshot.getInt("budgetSeconds"))
        assertEquals(0, snapshot.getInt("observedUsedSeconds"))
        assertEquals(previousCount + 1, f.count("play_cycle"))
    }

    @Test fun wallClockChangeDoesNotFinishRest() = Fixture().use { f ->
        f.exam(); f.ok(f.command("requestRest",f.paperPayload())); f.clock.wall+=10*Rules.REST_MS; f.core.reconcile()
        assertEquals("RESTING",f.core.snapshot().getString("phase")); assertEquals(3600,f.core.snapshot().getInt("restRemainingSeconds"))
    }
}
