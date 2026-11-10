package com.chmu.byephone.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** All UI mutations enter here; system events have separate native-only methods. */
class PolicyCoordinator(
    internal val db: SqlDatabase,
    internal val clock: TimeAuthority,
    internal val bank: QuestionBank,
    internal val platform: PlatformPolicy,
    private val vault: SecretVault,
    internal val autoApplyPolicies: Boolean = true,
) {
    internal val store = ControlStore(db, clock)
    private val auth = ParentAuth(db, clock, vault)
    private val commands = setOf("saveConfiguration", "startSession", "submitAnswer", "closeExplanation", "requestRest",
        "parentRelease", "endSession", "getLearningSummary", "exportDiagnostics")
    init {
        db.transaction {
            val existing = db.one("SELECT sha256 FROM content_bundle WHERE id=?", bank.id)
            requireGuard(existing == null || existing.string("sha256") == bank.hash, "CONTENT_SIGNATURE_INVALID")
            if (existing == null) db.run("INSERT INTO content_bundle(id,version,sha256,signature_key_id,schema_version,status,private_path,activated_at_ms,created_at_ms) VALUES(?,?,?,?,1,'active',?,?,?)",
                bank.id, bank.version, bank.hash, if (bank.development) "development-only" else "embedded-apk", "embedded:${bank.id}", clock.now().wallMs, clock.now().wallMs)
        }
    }
    @Synchronized fun handle(method: String, input: JSONObject = JSONObject()): JSONObject {
        val requestId = input.optString("requestId", "")
        return try {
            if (method in commands) return executeCommand(method, input)
            val result = when (method) {
                "getCapabilities" -> platform.capabilities().json()
                "getSnapshot" -> snapshot()
                "getConfiguration" -> configuration()
                "getParentStatus" -> auth.status()
                "getContentStatus" -> bank.summary()
                "getCurrentPaper" -> currentPaper(input.requiredString("paperId"))
                "initializeParentSecret" -> auth.initialize(input.requiredString("password", 12))
                "recoverParentSecret" -> auth.recover(input.requiredString("recoveryCode", 128), input.requiredString("newPassword", 12))
                "verifyParentSecret" -> db.transaction {
                    requireGuard(input.requiredInt("expectedStateVersion") == store.version()
                        && input.nullableString("sessionId") == store.session()?.string("id"), "STALE_STATE")
                    auth.verify(input.requiredString("password", 128), input.requiredString("action"), store.session()?.string("id"), store.version())
                }
                "rotateRecoveryCode" -> db.transaction {
                    authorize(input, "rotateRecoveryCode")
                    auth.rotateRecoveryCode()
                }
                "reconcile" -> { reconcile(true); obj("reconciled" to true) }
                else -> throw GuardFailure("INVALID_ARGUMENT")
            }
            response(requestId, result.optString("error", "OK"), result)
        } catch (e: GuardFailure) { response(requestId, e.code, JSONObject()) }
        catch (_: JSONException) { response(requestId, "INVALID_ARGUMENT", JSONObject()) }
        catch (_: Exception) { response(requestId, "STORAGE_UNAVAILABLE", JSONObject()) }
    }
    private fun response(id: String, code: String, result: JSONObject): JSONObject {
        val state = try { snapshot() } catch (_: Exception) {
            obj("sessionId" to null, "stateVersion" to -1, "phase" to null, "health" to "UNAVAILABLE",
                "runtimeHold" to "STORAGE_UNAVAILABLE", "restrictionStatus" to "unknown", "verificationLevel" to "requested")
        }
        return obj("requestId" to id, "code" to code, "result" to result, "snapshot" to state)
    }
    private fun executeCommand(name: String, envelope: JSONObject): JSONObject {
        val id = envelope.requiredString("requestId", 128)
        val digest = commandDigest(name, envelope)
        val body = try {
            db.transaction {
                db.one("SELECT * FROM command_result WHERE request_id=?", id)?.let {
                    requireGuard(it.string("command_name") == name && it.string("input_digest") == digest, "REQUEST_ID_CONFLICT")
                    return@transaction JSONObject(it.string("result_json"))
                }
                requireGuard(envelope.requiredInt("expectedStateVersion") == store.version()
                    && envelope.nullableString("sessionId") == store.session()?.string("id"), "STALE_STATE")
                val p = envelope.optJSONObject("payload") ?: throw GuardFailure("INVALID_ARGUMENT")
                val result = when (name) {
                    "saveConfiguration" -> saveConfiguration(p)
                    "startSession" -> startSession(p)
                    "submitAnswer" -> submitAnswer(p, id)
                    "closeExplanation" -> closeExplanation(p)
                    "requestRest" -> requestRest(p)
                    "parentRelease" -> parentRelease(p)
                    "endSession" -> endSession(p)
                    "getLearningSummary" -> learningSummary(p)
                    "exportDiagnostics" -> diagnostics(p)
                    else -> throw GuardFailure("INVALID_ARGUMENT")
                }
                if (name !in setOf("getLearningSummary", "exportDiagnostics")) store.bump()
                store.audit(name)
                obj("code" to "OK", "result" to result).also { cache(id, name, digest, it) }
            }
        } catch (e: GuardFailure) {
            val failure = obj("code" to e.code, "result" to JSONObject())
            if (e.code !in setOf("REQUEST_ID_CONFLICT", "CONTENT_UNAVAILABLE", "STORAGE_UNAVAILABLE", "POLICY_APPLY_FAILED")) {
                db.transaction { if (db.one("SELECT request_id FROM command_result WHERE request_id=?", id) == null) cache(id, name, digest, failure) }
            }
            failure
        }
        if (autoApplyPolicies && body.getString("code") == "OK") drainPolicyOperations()
        return response(id, body.getString("code"), body.getJSONObject("result"))
    }
    private fun cache(id: String, name: String, digest: String, result: JSONObject) {
        db.run("INSERT INTO command_result(request_id,session_id,command_name,input_digest,result_json,created_at_ms) VALUES(?,?,?,?,?,?)",
            id, store.session()?.string("id"), name, digest, result.toString(), clock.now().wallMs)
    }
    private fun authorize(p: JSONObject, action: String) = auth.consume(p.nullableString("authorizationTicket"), action, store.session()?.string("id"), store.version())
    @Synchronized fun registerSelection(platformName: String, identifiers: List<String>): String = db.transaction {
        requireGuard(store.session() == null, "INVALID_PHASE")
        requireGuard(platformName in setOf("android", "ios", "harmony"), "UNSUPPORTED_PLATFORM")
        requireGuard(identifiers.isNotEmpty() && identifiers.size <= 100 && identifiers.toSet().size == identifiers.size
            && identifiers.all { it.isNotBlank() && it.length <= 256 }, "INVALID_ARGUMENT")
        val id = opaqueId()
        val encoded = JSONArray(identifiers.sorted()).toString()
        db.run("INSERT INTO selected_app_set(id,platform,semantics,protected_payload,selection_hash,capability_version,created_at_ms) VALUES(?,?,'selected_apps',?,?,?,?)",
            id, platformName, vault.seal(encoded.toByteArray()), sha256(encoded), Rules.VERSION, clock.now().wallMs)
        id
    }
    @Synchronized fun selectionIdentifiers(id: String): List<String> {
        val row = db.one("SELECT protected_payload FROM selected_app_set WHERE id=?", id) ?: throw GuardFailure("INVALID_ARGUMENT")
        return JSONArray(String(vault.open(row.bytes("protected_payload")), Charsets.UTF_8)).strings()
    }
    private fun configuration(): JSONObject = db.transaction {
        val c = store.config() ?: return@transaction obj(
            "configured" to false, "revision" to 0,
            "entertainmentMinutes" to Rules.DEFAULT_ENTERTAINMENT_MINUTES,
            "restMinutes" to Rules.DEFAULT_REST_MINUTES,
        )
        obj("configured" to true, "revision" to c.int("revision"), "schoolStage" to c.string("school_stage"),
            "gradeTag" to c.optionalString("grade_tag"), "deviceScenario" to c.string("device_scenario"), "controlMode" to c.string("control_mode"),
            "selectedAppSetId" to c.optionalString("selected_app_set_id"), "selectedApplicationCount" to selectionIdentifiers(c.string("selected_app_set_id")).size,
            "dailyEntertainmentLimitSeconds" to null,
            "entertainmentMinutes" to c.int("entertainment_minutes"), "restMinutes" to c.int("rest_minutes"))
    }
    private fun saveConfiguration(p: JSONObject): JSONObject {
        requireGuard(store.session() == null, "INVALID_PHASE"); authorize(p, "saveConfiguration")
        val c = store.config()
        requireGuard(p.requiredInt("expectedConfigRevision") == (c?.int("revision") ?: 0), "STALE_STATE")
        val stage = p.requiredString("schoolStage"); val scenario = p.requiredString("deviceScenario"); val mode = p.requiredString("controlMode")
        val grade = p.nullableString("gradeTag")
        requireGuard(stage in Rules.STAGES && scenario in setOf("child_own", "parent_loan") && mode in setOf("standard", "managed")
            && (grade == null || grade.length in 1..20), "INVALID_ARGUMENT")
        val selection = db.one("SELECT * FROM selected_app_set WHERE id=?", p.requiredString("selectedAppSetId")) ?: throw GuardFailure("INVALID_ARGUMENT")
        val entertainment = if (p.has("entertainmentMinutes")) p.requiredInt("entertainmentMinutes")
            else c?.int("entertainment_minutes") ?: Rules.DEFAULT_ENTERTAINMENT_MINUTES
        val rest = if (p.has("restMinutes")) p.requiredInt("restMinutes")
            else c?.int("rest_minutes") ?: Rules.DEFAULT_REST_MINUTES
        requireGuard(entertainment in 1..Rules.MAX_DURATION_MINUTES && rest in 1..Rules.MAX_DURATION_MINUTES,
            "INVALID_ARGUMENT")
        val revision = (c?.int("revision") ?: 0) + 1
        db.run("""INSERT OR REPLACE INTO app_config(singleton_id,rule_version,school_stage,grade_tag,device_scenario,
            control_mode,selected_app_set_id,daily_limit_seconds,revision,updated_at_ms,entertainment_minutes,rest_minutes)
            VALUES(1,?,?,?,?,?,?,NULL,?,?,?,?)""",
            Rules.VERSION, stage, grade, scenario, mode, selection.string("id"), revision, clock.now().wallMs,
            entertainment, rest)
        return obj("configRevision" to revision)
    }
    private fun startSession(p: JSONObject): JSONObject {
        requireGuard(store.session() == null, "INVALID_PHASE"); authorize(p, "startSession")
        val c = store.config() ?: throw GuardFailure("INVALID_ARGUMENT")
        requireGuard(p.requiredInt("configRevision") == c.int("revision"), "STALE_STATE")
        val caps = platform.capabilities(); caps.checkStart(c.string("control_mode"))
        val selection = db.one("SELECT platform FROM selected_app_set WHERE id=?", c.string("selected_app_set_id"))!!
        requireGuard(selection.string("platform") == caps.platform, "CORE_CAPABILITY_UNVERIFIED")
        bank.checkReady(c.string("school_stage"), c.optionalString("grade_tag"))
        val id = opaqueId(); val now = clock.now()
        val config = obj("schoolStage" to c.string("school_stage"), "gradeTag" to c.optionalString("grade_tag"),
            "deviceScenario" to c.string("device_scenario"), "controlMode" to c.string("control_mode"),
            "measurementPrecision" to caps.measurementPrecision,
            "entertainmentMinutes" to c.int("entertainment_minutes"), "restMinutes" to c.int("rest_minutes"))
        db.run("INSERT INTO control_session(id,rule_version,config_snapshot_json,phase,health,state_version,selected_app_set_id,started_at_ms,updated_at_ms) VALUES(?,?,?,'ARMING_PLAY','PENDING',?,?,?,?)",
            id, Rules.VERSION, config.toString(), store.version() + 1, c.string("selected_app_set_id"), now.wallMs, now.wallMs)
        val cycle = store.prepareCycle(id, "session_start", "session-start:$id")
        return obj("sessionId" to id, "cycleId" to cycle.string("id"))
    }
    private fun activePaper(p: JSONObject): Pair<Row, Row> {
        val s = store.session() ?: throw GuardFailure("INVALID_PHASE")
        requireGuard(s.string("phase") == "EXAM", "INVALID_PHASE")
        val paper = store.paper(s) ?: throw GuardFailure("CONTENT_UNAVAILABLE")
        requireGuard(p.requiredString("paperId") == paper.string("id") && p.requiredInt("expectedPaperRevision") == paper.int("revision"), "STALE_STATE")
        requireGuard(paper.string("status") == "ACTIVE", "CONTENT_UNAVAILABLE")
        requireGuard(s.optionalString("runtime_hold") == null, s.optionalString("runtime_hold") ?: "INVALID_PHASE")
        store.assertPaperIntegrity(paper.string("id")); return s to paper
    }
    private fun submitAnswer(p: JSONObject, requestId: String): JSONObject {
        val (s, paper) = activePaper(p)
        val instance = p.requiredString("questionInstanceId")
        requireGuard(instance == paper.optionalString("focus_instance_id"), "QUESTION_NOT_CURRENT")
        val q = db.one("SELECT * FROM paper_question WHERE instance_id=? AND paper_id=?", instance, paper.string("id")) ?: throw GuardFailure("QUESTION_NOT_CURRENT")
        requireGuard(q.string("status") in setOf("PENDING", "CORRECTION_REQUIRED"), "INVALID_PHASE")
        val definition = JSONObject(q.string("question_snapshot_json"))
        val grade = GradingEngine.grade(definition, p.optJSONObject("answer") ?: throw GuardFailure("INVALID_ANSWER_FORMAT"))
        val config = JSONObject(s.string("config_snapshot_json"))
        val extras = if (grade.correct) emptyList() else {
            requireGuard(bank.id == paper.string("bundle_id"), "CONTENT_UNAVAILABLE")
            val used = db.query("SELECT question_id FROM paper_question WHERE paper_id=?", listOf(paper.string("id"))).map { it.string("question_id") }.toSet()
            bank.extras(definition, config.getString("schoolStage"), config.nullableString("gradeTag"), used, "${paper.string("seed")}:$requestId")
        }
        requireGuard(grade.correct || extras.size == 2, "CONTENT_UNAVAILABLE")
        val attemptId = opaqueId(); val now = clock.now()
        val ordinal = db.one("SELECT COUNT(*) AS n FROM answer_attempt WHERE instance_id=?", instance)!!.int("n") + 1
        db.run("INSERT INTO answer_attempt(id,request_id,paper_id,instance_id,attempt_ordinal,normalized_answer_json,result,added_question_count,revision_before,revision_after,created_at_ms) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
            attemptId, requestId, paper.string("id"), instance, ordinal, grade.normalizedAnswer.toString(), if (grade.correct) "CORRECT" else "INCORRECT", extras.size, paper.int("revision"), paper.int("revision") + 1, now.wallMs)
        if (grade.correct) {
            db.run("UPDATE paper_question SET status='CORRECT',answered_at_ms=? WHERE instance_id=?", now.wallMs, instance)
            db.run("UPDATE paper SET correct_count=correct_count+1,revision=revision+1 WHERE id=?", paper.string("id"))
            val next = db.one("SELECT instance_id FROM paper_question WHERE paper_id=? AND status<>'CORRECT' ORDER BY ordinal LIMIT 1", paper.string("id"))
            if (next == null) {
                store.assertPaperIntegrity(paper.string("id"))
                db.run("UPDATE paper SET status='COMPLETED',closed_at_ms=?,focus_instance_id=NULL WHERE id=?", now.wallMs, paper.string("id"))
                store.prepareCycle(s.string("id"), "paper_pass", "paper-pass:${paper.string("id")}")
            } else db.run("UPDATE paper SET focus_instance_id=? WHERE id=?", next.string("instance_id"), paper.string("id"))
        } else {
            extras.forEachIndexed { index, extra -> store.addQuestion(paper.string("id"), extra, paper.int("question_count") + index + 1, "penalty", attemptId) }
            db.run("UPDATE paper_question SET status='EXPLANATION',incorrect_count=incorrect_count+1 WHERE instance_id=?", instance)
            db.run("UPDATE paper SET question_count=question_count+2,incorrect_count=incorrect_count+1,revision=revision+1 WHERE id=?", paper.string("id"))
            if (paper.int("question_count") + 2 == Rules.QUESTION_LIMIT) store.startRest(s, db.one("SELECT * FROM paper WHERE id=?", paper.string("id"))!!, "paper_limit")
        }
        store.assertPaperIntegrity(paper.string("id"))
        return obj("grade" to if (grade.correct) "CORRECT" else "INCORRECT", "addedQuestionCount" to extras.size,
            "explanation" to if (grade.correct) null else definition.getString("explanation"), "paperRevision" to paper.int("revision") + 1)
    }
    private fun closeExplanation(p: JSONObject): JSONObject {
        val (_, paper) = activePaper(p); val id = p.requiredString("questionInstanceId")
        requireGuard(id == paper.optionalString("focus_instance_id"), "QUESTION_NOT_CURRENT")
        requireGuard(db.one("SELECT status FROM paper_question WHERE instance_id=?", id)?.string("status") == "EXPLANATION", "INVALID_PHASE")
        db.run("UPDATE paper_question SET status='CORRECTION_REQUIRED' WHERE instance_id=?", id)
        db.run("UPDATE paper SET revision=revision+1 WHERE id=?", paper.string("id"))
        return obj("questionState" to "CORRECTION_REQUIRED")
    }
    private fun requestRest(p: JSONObject): JSONObject {
        val (s, paper) = activePaper(p)
        db.run("UPDATE paper SET revision=revision+1 WHERE id=?", paper.string("id"))
        val durationMs = store.startRest(s, paper, "voluntary")
        return obj("restSeconds" to durationMs / 1000)
    }
    private fun parentRelease(p: JSONObject): JSONObject {
        val s = store.session() ?: throw GuardFailure("INVALID_PHASE"); authorize(p, "parentRelease")
        requireGuard(s.string("phase") in setOf("EXAM", "RESTING"), "INVALID_PHASE")
        val paper = store.paper(s); val rest = store.rest(s); val now = clock.now()
        if (paper != null) db.run("UPDATE paper SET status='PARENT_RELEASED',closed_at_ms=? WHERE id=?", now.wallMs, paper.string("id"))
        if (rest != null) db.run("UPDATE rest_session SET status='BYPASSED',finished_at_ms=? WHERE id=? AND status='ACTIVE'", now.wallMs, rest.string("id"))
        val scope = rest?.string("id") ?: paper?.string("id") ?: throw GuardFailure("INVALID_PHASE")
        return obj("cycleId" to store.prepareCycle(s.string("id"), "parent_override", "parent-override:$scope").string("id"))
    }
    private fun endSession(p: JSONObject): JSONObject {
        val s = store.session() ?: throw GuardFailure("INVALID_PHASE"); authorize(p, "endSession")
        val now = clock.now(); val id = s.string("id")
        db.run("UPDATE control_session SET phase='STOPPING',health='PENDING',runtime_hold=NULL WHERE id=?", id)
        db.run("UPDATE play_cycle SET status='REVOKED' WHERE session_id=? AND status IN ('PREPARING','ACTIVE')", id)
        db.run("UPDATE rest_session SET status='SESSION_ENDED',finished_at_ms=? WHERE session_id=? AND status='ACTIVE'", now.wallMs, id)
        db.run("UPDATE paper SET status='PARENT_RELEASED',closed_at_ms=? WHERE session_id=? AND status IN ('ACTIVE','PREPARING')", now.wallMs, id)
        db.run("UPDATE policy_operation SET status='CANCELLED',updated_at_ms=? WHERE session_id=? AND status IN ('QUEUED','EXECUTING','FAILED')", now.wallMs, id)
        store.queue(s, "CLEAR_OWN_POLICIES", store.cycle(s)?.int("monitor_generation") ?: 0, null)
        store.desired(id, "clear_own"); return obj("phase" to "STOPPING")
    }
    private fun currentPaper(id: String): JSONObject = db.transaction {
        val s = store.session() ?: throw GuardFailure("INVALID_PHASE")
        requireGuard(s.optionalString("current_paper_id") == id, "STALE_STATE")
        val p = store.paper(s) ?: throw GuardFailure("CONTENT_UNAVAILABLE")
        requireGuard(p.string("status") != "PREPARING", "CONTENT_UNAVAILABLE"); store.assertPaperIntegrity(id)
        val questions = db.query("SELECT * FROM paper_question WHERE paper_id=? ORDER BY ordinal", listOf(id)).map { q ->
            val definition = JSONObject(q.string("question_snapshot_json"))
            bank.publicQuestion(definition).put("instanceId", q.string("instance_id")).put("ordinal", q.int("ordinal"))
                .put("status", q.string("status")).put("incorrectCount", q.int("incorrect_count")).also {
                    if (q.string("status") != "PENDING") it.put("explanation", definition.getString("explanation"))
                }
        }
        obj("paperId" to id, "revision" to p.int("revision"), "status" to p.string("status"), "questionCount" to p.int("question_count"),
            "correctCount" to p.int("correct_count"), "focusInstanceId" to p.optionalString("focus_instance_id"), "questions" to JSONArray(questions))
    }
    private fun learningSummary(p: JSONObject): JSONObject {
        authorize(p, "viewHistory")
        return obj("papers" to JSONArray(db.query("SELECT id,school_stage,status,question_count,correct_count,incorrect_count,created_at_ms,closed_at_ms FROM paper ORDER BY rowid DESC LIMIT 100").map {
            obj("paperId" to it.string("id"), "schoolStage" to it.string("school_stage"), "status" to it.string("status"),
                "questionCount" to it.int("question_count"), "correctCount" to it.int("correct_count"), "incorrectCount" to it.int("incorrect_count"),
                "createdAtMs" to it.long("created_at_ms"), "closedAtMs" to it["closed_at_ms"])
        }))
    }
    private fun diagnostics(p: JSONObject): JSONObject {
        authorize(p, "exportDiagnostics")
        return obj("schemaVersion" to 1, "ruleVersion" to Rules.VERSION, "platform" to platform.capabilities().platform,
            "phase" to (store.session()?.string("phase") ?: "IDLE"), "events" to JSONArray(db.query("SELECT event_code,state_version,created_at_ms FROM audit_event ORDER BY sequence DESC LIMIT 200").map {
                obj("code" to it.string("event_code"), "stateVersion" to it["state_version"], "atMs" to it.long("created_at_ms"))
            }))
    }
    @Synchronized fun snapshot(): JSONObject = db.transaction { store.snapshot() }
    @Synchronized fun drainPolicyOperations(force: Boolean = false) = PolicyExecutor(this).drain(force)
    @Synchronized fun observeUsage(sessionId: String, cycleId: String, generation: Int, cumulativeMs: Long): String = SystemEvents(this).observeUsage(sessionId, cycleId, generation, cumulativeMs)
    @Synchronized fun thresholdReached(sessionId: String, cycleId: String, generation: Int, eventKey: String): String = SystemEvents(this).threshold(sessionId, cycleId, generation, eventKey)
    @Synchronized fun markHold(reason: String) = SystemEvents(this).hold(reason)
    @Synchronized fun reconcile(forceRetry: Boolean = false) = SystemEvents(this).reconcile(forceRetry)
}
