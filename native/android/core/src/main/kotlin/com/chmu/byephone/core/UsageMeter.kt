package com.chmu.byephone.core

import org.json.JSONObject
import kotlin.math.abs

data class UsageSignal(val atMs: Long, val kind: String, val packageId: String? = null)
data class UsageCursor(val bootId: String, val wallMs: Long, val monotonicMs: Long, val foreground: String?,
    val interactive: Boolean, val unlocked: Boolean, val usedMs: Long) {
    fun json() = obj("bootId" to bootId,"wallMs" to wallMs,"monotonicMs" to monotonicMs,"foreground" to foreground,
        "interactive" to interactive,"unlocked" to unlocked,"usedMs" to usedMs)
    companion object { fun parse(s: String): UsageCursor = JSONObject(s).let {
        UsageCursor(it.getString("bootId"),it.getLong("wallMs"),it.getLong("monotonicMs"),it.nullableString("foreground"),it.getBoolean("interactive"),it.getBoolean("unlocked"),it.getLong("usedMs"))
    }}
}
object UsageMeter {
    fun advance(cursor: UsageCursor, now: ClockMark, events: List<UsageSignal>, selected: Set<String>): UsageCursor {
        requireGuard(cursor.bootId == now.bootId && now.monotonicMs >= cursor.monotonicMs, "CLOCK_UNTRUSTED")
        requireGuard(abs((now.wallMs-cursor.wallMs)-(now.monotonicMs-cursor.monotonicMs)) <= 5000, "CLOCK_UNTRUSTED")
        requireGuard(now.wallMs >= cursor.wallMs && now.wallMs-cursor.wallMs <= 6*3_600_000L && events.size <= 10_000, "POLICY_RECOVERY_REQUIRED")
        var at=cursor.wallMs; var front=cursor.foreground?.takeIf { it in selected }; var interactive=cursor.interactive; var unlocked=cursor.unlocked; var used=cursor.usedMs
        fun consume(until: Long) { if(interactive && unlocked && front in selected) used += until-at; at=until }
        events.filter { it.atMs in cursor.wallMs..now.wallMs }.distinct().sortedBy { it.atMs }.forEach {
            consume(it.atMs)
            when(it.kind) {
                "RESUMED" -> front=it.packageId?.takeIf { id -> id in selected }
                "PAUSED" -> if(front==it.packageId) front=null
                "SCREEN_OFF" -> interactive=false
                "SCREEN_ON" -> interactive=true
                "LOCKED" -> unlocked=false
                "UNLOCKED" -> unlocked=true
            }
        }
        consume(now.wallMs)
        return UsageCursor(now.bootId,now.wallMs,now.monotonicMs,front,interactive,unlocked,used)
    }
}
