package com.chmu.byephone.core

import org.json.JSONObject

/** Relational state is authoritative. Every method that writes runs inside the caller's SQL transaction. */
internal class ControlStore(val db: SqlDatabase, val clock: TimeAuthority) {
    fun session(): Row? = db.one("SELECT * FROM control_session WHERE ended_at_ms IS NULL")
    fun version(): Int = db.one("SELECT last_state_version FROM session_sequence WHERE singleton_id=1")!!.int("last_state_version")
    fun bump(sessionId: String? = session()?.string("id")): Int {
        val version = version() + 1
        db.run("UPDATE session_sequence SET last_state_version=? WHERE singleton_id=1", version)
        if (sessionId != null) db.run("UPDATE control_session SET state_version=?,updated_at_ms=? WHERE id=?", version, clock.now().wallMs, sessionId)
        return version
    }
    fun config(): Row? = db.one("SELECT * FROM app_config WHERE singleton_id=1")
    fun cycle(session: Row): Row? = session.optionalString("current_cycle_id")?.let { db.one("SELECT * FROM play_cycle WHERE id=?", it) }
    fun paper(session: Row): Row? = session.optionalString("current_paper_id")?.let { db.one("SELECT * FROM paper WHERE id=?", it) }
    fun rest(session: Row): Row? = session.optionalString("current_rest_id")?.let { db.one("SELECT * FROM rest_session WHERE id=?", it) }

    fun snapshot(): JSONObject {
        val session = session()
        val cycle = session?.let(::cycle)
        val paper = session?.let(::paper)
        val rest = session?.let(::rest)
        val sessionConfig = session?.let { JSONObject(it.string("config_snapshot_json")) }
        val savedConfig = if (session == null) config() else null
        val entertainmentMinutes = sessionConfig?.optInt("entertainmentMinutes", Rules.DEFAULT_ENTERTAINMENT_MINUTES)
            ?: savedConfig?.int("entertainment_minutes") ?: Rules.DEFAULT_ENTERTAINMENT_MINUTES
        val restMinutes = sessionConfig?.optInt("restMinutes", Rules.DEFAULT_REST_MINUTES)
            ?: savedConfig?.int("rest_minutes") ?: Rules.DEFAULT_REST_MINUTES
        val budgetMs = cycle?.long("budget_ms") ?: entertainmentMinutes * Rules.MILLIS_PER_MINUTE
        val restDurationMs = rest?.long("duration_ms") ?: restMinutes * Rules.MILLIS_PER_MINUTE
        val platform = session?.let { db.one("SELECT * FROM platform_snapshot WHERE session_id=?", it.string("id")) }
        val operation = session?.let { db.one("SELECT id,last_error_code FROM policy_operation WHERE session_id=? AND status IN ('QUEUED','EXECUTING','FAILED') ORDER BY rowid LIMIT 1", it.string("id")) }
        var hold = session?.optionalString("runtime_hold")
        var remaining: Long? = null
        if (rest?.string("status") == "ACTIVE") {
            val now = clock.now()
            val elapsed = now.monotonicMs - rest.long("started_monotonic_ms")
            if (rest.string("boot_session_id") == now.bootId && elapsed >= 0 && hold != "CLOCK_UNTRUSTED") {
                remaining = ((restDurationMs - elapsed).coerceAtLeast(0) + 999) / 1000
            } else hold = "CLOCK_UNTRUSTED"
        }
        val usedMs = cycle?.get("observed_used_ms") as? Number
        return obj(
            "sessionId" to session?.string("id"), "stateVersion" to version(),
            "phase" to (session?.string("phase") ?: "IDLE"), "health" to (session?.string("health") ?: "PENDING"),
            "runtimeHold" to hold, "ruleVersion" to Rules.VERSION,
            "cycleId" to cycle?.string("id"), "paperId" to paper?.string("id"), "restId" to rest?.string("id"),
            "budgetSeconds" to budgetMs / 1000, "restDurationSeconds" to restDurationMs / 1000,
            "observedUsedSeconds" to usedMs?.toLong()?.div(1000),
            "measurementPrecision" to (cycle?.string("measurement_precision") ?: "threshold_only"),
            "questionCount" to paper?.int("question_count"), "correctCount" to paper?.int("correct_count"),
            "paperRevision" to paper?.int("revision"), "restRemainingSeconds" to remaining,
            "restReason" to rest?.string("trigger_reason"),
            "restrictionStatus" to (platform?.string("observed_restriction") ?: "unknown"),
            "verificationLevel" to (platform?.string("verification_level") ?: "requested"),
            "pendingOperationId" to operation?.string("id"), "lastPolicyError" to operation?.optionalString("last_error_code"),
        )
    }

