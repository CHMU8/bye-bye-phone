package com.chmu.byephone.harness

import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import com.chmu.byephone.core.obj
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Read-only inspection of this debug app's visible views. Does not connect UiAutomation or suppress other services. */
internal object UiInspector {
    fun snapshot():JSONObject {
        val ready=CountDownLatch(1)
        var result=obj("code" to "TEST_UI_UNAVAILABLE")
        Handler(Looper.getMainLooper()).post {
            try {
                val root=MainActivity.visibleForTesting?.get()?.debugVisibleRoot()
                if(root!=null){
                    val elements=JSONArray()
                    val screenOrigin=IntArray(2);val windowOrigin=IntArray(2)
                    root.getLocationOnScreen(screenOrigin);root.getLocationInWindow(windowOrigin)
                    val offsetX=screenOrigin[0]-windowOrigin[0];val offsetY=screenOrigin[1]-windowOrigin[1]
                    fun walk(view:View,path:String){
                        if(elements.length()>512 || view.visibility!=View.VISIBLE)return
                        val rect=Rect();if(!view.getGlobalVisibleRect(rect) || rect.isEmpty)return
                        rect.offset(offsetX,offsetY)
                        val text = when {
                            view.tag == RECOVERY_CODE_TAG -> "[恢复码已隐藏]"
                            view is EditText -> "[输入框]"
                            view is TextView -> view.text?.toString().orEmpty()
                            else -> view.contentDescription?.toString().orEmpty()
                        }
                        if(text.isNotEmpty() || view.isClickable)elements.put(obj("path" to path,"text" to text,"hint" to if(view is EditText)view.hint?.toString() else null,
                            "class" to view.javaClass.simpleName,"clickable" to view.isClickable,"enabled" to view.isEnabled,
                            "bounds" to JSONArray(listOf(rect.left,rect.top,rect.right,rect.bottom))))
                        if(view is ViewGroup)for(i in 0 until view.childCount)walk(view.getChildAt(i),"$path/$i")
                    }
                    walk(root,"root")
                    result=obj("code" to "OK","result" to obj("width" to root.width,"height" to root.height,"elements" to elements))
                }
            } finally { ready.countDown() }
        }
        return if(ready.await(3,TimeUnit.SECONDS))result else obj("code" to "TEST_UI_TIMEOUT")
    }
}
