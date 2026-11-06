package com.chmu.byephone.harness

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.*
import com.chmu.byephone.guard.ui.*

internal class AppUi(val context: Context) {
    fun dp(n:Int)=context.px(n)
    fun text(value:String,size:Float=15f,color:Int=Spring.ink,bold:Boolean=false)=TextView(context).apply {
        text=value;textSize=size;setTextColor(color);includeFontPadding=false
        typeface=Typeface.create(if(bold) "sans-serif-medium" else "sans-serif",Typeface.NORMAL)
        setLineSpacing(dp(3).toFloat(),1f)
        layoutParams=LinearLayout.LayoutParams(-1,-2)
    }
    fun column(padding:Int=0)=LinearLayout(context).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(padding),dp(padding),dp(padding),dp(padding));layoutParams=LinearLayout.LayoutParams(-1,-2)}
    fun row()=LinearLayout(context).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;layoutParams=LinearLayout.LayoutParams(-1,-2)}
    fun gap(height:Int)=View(context).apply{layoutParams=LinearLayout.LayoutParams(1,dp(height))}
    fun card(padding:Int=20)=column(padding).apply{background=Spring.rounded(Spring.white,dp(24).toFloat())}
    fun icon(kind:String,color:Int=Spring.green,size:Int=24)=SpringIcon(context,kind,color).apply{layoutParams=LinearLayout.LayoutParams(dp(size),dp(size))}
    fun iconTile(kind:String,color:Int=Spring.green,back:Int=Spring.greenLight,size:Int=40)=FrameLayout(context).apply{
        background=Spring.rounded(back,dp(13).toFloat());layoutParams=LinearLayout.LayoutParams(dp(size),dp(size))
        val symbolSize=if(size>=64)32 else 22
        addView(icon(kind,color,symbolSize),FrameLayout.LayoutParams(dp(symbolSize),dp(symbolSize),Gravity.CENTER))
    }
    fun action(label:String,primary:Boolean=true,enabled:Boolean=true,onClick:()->Unit)=TextView(context).apply{
        text=label;textSize=16f;gravity=Gravity.CENTER;typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL);includeFontPadding=false
        setTextColor(if(primary)Spring.white else Spring.greenDark);minHeight=dp(52);setPadding(dp(12),dp(14),dp(12),dp(14))
        background=Spring.ripple(if(primary)Spring.green else Spring.greenLight,dp(17).toFloat());layoutParams=LinearLayout.LayoutParams(-1,-2)
        isEnabled=enabled;alpha=if(enabled)1f else .42f;isFocusable=true;setOnClickListener{if(isEnabled)onClick()}
    }
    fun tag(label:String,color:Int=Spring.greenDark,back:Int=Spring.greenLight)=text(label,11f,color,true).apply{
        setPadding(dp(9),dp(5),dp(9),dp(5));background=Spring.rounded(back,dp(12).toFloat());layoutParams=LinearLayout.LayoutParams(-2,-2)
    }
    fun heading(title:String,caption:String?=null)=column().apply{
        addView(text(title,28f,Spring.ink,true));if(caption!=null){addView(gap(8));addView(text(caption,13f,Spring.secondary))};addView(gap(24))
    }
    fun separator()=View(context).apply{setBackgroundColor(Spring.line);layoutParams=LinearLayout.LayoutParams(-1,dp(1)).apply{marginStart=dp(56)}}
    fun setting(kind:String,title:String,detail:String,enabled:Boolean=true,onClick:()->Unit)=row().apply{
        setPadding(dp(16),dp(14),dp(16),dp(14));minimumHeight=dp(68);background=Spring.ripple(Spring.white,dp(18).toFloat());isFocusable=true
        addView(iconTile(kind));addView(column().apply{layoutParams=LinearLayout.LayoutParams(0,-2,1f).apply{marginStart=dp(12);marginEnd=dp(8)};addView(text(title,15f,Spring.ink,true));if(detail.isNotEmpty()){addView(gap(4));addView(text(detail,12f,Spring.secondary))}})
        addView(icon("chevron",Spring.secondary,16));this.isEnabled=enabled;alpha=if(enabled)1f else .5f;setOnClickListener{if(isEnabled)onClick()}
    }
    fun compactSetting(kind:String,title:String,detail:String,enabled:Boolean=true,onClick:()->Unit)=row().apply{
        setPadding(dp(17),dp(16),dp(17),dp(16));minimumHeight=dp(54);background=Spring.ripple(Spring.white,dp(17).toFloat());isFocusable=true
        addView(icon(kind,Spring.greenDark,22))
        addView(text(title,15f,Spring.ink,true).apply{layoutParams=LinearLayout.LayoutParams(0,-2,1f).apply{marginStart=dp(12);marginEnd=dp(8)}})
        addView(text(detail,12f,Spring.secondary).apply{layoutParams=LinearLayout.LayoutParams(-2,-2)})
        addView(icon("chevron",Spring.secondary,14).apply{layoutParams=LinearLayout.LayoutParams(dp(14),dp(14)).apply{marginStart=dp(7)}})
        this.isEnabled=enabled;alpha=if(enabled)1f else .5f;setOnClickListener{if(isEnabled)onClick()}
    }
    fun section(title:String)=text(title,12f,Spring.secondary,true).apply{setPadding(dp(6),dp(8),0,dp(10))}
}
