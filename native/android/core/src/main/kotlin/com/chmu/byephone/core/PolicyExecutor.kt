package com.chmu.byephone.core

import org.json.JSONObject

/** OS calls stay outside the SQL transaction, with generation checks on both sides. */
internal class PolicyExecutor(private val core: PolicyCoordinator) {
    private val db = core.db
    private val store = core.store
    private fun applicable(op: Row, s: Row?): Boolean {
        if (s == null || s.string("id") != op.string("session_id")) return false
        val kind = op.string("kind"); val phase = s.string("phase")
        if (kind == "CLEAR_OWN_POLICIES") return phase == "STOPPING"
        val cycle = store.cycle(s) ?: return false
        if (cycle.string("id") != op.optionalString("cycle_id") || cycle.int("monitor_generation") != op.int("target_generation")) return false
        return when (kind) {
            "ARM_MONITOR", "RELEASE_RESTRICTION" -> phase == "ARMING_PLAY" && s.optionalString("runtime_hold") !in setOf("CLOCK_UNTRUSTED", "CONTENT_UNAVAILABLE", "STORAGE_UNAVAILABLE")
            "APPLY_RESTRICTION" -> phase in setOf("ARMING_PLAY", "EXAM", "RESTING") || phase == "PLAYING" && s.optionalString("runtime_hold") != null
            else -> false
        }
    }
    fun drain(force: Boolean) {
        val attempted = mutableSetOf<String>()
        repeat(8) {
            val op = db.transaction {
                val s = store.session() ?: return@transaction null
                val now = core.clock.now()
                db.query("SELECT * FROM policy_operation WHERE session_id=? AND status IN ('QUEUED','EXECUTING','FAILED') ORDER BY rowid", listOf(s.string("id"))).firstOrNull { row ->
                    if (!applicable(row, s)) {
                        db.run("UPDATE policy_operation SET status='CANCELLED' WHERE id=?", row.string("id")); false
                    } else {
                        val dependency = JSONObject(row.string("intent_json")).nullableString("dependsOn")
                        row.string("id") !in attempted && (dependency == null || db.one("SELECT status FROM policy_operation WHERE operation_key=?", dependency)?.string("status") == "SUCCEEDED") &&
                            (force || row.int("attempts") < 5 && (row.optionalString("retry_boot_id") != now.bootId || row.long("next_retry_mono_ms") <= now.monotonicMs))
                    }
                }?.also { db.run("UPDATE policy_operation SET status='EXECUTING',attempts=attempts+1,updated_at_ms=? WHERE id=?", now.wallMs, it.string("id")) }
            } ?: return
            attempted.add(op.string("id"))
            val payload = JSONObject(op.string("intent_json"))
            val cycle = op.optionalString("cycle_id")?.let { db.one("SELECT * FROM play_cycle WHERE id=?", it) }
            val budgetMs = cycle?.long("budget_ms") ?: Rules.BUDGET_MS
            val intent = PolicyIntent(op.string("operation_key"), op.string("kind"), op.string("session_id"), op.optionalString("cycle_id"),
                op.int("target_generation"), payload.getString("selectionId"), payload.getString("mode"),
                budgetMs - ((cycle?.get("observed_used_ms") as? Number)?.toLong() ?: 0), budgetMs)
            var receipt = try { core.platform.perform(intent) } catch (_: Exception) { PolicyReceipt(false, errorCode = "POLICY_APPLY_FAILED") }
            if (intent.kind == "ARM_MONITOR" && receipt.success && receipt.monitorGeneration != intent.generation)
                receipt = PolicyReceipt(false, errorCode = "MONITOR_REGISTRATION_FAILED")
            if (intent.kind == "RELEASE_RESTRICTION" && receipt.success && (receipt.monitorGeneration != intent.generation || receipt.observedRestriction != "allowed"))
                receipt = PolicyReceipt(false, errorCode = "POLICY_APPLY_FAILED")
            if (intent.kind == "CLEAR_OWN_POLICIES" && receipt.success && receipt.observedRestriction != "allowed")
                receipt = PolicyReceipt(false, errorCode = "POLICY_CLEANUP_PENDING")
            db.transaction {
                val s = store.session()
                if (!applicable(op, s)) {
                    db.run("UPDATE policy_operation SET status='CANCELLED' WHERE id=?", op.string("id"))
                    // A late OS acknowledgement must not advance a newer generation.
                    if (s != null && s.string("phase") != "PLAYING") {
                        val c = store.cycle(s)
                        val key = store.queue(s, if (s.string("phase") == "STOPPING") "CLEAR_OWN_POLICIES" else "APPLY_RESTRICTION", c?.int("monitor_generation") ?: 0,
                            if (s.string("phase") == "STOPPING") null else c?.string("id"))
                        db.run("UPDATE policy_operation SET status='QUEUED',next_retry_mono_ms=0 WHERE operation_key=?", key)
                    }
                    return@transaction
                }
                val session = s!!; val now = core.clock.now()
                if (!receipt.success) {
                    val code = when (intent.kind) { "ARM_MONITOR" -> "MONITOR_REGISTRATION_FAILED"; "CLEAR_OWN_POLICIES" -> "POLICY_CLEANUP_PENDING"; else -> receipt.errorCode ?: "POLICY_APPLY_FAILED" }
                    val delay = (1000L shl op.int("attempts").coerceAtMost(5)).coerceAtMost(30_000)
                    db.run("UPDATE policy_operation SET status='FAILED',last_error_code=?,platform_receipt_json=?,next_retry_mono_ms=?,retry_boot_id=?,updated_at_ms=? WHERE id=?",
                        code, receipt.json().toString(), now.monotonicMs + delay, now.bootId, now.wallMs, op.string("id"))
                    db.run("UPDATE control_session SET health='DEGRADED',runtime_hold=COALESCE(runtime_hold,'POLICY_RECOVERY_REQUIRED') WHERE id=?", session.string("id"))
                    db.run("UPDATE platform_snapshot SET observed_restriction=?,verification_level=?,last_checked_at_ms=? WHERE session_id=?",receipt.observedRestriction,receipt.verificationLevel,now.wallMs,session.string("id"))
                    store.bump(session.string("id")); store.audit(code); return@transaction
                }
                db.run("UPDATE policy_operation SET status='SUCCEEDED',last_error_code=NULL,platform_receipt_json=?,updated_at_ms=? WHERE id=?", receipt.json().toString(), now.wallMs, op.string("id"))
                when (intent.kind) {
                    "ARM_MONITOR" -> {
                        db.run("UPDATE play_cycle SET platform_monitor_ref=? WHERE id=?", receipt.reference, intent.cycleId)
                        db.run("UPDATE platform_snapshot SET active_monitor_generation=? WHERE session_id=?", intent.generation, session.string("id"))
                        store.queue(session, "RELEASE_RESTRICTION", intent.generation, intent.cycleId, intent.operationKey)
                    }
                    "RELEASE_RESTRICTION" -> {
                        db.run("UPDATE play_cycle SET status='ACTIVE',active_at_ms=COALESCE(active_at_ms,?) WHERE id=?", now.wallMs, intent.cycleId)
                        db.run("UPDATE control_session SET phase='PLAYING',health='ACTIVE',runtime_hold=NULL WHERE id=?", session.string("id"))
                        store.desired(session.string("id"), "allowed")
                    }
                    "CLEAR_OWN_POLICIES" -> {
                        db.run("UPDATE control_session SET phase='IDLE',health='ACTIVE',runtime_hold=NULL,ended_at_ms=? WHERE id=?", now.wallMs, session.string("id"))
                        db.run("UPDATE policy_operation SET status='CANCELLED' WHERE session_id=? AND status IN ('QUEUED','EXECUTING','FAILED')", session.string("id"))
                    }
                    "APPLY_RESTRICTION" -> {
                        db.run("UPDATE control_session SET runtime_hold=CASE WHEN runtime_hold='POLICY_RECOVERY_REQUIRED' AND phase<>'PLAYING' THEN NULL ELSE runtime_hold END WHERE id=?", session.string("id"))
                        if (session.string("phase") in setOf("EXAM", "RESTING")) db.run("UPDATE control_session SET health=CASE WHEN runtime_hold IS NULL THEN 'ACTIVE' ELSE 'DEGRADED' END WHERE id=?", session.string("id"))
                    }
                }
                db.run("UPDATE platform_snapshot SET observed_restriction=?,verification_level=?,last_checked_at_ms=? WHERE session_id=?", receipt.observedRestriction, receipt.verificationLevel, now.wallMs, session.string("id"))
                store.bump(session.string("id")); store.audit("POLICY_${intent.kind}_SUCCEEDED", session.string("id"))
            }
        }
    }
}
