package com.chmu.byephone.testtarget
import android.app.Activity
import android.os.Bundle
import android.graphics.Color
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
class MainActivity:Activity() {
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState);window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val name=applicationInfo.loadLabel(packageManager).toString()
        setContentView(LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER;setPadding(48,100,48,80);setBackgroundColor(Color.rgb(228,237,216))
            addView(TextView(this@MainActivity).apply {text=name;textSize=32f;gravity=Gravity.CENTER;setTextColor(Color.rgb(43,81,48))})
            addView(TextView(this@MainActivity).apply {text="这是专门的计时测试应用。\n保持前台以验证真实使用计量。\n本应用不访问网络或个人数据。";textSize=18f;gravity=Gravity.CENTER;setPadding(0,48,0,0)})
        })
    }
}
