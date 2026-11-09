package com.chmu.byephone.guard

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.AppOpsManager
import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.telecom.TelecomManager
import com.chmu.byephone.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

class GuardRuntime private constructor(val context:Context) {
    val db=AndroidDatabase(context); val clock=AndroidClock(context); val vault=AndroidVault()
    val development=context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    val policy=AndroidPolicy(this)
    val core=PolicyCoordinator(db,clock,QuestionBank(context.assets.open("bundle.json").bufferedReader().use { it.readText() },development),policy,vault)
    companion object {
        // This singleton only holds context.applicationContext, never an Activity.
        @android.annotation.SuppressLint("StaticFieldLeak")
        @Volatile private var instance:GuardRuntime?=null
        @JvmStatic fun get(context:Context):GuardRuntime = instance ?: synchronized(this) { instance ?: GuardRuntime(context.applicationContext).also { instance=it } }
    }
    fun hasUsageAccess():Boolean = context.getSystemService(AppOpsManager::class.java).unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,android.os.Process.myUid(),context.packageName)==AppOpsManager.MODE_ALLOWED
    fun protectedPackages():Set<String> {
        val home=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val launcher=context.packageManager.resolveActivity(home,PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        val dialer=context.getSystemService(TelecomManager::class.java).defaultDialerPackage
        return setOfNotNull(context.packageName,launcher,dialer,android.provider.Telephony.Sms.getDefaultSmsPackage(context),"com.android.settings","com.android.systemui","com.android.phone","com.android.permissioncontroller","com.google.android.permissioncontroller")
    }
}
class AndroidPolicy(private val runtime:GuardRuntime):PlatformPolicy {
    private val context=runtime.context
    private val dpm=context.getSystemService(DevicePolicyManager::class.java)
    private val admin=ComponentName(context,GuardDeviceAdminReceiver::class.java)
    override fun capabilities():Capabilities {
        val missing=mutableListOf<String>()
        if(!runtime.hasUsageAccess()) missing += "usage_access"
        if(GuardAccessibilityService.current==null) missing += "accessibility_service"
        if(context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) missing += "notifications"
        return Capabilities("android",Build.VERSION.RELEASE,"local_parent","foreground_interception",groupQuotaSupported=true,
            canOpenQuizFromShield=true,supportsManagedMode=dpm.isDeviceOwnerApp(context.packageName),missingPermissions=missing,
            unresolvedValidationIds=listOf("POC-A01","POC-A02","POC-A03"),developmentBuild=runtime.development)
    }
    override fun perform(intent:PolicyIntent):PolicyReceipt {
        val packages=runtime.core.selectionIdentifiers(intent.selectionId)
        if(packages.any { it in runtime.protectedPackages() }) return PolicyReceipt(false,errorCode="PROTECTED_APPLICATION")
        if(intent.kind!="CLEAR_OWN_POLICIES" && capabilities().missingPermissions.isNotEmpty()) return PolicyReceipt(false,errorCode="PERMISSION_REQUIRED")
        val db=runtime.db; val now=runtime.clock.now()
        val old=db.one("SELECT * FROM native_monitor WHERE session_id=?",intent.sessionId)
        if(intent.kind!="CLEAR_OWN_POLICIES" && (old==null || old.int("generation")!=intent.generation)) {
            val cursor = cursorAt(old, now, packages, intent.budgetMs - intent.remainingMs)
            db.run("INSERT OR REPLACE INTO native_monitor(session_id,cycle_id,generation,protected_selection,desired_restriction,cursor_json,monitor_active,updated_at_ms) VALUES(?,?,?,?,'restricted',?,0,?)",
                intent.sessionId,intent.cycleId,intent.generation,runtime.vault.seal(JSONArray(packages).toString().toByteArray()),cursor.json().toString(),now.wallMs)
        }
        when(intent.kind) {
            "ARM_MONITOR" -> {
                val cursorRow=db.one("SELECT cursor_json FROM native_monitor WHERE session_id=?",intent.sessionId) ?: return PolicyReceipt(false,errorCode="MONITOR_REGISTRATION_FAILED")
                if(UsageCursor.parse(cursorRow.string("cursor_json")).bootId!=now.bootId) return PolicyReceipt(false,errorCode="CLOCK_UNTRUSTED")
                if(!GuardService.ensureRunning(context)) return PolicyReceipt(false,errorCode="MONITOR_REGISTRATION_FAILED")
                db.run("UPDATE native_monitor SET monitor_active=1 WHERE session_id=? AND generation=?",intent.sessionId,intent.generation)
            }
            "APPLY_RESTRICTION", "RELEASE_RESTRICTION", "CLEAR_OWN_POLICIES" -> {
                val restricted=intent.kind=="APPLY_RESTRICTION"
                if(intent.kind=="RELEASE_RESTRICTION" && (old?.int("monitor_active")!=1 || !GuardService.running)) return PolicyReceipt(false,errorCode="MONITOR_REGISTRATION_FAILED")
                if(intent.mode=="managed") {
                    if(!dpm.isDeviceOwnerApp(context.packageName)) return PolicyReceipt(false,errorCode="PERMISSION_REQUIRED")
                    val failures=dpm.setPackagesSuspended(admin,packages.toTypedArray(),restricted)
                    if(failures.isNotEmpty()) return PolicyReceipt(false,"partial",errorCode="POLICY_APPLY_FAILED")
                }
                val cursor = if (intent.kind == "RELEASE_RESTRICTION") {
                    cursorAt(old, now, packages, intent.budgetMs - intent.remainingMs).json().toString()
                } else null
                val desired = when (intent.kind) {
                    "APPLY_RESTRICTION" -> "restricted"
                    "CLEAR_OWN_POLICIES" -> "clear_own"
                    else -> "allowed"
                }
                db.run("UPDATE native_monitor SET desired_restriction=?,cursor_json=COALESCE(?,cursor_json),updated_at_ms=? WHERE session_id=?",
                    desired, cursor, now.wallMs, intent.sessionId)
                val foreground = if (restricted && intent.mode == "standard" && intent.remainingMs <= 0 &&
                    old != null && old.int("generation") == intent.generation
                ) foregroundAtThreshold(old, now, packages, intent.budgetMs) else null
                if (!GuardAccessibilityService.refreshBlocking(foreground))
                    return PolicyReceipt(false,"unknown",errorCode="POLICY_APPLY_FAILED")
                if(intent.kind=="CLEAR_OWN_POLICIES") {
                    db.run("UPDATE native_monitor SET monitor_active=0 WHERE session_id=?",intent.sessionId)
                    context.stopService(Intent(context,GuardService::class.java))
                }
            }
        }
        return inspect(intent.sessionId)
    }
    private fun cursorAt(previous: Row?, now: ClockMark, selected: List<String>, usedMs: Long): UsageCursor {
        // Lifting a shield can leave the same activity resumed. Replay the foreground
        // transitions, but start billing at this new cursor rather than during rest.
        val foreground = try {
            val prior = previous?.optionalString("cursor_json")?.let(UsageCursor::parse)
            if (prior != null && prior.bootId == now.bootId && now.wallMs - prior.wallMs in 0L..6 * 3_600_000L) {
                replayUsage(prior, now, selected).foreground
            } else null
        } catch (_: Exception) {
            null
        }
        return UsageCursor(now.bootId, now.wallMs, now.monotonicMs, foreground,
            context.getSystemService(PowerManager::class.java).isInteractive,
            !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked, usedMs)
    }

