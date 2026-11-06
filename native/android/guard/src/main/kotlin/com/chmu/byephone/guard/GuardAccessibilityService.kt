package com.chmu.byephone.guard

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.chmu.byephone.core.*
import org.json.JSONArray

/** Reads package transition metadata only. It never reads window text or performs automatic clicks. */
class GuardAccessibilityService:AccessibilityService() {
    companion object {
        @Volatile private var reference:java.lang.ref.WeakReference<GuardAccessibilityService>?=null
        val current:GuardAccessibilityService? get()=reference?.get()
        fun refreshBlocking():Boolean {
            if(Looper.myLooper()==Looper.getMainLooper()) { current?.updateOverlay(); return current?.overlayFailure!=true }
            val done=java.util.concurrent.CountDownLatch(1)
            var ok=false
            Handler(Looper.getMainLooper()).post { try { current?.updateOverlay(); ok=current?.overlayFailure!=true } finally { done.countDown() } }
            return done.await(3,java.util.concurrent.TimeUnit.SECONDS) && ok
        }
    }
    private var foreground:String?=null
    private var overlay:LinearLayout?=null
    @Volatile var overlayVisible=false; private set
    @Volatile private var overlayFailure=false
    private val screen=object:BroadcastReceiver() { override fun onReceive(context:Context,intent:Intent) { updateOverlay() } }
    override fun onServiceConnected() {
        reference=java.lang.ref.WeakReference(this)
        registerReceiver(screen,IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT) },Context.RECEIVER_NOT_EXPORTED)
    }
    override fun onAccessibilityEvent(event:AccessibilityEvent?) {
        if(event?.eventType!=AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val app=event.packageName?.toString() ?: return
        if(app==packageName && event.className?.toString()?.contains("Activity")!=true) return
        foreground=app; updateOverlay()
    }
    override fun onInterrupt() { dismiss() }
    override fun onDestroy() { if(current===this) reference=null; dismiss(); try { unregisterReceiver(screen) } catch(_:Exception) { }; super.onDestroy() }
    private fun dismiss() { overlay?.let { try { getSystemService(WindowManager::class.java).removeView(it) } catch(_:Exception) { } }; overlay=null; overlayVisible=false }
    private fun updateOverlay() {
        overlayFailure=false
        if(getSystemService(KeyguardManager::class.java).isKeyguardLocked || !getSystemService(android.os.PowerManager::class.java).isInteractive) { dismiss(); return }
        val blocked=try {
            val r=GuardRuntime.get(this)
            r.db.query("SELECT protected_selection FROM native_monitor WHERE desired_restriction='restricted'").any { row ->
                foreground in JSONArray(String(r.vault.open(row.bytes("protected_selection")),Charsets.UTF_8)).strings()
            }
        } catch(_:Exception) { false }
        if(!blocked) { dismiss(); return }
        if(overlay!=null) return
        val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER; setPadding(64,64,64,64); setBackgroundColor(Color.rgb(246,248,238)) }
        box.addView(TextView(this).apply { text=getString(resources.getIdentifier("guard_overlay_title","string",packageName)); textSize=26f; setTextColor(Color.rgb(37,70,55)); gravity=Gravity.CENTER })
        box.addView(TextView(this).apply { text=getString(resources.getIdentifier("guard_overlay_body","string",packageName)); textSize=17f; gravity=Gravity.CENTER; setPadding(0,40,0,40) })
        box.addView(Button(this).apply { text=getString(resources.getIdentifier("guard_overlay_open","string",packageName)); setOnClickListener {
            dismiss(); this@GuardAccessibilityService.foreground=packageName
            packageManager.getLaunchIntentForPackage(packageName)?.let { it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP); startActivity(it) }
        } })
        val params=WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT,WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,PixelFormat.OPAQUE)
        try { getSystemService(WindowManager::class.java).addView(box,params); overlay=box; overlayVisible=true } catch(_:Exception) { overlayFailure=true }
    }
}
