package com.chmu.byephone.guard.ui

import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.View

/** Shared visual tokens only. No timing, grading or policy decisions live in the UI. */
object Spring {
    val background = Color.rgb(246, 248, 245)
    val white = Color.WHITE
    val ink = Color.rgb(28, 43, 32)
    val secondary = Color.rgb(105, 120, 108)
    val green = Color.rgb(49, 151, 76)
    val greenDark = Color.rgb(29, 108, 49)
    val greenLight = Color.rgb(233, 246, 234)
    val line = Color.rgb(232, 237, 230)
    val amber = Color.rgb(177, 113, 35)
    val amberLight = Color.rgb(255, 246, 229)
    val red = Color.rgb(183, 72, 64)
    fun rounded(color: Int, radius: Float, stroke: Int? = null, width: Int = 1) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE; setColor(color); cornerRadius = radius
        if (stroke != null) setStroke(width, stroke)
    }
    fun ripple(color: Int, radius: Float, stroke: Int? = null) = RippleDrawable(
        ColorStateList.valueOf(0x1831974C), rounded(color, radius, stroke), rounded(Color.WHITE, radius))
}
fun Context.px(value: Int): Int = (value * resources.displayMetrics.density + .5f).toInt()

/** Small original outline symbols, drawn in a common 24-unit coordinate system. */
class SpringIcon(context: Context, private val kind: String, private val tint: Int = Spring.green) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color=tint; strokeWidth=1.7f; style=Paint.Style.STROKE; strokeCap=Paint.Cap.ROUND; strokeJoin=Paint.Join.ROUND }
    init { importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas); canvas.save(); val scale=minOf(width,height)/24f
        canvas.translate((width-24*scale)/2,(height-24*scale)/2); canvas.scale(scale,scale)
        fun line(x:Float,y:Float,a:Float,b:Float)=canvas.drawLine(x,y,a,b,paint)
        fun path(vararg points:Float) { val p=Path();p.moveTo(points[0],points[1]);var i=2;while(i<points.size){p.lineTo(points[i],points[i+1]);i+=2};canvas.drawPath(p,paint) }
        when(kind) {
            "leaf" -> { val p=Path().apply{moveTo(4f,18f);cubicTo(1f,9f,10f,2f,21f,3f);cubicTo(21f,14f,14f,22f,4f,18f)};canvas.drawPath(p,paint);path(3f,21f,13f,11f) }
            "home" -> {path(3f,10f,12f,3f,21f,10f);path(5f,9f,5f,21f,10f,21f,10f,14f,14f,14f,14f,21f,19f,21f,19f,9f)}
            "book" -> {path(12f,6f,12f,21f); val p=Path().apply{moveTo(12f,6f);quadTo(7f,2f,3f,5f);lineTo(3f,19f);quadTo(8f,17f,12f,21f);quadTo(16f,17f,21f,19f);lineTo(21f,5f);quadTo(17f,2f,12f,6f)};canvas.drawPath(p,paint)}
            "chart" -> {canvas.drawRoundRect(3f,12f,7f,21f,1f,1f,paint);canvas.drawRoundRect(10f,7f,14f,21f,1f,1f,paint);canvas.drawRoundRect(17f,3f,21f,21f,1f,1f,paint)}
            "shield" -> {val p=Path().apply{moveTo(12f,2f);lineTo(21f,6f);lineTo(20f,13f);quadTo(18f,19f,12f,22f);quadTo(6f,19f,4f,13f);lineTo(3f,6f);close()};canvas.drawPath(p,paint);path(8f,12f,11f,15f,16f,9f)}
            "clock" -> {canvas.drawCircle(12f,12f,9f,paint);path(12f,6f,12f,12f,16f,14f)}
            "check" -> path(5f,12f,10f,17f,20f,7f)
            "chevron" -> path(9f,5f,16f,12f,9f,19f)
            "back" -> {path(14f,5f,7f,12f,14f,19f);line(7f,12f,21f,12f)}
            "close" -> {line(6f,6f,18f,18f);line(18f,6f,6f,18f)}
            "apps" -> {for(x in listOf(3f,14f))for(y in listOf(3f,14f))canvas.drawRoundRect(x,y,x+7,y+7,2f,2f,paint)}
            "lock" -> {canvas.drawRoundRect(5f,10f,19f,21f,3f,3f,paint);canvas.drawArc(RectF(8f,2f,16f,15f),180f,180f,false,paint);line(12f,14f,12f,17f)}
            "moon" -> {val p=Path().apply{moveTo(19f,15f);cubicTo(9f,18f,5f,9f,11f,3f);cubicTo(0f,3f,0f,18f,10f,21f);quadTo(18f,23f,21f,13f)};canvas.drawPath(p,paint)}
            "play" -> {val p=Path().apply{moveTo(8f,4f);lineTo(20f,12f);lineTo(8f,20f);close()};canvas.drawPath(p,paint)}
            "game" -> {val p=Path().apply{moveTo(7f,6f);lineTo(17f,6f);quadTo(21f,6f,22f,17f);quadTo(22f,22f,16f,16f);lineTo(8f,16f);quadTo(2f,22f,2f,17f);quadTo(3f,6f,7f,6f)};canvas.drawPath(p,paint);line(6f,11f,10f,11f);line(8f,9f,8f,13f);canvas.drawCircle(16f,10f,.7f,paint);canvas.drawCircle(19f,13f,.7f,paint)}
            "sun" -> {canvas.drawCircle(12f,12f,4f,paint);for(i in 0..7){val a=i*Math.PI/4;line((12+7*kotlin.math.cos(a)).toFloat(),(12+7*kotlin.math.sin(a)).toFloat(),(12+10*kotlin.math.cos(a)).toFloat(),(12+10*kotlin.math.sin(a)).toFloat())}}
            "info" -> {canvas.drawCircle(12f,12f,9f,paint);line(12f,11f,12f,17f);canvas.drawPoint(12f,7f,paint)}
            "phone" -> {canvas.drawRoundRect(6f,2f,18f,22f,3f,3f,paint);line(10f,18f,14f,18f)}
            else -> canvas.drawCircle(12f,12f,8f,paint)
        }
        canvas.restore()
    }
}

