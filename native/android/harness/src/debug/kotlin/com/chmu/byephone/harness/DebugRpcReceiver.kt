package com.chmu.byephone.harness
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.chmu.byephone.guard.GuardRuntime
import com.chmu.byephone.guard.GuardService
import com.chmu.byephone.core.obj
import org.json.JSONObject
import java.io.File
/** Shell-only QA entry point. Compiled only into this debug harness, never the product plugin. */
class DebugRpcReceiver:BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        if(!BuildConfig.DEBUG) return
        val request=try { JSONObject(intent.getStringExtra("request") ?: "{}") } catch(_:Exception) { return }
        val correlation=request.optString("debugRequestId")
        if(!correlation.matches(Regex("[a-f0-9-]{36}"))) return
        val pending=goAsync()
        Thread {
            val response=try {
                val r=GuardRuntime.get(context)
                val method=request.getString("method")
                val input=request.optJSONObject("input") ?: JSONObject()
                when(method) {
                    "getUiForTesting" -> UiInspector.snapshot()
                    "registerTestTargets" -> obj("code" to "OK","result" to obj("selectionId" to r.core.registerSelection("android",listOf("com.chmu.byephone.testtarget.one","com.chmu.byephone.testtarget.two"))))
                    "simulateThresholdForRules" -> {
                        val snapshot=r.core.snapshot()
                        val cycle=r.db.query("SELECT monitor_generation FROM play_cycle WHERE id=?",listOf(snapshot.getString("cycleId"))).first()
                        r.core.thresholdReached(snapshot.getString("sessionId"),snapshot.getString("cycleId"),(cycle["monitor_generation"] as Number).toInt(),"debug:"+java.util.UUID.randomUUID().toString())
                        obj("code" to "OK","simulation" to true,"snapshot" to r.core.snapshot())
                    }
                    else -> {
                        if(method=="reconcile" && r.core.snapshot().getString("phase")!="IDLE") GuardService.ensureRunning(context)
                        r.core.handle(method,input)
                    }
                }
            } catch(e:Exception) { obj("code" to "DEBUG_RPC_FAILED","exceptionType" to e.javaClass.simpleName) }
            try {
                val directory=File(context.cacheDir,"debug-rpc").apply { mkdirs() }
                response.put("debugRequestId",correlation)
                val temp=File(directory,"$correlation.tmp")
                temp.writeText(response.toString())
                if(!temp.renameTo(File(directory,"$correlation.json"))) throw IllegalStateException("Debug response persistence failed")
                directory.listFiles()?.filter { System.currentTimeMillis()-it.lastModified()>3_600_000L }?.forEach { it.delete() }
            } finally { pending.finish() }
        }.start()
    }
}