    fun audit(code: String, sessionId: String? = session()?.string("id")) {
        db.run("INSERT INTO audit_event(session_id,category,event_code,state_version,redacted_payload_json,created_at_ms) VALUES(?,?,?,?,?,?)",
            sessionId, "control", code, version(), "{}", clock.now().wallMs)
        db.run("DELETE FROM audit_event WHERE sequence NOT IN (SELECT sequence FROM audit_event ORDER BY sequence DESC LIMIT 2000)")
    }

    fun queue(session: Row, kind: String, generation: Int, cycleId: String?, dependsOn: String? = null): String {
        val key = "${session.string("id")}:${cycleId ?: "session"}:$kind"
        val config = JSONObject(session.string("config_snapshot_json"))
        val intent = obj("selectionId" to session.string("selected_app_set_id"), "mode" to config.getString("controlMode"), "dependsOn" to dependsOn)
        val now = clock.now()
        db.run("INSERT OR IGNORE INTO policy_operation(id,session_id,cycle_id,operation_key,kind,target_generation,intent_json,status,attempts,created_at_ms,updated_at_ms) VALUES(?,?,?,?,?,?,?,'QUEUED',0,?,?)",
            opaqueId(), session.string("id"), cycleId, key, kind, generation, intent.toString(), now.wallMs, now.wallMs)
        return key
    }

    fun prepareCycle(sessionId: String, source: String, grantKey: String): Row {
        db.one("SELECT * FROM play_cycle WHERE grant_key=?", grantKey)?.let { return it }
        val session = db.one("SELECT * FROM control_session WHERE id=? AND ended_at_ms IS NULL", sessionId) ?: throw GuardFailure("STALE_STATE")
        db.run("UPDATE play_cycle SET status='REVOKED' WHERE session_id=? AND status IN ('PREPARING','ACTIVE')", sessionId)
        db.run("UPDATE policy_operation SET status='CANCELLED',updated_at_ms=? WHERE session_id=? AND status IN ('QUEUED','EXECUTING','FAILED')", clock.now().wallMs, sessionId)
        val ordinal = db.one("SELECT COALESCE(MAX(ordinal),0) AS n FROM play_cycle WHERE session_id=?", sessionId)!!.int("n") + 1
        val id = opaqueId()
        val config = JSONObject(session.string("config_snapshot_json"))
        val budgetMs = config.optInt("entertainmentMinutes", Rules.DEFAULT_ENTERTAINMENT_MINUTES) * Rules.MILLIS_PER_MINUTE
        db.run("INSERT INTO play_cycle(id,session_id,ordinal,budget_ms,observed_used_ms,measurement_precision,grant_source,grant_key,monitor_generation,status,prepared_at_ms) VALUES(?,?,?,?,0,?,?,?,?, 'PREPARING',?)",
            id, sessionId, ordinal, budgetMs, config.getString("measurementPrecision"), source, grantKey, ordinal, clock.now().wallMs)
        db.run("UPDATE play_cycle SET observed_used_ms=NULL WHERE id=? AND measurement_precision='threshold_only'", id)
        db.run("UPDATE control_session SET phase='ARMING_PLAY',health='PENDING',runtime_hold=NULL,current_cycle_id=?,current_paper_id=NULL,current_rest_id=NULL WHERE id=?", id, sessionId)
        val updated = db.one("SELECT * FROM control_session WHERE id=?", sessionId)!!
        val restrict = queue(updated, "APPLY_RESTRICTION", ordinal, id)
        queue(updated, "ARM_MONITOR", ordinal, id, restrict)
        desired(sessionId, "restricted")
        return db.one("SELECT * FROM play_cycle WHERE id=?", id)!!
    }