    private fun foregroundAtThreshold(row: Row, now: ClockMark, selected: List<String>, budgetMs: Long): UsageCursor? {
        // A quota can expire without a window-state event. Only use a recent native usage sample
        // that actually reached the quota, and check for any intervening activity changes.
        return try {
            val prior = row.optionalString("cursor_json")?.let(UsageCursor::parse) ?: return null
            if (prior.usedMs < budgetMs || now.monotonicMs - prior.monotonicMs !in 0L..3_000L) return null
            replayUsage(prior, now, selected).takeIf { it.interactive && it.unlocked && it.foreground != null }
        } catch (_: Exception) {
            null
        }
    }

    private fun replayUsage(cursor: UsageCursor, now: ClockMark, selected: List<String>): UsageCursor {
        val stats = context.getSystemService(UsageStatsManager::class.java)
        val signals = readUsageSignals(stats, cursor.wallMs, now.wallMs)
        return UsageMeter.advance(cursor, now, signals, selected.toSet())
    }

    override fun inspect(sessionId:String):PolicyReceipt {
        val row=runtime.db.one("SELECT * FROM native_monitor WHERE session_id=?",sessionId)
        val restriction=if(row?.string("desired_restriction")=="restricted") {
            if(GuardAccessibilityService.current?.overlayVisible==true) "restricted" else "unknown"
        } else "allowed"
        val generation=if(row?.int("monitor_active")==1 && GuardService.running) row.int("generation") else null
        return PolicyReceipt(true,restriction,"api_accepted",generation,generation?.let { "android:$sessionId:$it" })
    }
}
object GuardBridge {
    private val worker=Executors.newSingleThreadExecutor()
    private val main=Handler(Looper.getMainLooper())
    @JvmStatic fun call(activity:Activity,request:String,callback:(String)->Unit) {
        if(request.length>65536) { callback(obj("code" to "INVALID_ARGUMENT").toString()); return }
        worker.execute {
            try {
                val runtime=GuardRuntime.get(activity); val message=JSONObject(request); val method=message.requiredString("method")
                val input=message.optJSONObject("input") ?: JSONObject()
                if(method=="pickManagedApplications") {
                    val apps=activity.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)
                        .filter { it.activityInfo.packageName !in runtime.protectedPackages() }.distinctBy { it.activityInfo.packageName }.sortedBy { it.loadLabel(activity.packageManager).toString() }
                    main.post {
                        val chosen=BooleanArray(apps.size)
                        AlertDialog.Builder(activity).setTitle("选择受管娱乐应用").setMultiChoiceItems(apps.map { it.loadLabel(activity.packageManager).toString() }.toTypedArray(),chosen) { _,index,value -> chosen[index]=value }
                            .setOnCancelListener { callback(obj("code" to "CANCELLED").toString()) }
                            .setNegativeButton("取消") { _,_ -> callback(obj("code" to "CANCELLED").toString()) }
                            .setPositiveButton("保存选择") { _,_ -> worker.execute {
                                try { val id=runtime.core.registerSelection("android",apps.filterIndexed { i,_ -> chosen[i] }.map { it.activityInfo.packageName }); main.post { callback(obj("code" to "OK","result" to obj("selectionId" to id,"count" to chosen.count { it })).toString()) } }
                                catch(e:GuardFailure) { main.post { callback(obj("code" to e.code).toString()) } }
                            }}.show()
                    }
                } else if(method=="requestPlatformAuthorization") {
                    main.post {
                        when(input.optString("permission")) {
                            "usage_access" -> activity.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                            "accessibility_service" -> activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            "notifications" -> activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),3101)
                        }
                        callback(obj("code" to "OK","result" to obj("requested" to true)).toString())
                    }
                } else {
                    if(method=="reconcile" && runtime.core.snapshot().getString("phase")!="IDLE") GuardService.ensureRunning(activity)
                    val response=runtime.core.handle(method,input).toString(); main.post { callback(response) }
                }
            } catch(e:GuardFailure) { main.post { callback(obj("code" to e.code).toString()) } }
            catch(_:Exception) { main.post { callback(obj("code" to "STORAGE_UNAVAILABLE").toString()) } }
        }
    }
}
