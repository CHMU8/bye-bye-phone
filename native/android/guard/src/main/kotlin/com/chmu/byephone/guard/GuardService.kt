package com.chmu.byephone.guard

import android.app.Service
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.BroadcastReceiver
import android.os.IBinder
import android.app.admin.DeviceAdminReceiver
import com.chmu.byephone.core.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class GuardService : Service() {
    private val scheduler=Executors.newSingleThreadScheduledExecutor()
    companion object {
        @Volatile var running=false; private set
        @Volatile private var ready=CountDownLatch(1)
        fun ensureRunning(context:Context):Boolean {
            if(running) return true
            return try { ready=CountDownLatch(1); context.startForegroundService(Intent(context,GuardService::class.java)); ready.await(5,TimeUnit.SECONDS) && running } catch(_:Exception) { false }
        }
    }
    override fun onCreate() {
        super.onCreate()
        val manager=getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("guard-status","本机管控状态",NotificationManager.IMPORTANCE_LOW))
        val launch=packageManager.getLaunchIntentForPackage(packageName)
        val notification=Notification.Builder(this,"guard-status").setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("不玩手机正在管理本机娱乐应用").setContentText("点击查看学习、休息与实际权限状态").setOngoing(true)
        if(launch!=null) notification.setContentIntent(PendingIntent.getActivity(this,0,launch,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        startForeground(4101,notification.build())
        running=true; ready.countDown()
        scheduler.scheduleWithFixedDelay({ sample() },1,2,TimeUnit.SECONDS)
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int = START_STICKY
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onDestroy() { running=false; scheduler.shutdownNow(); super.onDestroy() }
    private fun sample() {
        val r=try { GuardRuntime.get(this) } catch(_:Exception) { return }
        try {
            val state=r.core.snapshot()
            if(state.getString("phase")=="IDLE") { stopSelf(); return }
            if(state.getString("phase")=="PLAYING" && r.hasUsageAccess()) {
                val id=state.getString("sessionId")
                val row=r.db.one("SELECT * FROM native_monitor WHERE session_id=? AND monitor_active=1",id) ?: throw GuardFailure("POLICY_RECOVERY_REQUIRED")
                val cursor=UsageCursor.parse(row.string("cursor_json")); val now=r.clock.now()
                val signals = readUsageSignals(getSystemService(UsageStatsManager::class.java), cursor.wallMs, now.wallMs)
                val selected=org.json.JSONArray(String(r.vault.open(row.bytes("protected_selection")),Charsets.UTF_8)).strings().toSet()
                val next=UsageMeter.advance(cursor,now,signals,selected)
                r.db.run("UPDATE native_monitor SET cursor_json=?,updated_at_ms=? WHERE session_id=? AND cycle_id=? AND generation=?",
                    next.json().toString(),now.wallMs,id,row.string("cycle_id"),row.int("generation"))
                r.core.observeUsage(id,row.string("cycle_id"),row.int("generation"),next.usedMs)
            }
            r.core.reconcile()
        } catch(e:GuardFailure) {
            try { r.core.markHold(if(e.code=="CLOCK_UNTRUSTED") e.code else "POLICY_RECOVERY_REQUIRED") } catch(_:Exception) { }
        } catch(_:Exception) { try { r.core.markHold("STORAGE_UNAVAILABLE") } catch(_:Exception) { } }
    }
}
internal fun readUsageSignals(manager: UsageStatsManager, fromMs: Long, throughMs: Long): List<UsageSignal> {
    val events = manager.queryEvents(fromMs, throughMs + 1) ?: throw GuardFailure("POLICY_RECOVERY_REQUIRED")
    val signals = mutableListOf<UsageSignal>()
    val event = UsageEvents.Event()
    var examined = 0
    while (events.hasNextEvent()) {
        requireGuard(++examined <= 20_000, "POLICY_RECOVERY_REQUIRED")
        events.getNextEvent(event)
        val kind = when (event.eventType) {
            UsageEvents.Event.ACTIVITY_RESUMED -> "RESUMED"
            UsageEvents.Event.ACTIVITY_PAUSED -> "PAUSED"
            UsageEvents.Event.SCREEN_INTERACTIVE -> "SCREEN_ON"
            UsageEvents.Event.SCREEN_NON_INTERACTIVE -> "SCREEN_OFF"
            UsageEvents.Event.KEYGUARD_SHOWN -> "LOCKED"
            UsageEvents.Event.KEYGUARD_HIDDEN -> "UNLOCKED"
            else -> null
        }
        if (kind != null) signals += UsageSignal(event.timeStamp, kind, event.packageName)
        requireGuard(signals.size <= 10_000, "POLICY_RECOVERY_REQUIRED")
    }
    return signals
}

class GuardRecoveryReceiver:BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        if(intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        // Never reconstruct an empty session or grant time during recovery.
        val pending=goAsync()
        Thread {
            try {
                val r=GuardRuntime.get(context)
                if(r.core.snapshot().getString("phase")!="IDLE") GuardService.ensureRunning(context)
                r.core.reconcile()
            } catch(_:Exception) { } finally { pending.finish() }
        }.start()
    }
}
class GuardDeviceAdminReceiver:DeviceAdminReceiver()