    fun desired(sessionId: String, restriction: String) {
        val now = clock.now()
        db.run("INSERT OR IGNORE INTO platform_snapshot(session_id,state_version,authorization_status,desired_restriction,observed_restriction,verification_level,last_checked_at_ms) VALUES(?,?,'unknown',?,'unknown','requested',?)",
            sessionId, version(), restriction, now.wallMs)
        db.run("UPDATE platform_snapshot SET desired_restriction=?,observed_restriction='unknown',verification_level='requested',state_version=?,last_checked_at_ms=? WHERE session_id=?", restriction, version(), now.wallMs, sessionId)
    }

    fun startRest(session: Row, paper: Row, reason: String): Long {
        val existing = db.one("SELECT duration_ms FROM rest_session WHERE source_paper_id=?", paper.string("id"))
        if (existing != null) return existing.long("duration_ms")
        val config = JSONObject(session.string("config_snapshot_json"))
        val durationMs = config.optInt("restMinutes", Rules.DEFAULT_REST_MINUTES) * Rules.MILLIS_PER_MINUTE
        val now = clock.now()
        val id = opaqueId()
        db.run("UPDATE paper SET status=?,closed_at_ms=? WHERE id=?", if (reason == "paper_limit") "CAPPED" else "ABANDONED_REST", now.wallMs, paper.string("id"))
        db.run("INSERT INTO rest_session(id,session_id,source_paper_id,trigger_reason,duration_ms,started_wall_ms,started_monotonic_ms,boot_session_id,expected_wall_deadline_ms,status) VALUES(?,?,?,?,?,?,?,?,?,'ACTIVE')",
            id, session.string("id"), paper.string("id"), reason, durationMs, now.wallMs, now.monotonicMs, now.bootId, now.wallMs + durationMs)
        db.run("UPDATE control_session SET phase='RESTING',current_rest_id=? WHERE id=?", id, session.string("id"))
        desired(session.string("id"), "restricted")
        return durationMs
    }

    fun assertPaperIntegrity(paperId: String) {
        val paper = db.one("SELECT * FROM paper WHERE id=?", paperId) ?: throw GuardFailure("STORAGE_UNAVAILABLE")
        if (paper.string("status") == "PREPARING") return
        val counts = db.one("SELECT COUNT(*) AS n,COALESCE(SUM(CASE WHEN status='CORRECT' THEN 1 ELSE 0 END),0) AS c FROM paper_question WHERE paper_id=?", paperId)!!
        requireGuard(counts.int("n") == paper.int("question_count") && counts.int("c") == paper.int("correct_count")
            && paper.int("question_count") == Rules.INITIAL_COUNT + Rules.EXTRA_COUNT * paper.int("incorrect_count"), "STORAGE_UNAVAILABLE")
        for (subject in Rules.SUBJECTS) {
            val n = db.one("SELECT COUNT(*) AS n FROM paper_question WHERE paper_id=? AND origin='initial' AND subject=?", paperId, subject)!!.int("n")
            requireGuard(n == 2, "STORAGE_UNAVAILABLE")
        }
    }

    fun addQuestion(paperId: String, definition: JSONObject, ordinal: Int, origin: String, attemptId: String?): String {
        val instance = opaqueId()
        val paper = db.one("SELECT bundle_id FROM paper WHERE id=?", paperId)!!
        db.run("INSERT INTO paper_question(instance_id,paper_id,ordinal,question_id,bundle_id,subject,origin,origin_attempt_id,question_snapshot_json,answer_key_ref,status) VALUES(?,?,?,?,?,?,?,?,?,?,'PENDING')",
            instance, paperId, ordinal, definition.getString("id"), paper.string("bundle_id"), definition.getString("subject"), origin, attemptId,
            definition.toString(), "${paper.string("bundle_id")}:${definition.getString("id")}")
        return instance
    }
}