class SpringArt(context: Context, private val light: Boolean = true) : View(context) {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    init { importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onDraw(c:Canvas) {
        val s=minOf(width,height)/120f;c.save();c.scale(s,s)
        paint.style=Paint.Style.FILL;paint.color=if(light)0x24FFFFFF else 0x1261B66B
        c.drawCircle(91f,35f,46f,paint);c.drawCircle(109f,102f,56f,paint)
        paint.color=if(light)0x42FFFFFF else 0x3661B66B
        val p=Path().apply{moveTo(28f,105f);cubicTo(19f,70f,50f,38f,96f,30f);cubicTo(97f,72f,74f,110f,28f,105f)};c.drawPath(p,paint)
        paint.style=Paint.Style.STROKE;paint.strokeWidth=2.5f;paint.strokeCap=Paint.Cap.ROUND;paint.color=if(light)0x90FFFFFF.toInt() else Spring.green
        c.drawLine(20f,115f,74f,63f,paint);c.restore()
    }
}

class SpringRing(context:Context):View(context) {
    var fraction=1f;set(value){field=value.coerceIn(0f,1f);invalidate()}
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{style=Paint.Style.STROKE;strokeCap=Paint.Cap.ROUND}
    override fun onDraw(c:Canvas){val inset=context.px(8).toFloat();val rect=RectF(inset,inset,width-inset,height-inset);paint.strokeWidth=context.px(5).toFloat();paint.color=Spring.line;c.drawOval(rect,paint);paint.color=Spring.green;c.drawArc(rect,-90f,360f*fraction,false,paint)}
}
