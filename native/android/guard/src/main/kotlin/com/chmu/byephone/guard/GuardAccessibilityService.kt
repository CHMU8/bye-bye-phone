package com.chmu.byephone.guard

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.View
import android.widget.FrameLayout
import com.chmu.byephone.guard.ui.*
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
        fun refreshBlocking(usage: UsageCursor? = null): Boolean {
            fun refresh(): Boolean {
                val service = current ?: return true
                service.updateOverlay(usage)
                return !service.overlayFailure
            }
            if (Looper.myLooper() == Looper.getMainLooper()) return refresh()
            val done = java.util.concurrent.CountDownLatch(1)
            var ok = false
            Handler(Looper.getMainLooper()).post { try { ok = refresh() } finally { done.countDown() } }
            return done.await(3, java.util.concurrent.TimeUnit.SECONDS) && ok
        }
    }
    private var foreground:String?=null
    private var foregroundUpdatedAt = 0L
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
        foreground = app
        foregroundUpdatedAt = SystemClock.elapsedRealtime()
        updateOverlay()
    }
    override fun onInterrupt() { dismiss() }
    override fun onDestroy() { if(current===this) reference=null; dismiss(); try { unregisterReceiver(screen) } catch(_:Exception) { }; super.onDestroy() }
    private fun dismiss() { overlay?.let { try { getSystemService(WindowManager::class.java).removeView(it) } catch(_:Exception) { } }; overlay=null; overlayVisible=false }
    private fun updateOverlay(usage: UsageCursor? = null) {
        overlayFailure=false
        if(getSystemService(KeyguardManager::class.java).isKeyguardLocked || !getSystemService(android.os.PowerManager::class.java).isInteractive) { dismiss(); return }
        if (usage?.foreground != null && usage.monotonicMs >= foregroundUpdatedAt &&
            SystemClock.elapsedRealtime() - usage.monotonicMs in 0L..3_000L
        ) {
            foreground = usage.foreground
            foregroundUpdatedAt = usage.monotonicMs
        }
        val blocked=try {
            val r=GuardRuntime.get(this)
            r.db.query("SELECT protected_selection FROM native_monitor WHERE desired_restriction='restricted'").any { row ->
                foreground in JSONArray(String(r.vault.open(row.bytes("protected_selection")),Charsets.UTF_8)).strings()
            }
        } catch(_:Exception) { false }
        if(!blocked) { dismiss(); return }
        if(overlay!=null) return
        val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER; setPadding(px(28),px(40),px(28),px(40)); setBackgroundColor(Spring.background) }
        val emblem=FrameLayout(this).apply { background=Spring.rounded(Spring.greenLight,px(48).toFloat()) }
        emblem.addView(SpringIcon(this,"leaf",Spring.green),FrameLayout.LayoutParams(px(48),px(48),Gravity.CENTER))
        box.addView(emblem,LinearLayout.LayoutParams(px(96),px(96)))
        fun space(n:Int){box.addView(View(this),LinearLayout.LayoutParams(1,px(n)))}
        space(26)
        box.addView(TextView(this).apply { text="停一停，\n让注意力回来";textSize=29f;typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL);setTextColor(Spring.ink);gravity=Gravity.CENTER;includeFontPadding=false;setLineSpacing(px(6).toFloat(),1f) })
        space(16)
        box.addView(TextView(this).apply { text="打开不玩手机，继续练习、查看休息进度，\n或由家长帮忙处理。";textSize=14f;setTextColor(Spring.secondary);gravity=Gravity.CENTER;setLineSpacing(px(5).toFloat(),1f) })
        space(32)
        box.addView(Button(this).apply {
            text=getString(resources.getIdentifier("guard_overlay_open","string",packageName));textSize=16f;typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL);isAllCaps=false
            setTextColor(Spring.white);background=Spring.ripple(Spring.green,px(27).toFloat());stateListAnimator=null;minHeight=px(54);setPadding(px(16),px(14),px(16),px(14))
            setOnClickListener {
                dismiss()
                this@GuardAccessibilityService.foreground = packageName
                foregroundUpdatedAt = SystemClock.elapsedRealtime()
                packageManager.getLaunchIntentForPackage(packageName)?.let { it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP);startActivity(it) }
            }
        },LinearLayout.LayoutParams(-1,-2))
        space(20)
        box.addView(TextView(this).apply { text="电话与必要功能不受影响";textSize=12f;setTextColor(Spring.secondary);gravity=Gravity.CENTER })
        val params=WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT,WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,PixelFormat.OPAQUE)
        try { getSystemService(WindowManager::class.java).addView(box,params); overlay=box; overlayVisible=true } catch(_:Exception) { overlayFailure=true }
    }
}
