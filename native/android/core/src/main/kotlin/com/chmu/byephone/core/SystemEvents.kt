package com.chmu.byephone.core

import org.json.JSONObject

internal class SystemEvents(private val core: PolicyCoordinator) {
    private val db = core.db
    private val store = core.store
    private val clock = core.clock
    fun observeUsage(sessionId: String, cycleId: String, generation: Int, cumulativeMs: Long): String {
        requireGuard(cumulativeMs >= 0, "INVALID_ARGUMENT")
        var exhausted = false
        val result = db.transaction {
            val s = store.session() ?: return@transaction "STALE"
            val c = store.cycle(s) ?: return@transaction "STALE"
            if (s.string("id") != sessionId || s.string("phase") != "PLAYING" || c.string("id") != cycleId || c.int("monitor_generation") != generation) return@transaction "STALE"
            if (s.optionalString("runtime_hold") != null) return@transaction "DEFERRED"
            requireGuard(cumulativeMs >= ((c["observed_used_ms"] as? Number)?.toLong() ?: 0), "STALE_STATE")
            db.run("UPDATE play_cycle SET observed_used_ms=? WHERE id=?", cumulativeMs, cycleId)
            exhausted = cumulativeMs >= c.long("budget_ms")
            "APPLIED"
        }
        return if (exhausted) threshold(sessionId, cycleId, generation, "usage:$cycleId:$generation") else result
    }
    fun threshold(sessionId: String, cycleId: String, generation: Int, eventKey: String): String {
        requireGuard(eventKey.length in 1..200, "INVALID_ARGUMENT")
        val platform = core.platform.capabilities().platform
        val outcome = db.transaction {
            if (db.one("SELECT outcome FROM processed_system_event WHERE platform=? AND session_id=? AND event_key=?", platform, sessionId, eventKey) != null) return@transaction "DUPLICATE"
            val s = store.session(); val c = s?.let(store::cycle)
            val valid = s != null && c != null && s.string("id") == sessionId && s.string("phase") == "PLAYING"
                && c.string("id") == cycleId && c.string("status") == "ACTIVE" && c.int("monitor_generation") == generation
            val result = if (valid) "APPLIED" else "STALE"
            if (db.one("SELECT id FROM control_session WHERE id=?", sessionId) != null) db.run("INSERT INTO processed_system_event(platform,session_id,event_key,monitor_generation,outcome,created_at_ms) VALUES(?,?,?,?,?,?)",
                platform, sessionId, eventKey, generation, result, clock.now().wallMs)
            if (!valid) return@transaction result
            val session = s!!; val config = JSONObject(session.string("config_snapshot_json")); val paper = opaqueId(); val now = clock.now()
            db.run("UPDATE play_cycle SET status='EXHAUSTED',exhausted_at_ms=?,observed_used_ms=CASE WHEN measurement_precision='threshold_only' THEN NULL ELSE MAX(COALESCE(observed_used_ms,0),?) END WHERE id=?", now.wallMs, c!!.long("budget_ms"), cycleId)
            db.run("INSERT INTO paper(id,session_id,source_cycle_id,rule_version,bundle_id,seed,school_stage,grade_tag,status,created_at_ms) VALUES(?,?,?,?,?,?,?,?,'PREPARING',?)",
                paper, sessionId, cycleId, Rules.VERSION, core.bank.id, opaqueId(), config.getString("schoolStage"), config.nullableString("gradeTag"), now.wallMs)
            db.run("UPDATE control_session SET phase='EXAM',health='PENDING',current_paper_id=? WHERE id=?", paper, sessionId)
            val key = store.queue(session, "APPLY_RESTRICTION", generation, cycleId)
            db.run("UPDATE policy_operation SET status='QUEUED',attempts=0,next_retry_mono_ms=0,last_error_code=NULL WHERE operation_key=?", key)
            store.desired(sessionId, "restricted"); store.bump(sessionId); store.audit("USAGE_THRESHOLD_REACHED", sessionId)
            result
        }
        if (outcome == "APPLIED") preparePaper()
        if (core.autoApplyPolicies) core.drainPolicyOperations()
        return outcome
    }
    fun preparePaper() {
        try {
            db.transaction {
                val s = store.session() ?: return@transaction
                if (s.string("phase") != "EXAM") return@transaction
                val p = store.paper(s) ?: return@transaction
                if (p.string("status") != "PREPARING") return@transaction
                requireGuard(core.bank.id == p.string("bundle_id"), "CONTENT_UNAVAILABLE")
                val questions = core.bank.initial(p.string("school_stage"), p.optionalString("grade_tag"), p.string("seed"))
                val ids = questions.mapIndexed { index, q -> store.addQuestion(p.string("id"), q, index + 1, "initial", null) }
                db.run("UPDATE paper SET status='ACTIVE',focus_instance_id=? WHERE id=?", ids.first(), p.string("id"))
                db.run("UPDATE control_session SET runtime_hold=CASE WHEN runtime_hold='CONTENT_UNAVAILABLE' THEN NULL ELSE runtime_hold END WHERE id=?", s.string("id"))
                store.assertPaperIntegrity(p.string("id")); store.bump(s.string("id"))
            }
        } catch (_: GuardFailure) { hold("CONTENT_UNAVAILABLE") }
    }
    fun hold(reason: String) {
        requireGuard(reason in setOf("CLOCK_UNTRUSTED", "STORAGE_UNAVAILABLE", "CONTENT_UNAVAILABLE", "POLICY_RECOVERY_REQUIRED"), "INVALID_ARGUMENT")
        db.transaction {
            val s = store.session() ?: return@transaction
            if (s.optionalString("runtime_hold") == reason) return@transaction
            db.run("UPDATE control_session SET runtime_hold=?,health='DEGRADED' WHERE id=?", reason, s.string("id"))
            if (s.string("phase") == "PLAYING") {
                val c = store.cycle(s)!!; val key = store.queue(s, "APPLY_RESTRICTION", c.int("monitor_generation"), c.string("id"))
                db.run("UPDATE policy_operation SET status='QUEUED',attempts=0,next_retry_mono_ms=0 WHERE operation_key=?", key)
                store.desired(s.string("id"), "restricted")
            }
            store.bump(s.string("id")); store.audit(reason, s.string("id"))
        }
        if (core.autoApplyPolicies) core.drainPolicyOperations()
    }
    fun reconcile(forceRetry: Boolean) {
        db.transaction {
            val s = store.session() ?: return@transaction
            if (s.string("phase") == "RESTING") {
                val rest = store.rest(s) ?: throw GuardFailure("STORAGE_UNAVAILABLE")
                if (rest.string("status") == "ACTIVE") {
                    val now = clock.now(); val elapsed = now.monotonicMs - rest.long("started_monotonic_ms")
                    if (rest.string("boot_session_id") != now.bootId || elapsed < 0) {
                        if (s.optionalString("runtime_hold") != "CLOCK_UNTRUSTED") {
                            db.run("UPDATE control_session SET runtime_hold='CLOCK_UNTRUSTED',health='DEGRADED' WHERE id=?", s.string("id"))
                            store.bump(s.string("id")); store.audit("CLOCK_UNTRUSTED")
                        }
                    } else if (elapsed >= rest.long("duration_ms") && s.optionalString("runtime_hold") != "CLOCK_UNTRUSTED") {
                        val key = "rest-expired:${rest.string("id") }"
                        db.run("UPDATE rest_session SET status='EXPIRED',release_grant_key=?,finished_at_ms=? WHERE id=? AND status='ACTIVE'", key, now.wallMs, rest.string("id"))
                        store.prepareCycle(s.string("id"), "rest_expired", key); store.bump(s.string("id")); store.audit("REST_EXPIRED")
                    }
                }
            }
            val latest = store.session() ?: return@transaction
            if (core.platform.capabilities().missingPermissions.isNotEmpty() && latest.string("health") != "UNAVAILABLE") {
                db.run("UPDATE control_session SET health='UNAVAILABLE' WHERE id=?", latest.string("id"))
                store.bump(latest.string("id")); store.audit("AUTHORIZATION_REVOKED")
            }
        }
        preparePaper()
        val s = db.transaction { store.session() }; val c = s?.let { db.transaction { store.cycle(it) } }
        if (s?.string("phase") == "PLAYING" && c != null && ((c["observed_used_ms"] as? Number)?.toLong() ?: 0) >= c.long("budget_ms"))
            threshold(s.string("id"), c.string("id"), c.int("monitor_generation"), "usage:${c.string("id")}:${c.int("monitor_generation")}")
        if (core.autoApplyPolicies) core.drainPolicyOperations(forceRetry)
        refreshPlatformObservation()
    }
    private fun refreshPlatformObservation() {
        val session = db.transaction { store.session() } ?: return
        val missing = core.platform.capabilities().missingPermissions.isNotEmpty()
        // Query native state outside the write transaction; never report a cached request as a fresh observation.
        val receipt = if (missing) PolicyReceipt(false, "unknown", "requested", errorCode = "PERMISSION_REQUIRED")
            else try { core.platform.inspect(session.string("id")) } catch (_: Exception) { PolicyReceipt(false) }
        db.transaction {
            val latest = store.session() ?: return@transaction
            if (latest.string("id") != session.string("id")) return@transaction
            val now = clock.now()
            db.run("UPDATE platform_snapshot SET authorization_status=?,observed_restriction=?,verification_level=?,last_checked_at_ms=? WHERE session_id=?",
                if (missing) "revoked" else "authorized", receipt.observedRestriction, receipt.verificationLevel, now.wallMs, latest.string("id"))
            val cycle = store.cycle(latest)
            val canResume = receipt.success && latest.optionalString("runtime_hold") == null &&
                (latest.string("phase") in setOf("EXAM", "RESTING") ||
                    latest.string("phase") == "PLAYING" && receipt.monitorGeneration == cycle?.int("monitor_generation"))
            val health = when {
                missing -> "UNAVAILABLE"
                !receipt.success -> "DEGRADED"
                latest.string("health") == "UNAVAILABLE" && canResume -> "ACTIVE"
                else -> latest.string("health")
            }
            if (health != latest.string("health")) {
                db.run("UPDATE control_session SET health=? WHERE id=?", health, latest.string("id"))
                store.bump(latest.string("id")); store.audit("PLATFORM_HEALTH_RECONCILED", latest.string("id"))
            }
        }
    }
}
