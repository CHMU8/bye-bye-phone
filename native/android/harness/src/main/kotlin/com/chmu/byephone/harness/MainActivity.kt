package com.chmu.byephone.harness

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.graphics.Color
import android.text.InputType
import android.widget.*
import com.chmu.byephone.guard.GuardBridge
import org.json.JSONObject
import org.json.JSONArray
import java.util.UUID

/** Dedicated P0 harness. The product UI lives in the uni-app x project. */
class MainActivity:Activity() {
    private lateinit var page:LinearLayout
    private lateinit var status:TextView
    private var state=JSONObject()
    private var config=JSONObject()
    private var selection:String?=null
    private fun obj(vararg pairs:Pair<String,Any?>)=JSONObject().also { o -> pairs.forEach { o.put(it.first,it.second ?: JSONObject.NULL) } }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        page=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(36,64,36,36); setBackgroundColor(Color.rgb(246,248,238)) }
        setContentView(ScrollView(this).apply { addView(page) })
        page.addView(TextView(this).apply { text="不玩手机\n原生开发验证";textSize=28f })
        page.addView(TextView(this).apply { text="这是 P0 验证入口，题库待审校，设备管控尚未通过真机验收。";textSize=16f;setPadding(0,24,0,24) })
        status=TextView(this).apply { textSize=16f };page.addView(status)
        button("检查状态") { refresh() }
        button("使用情况访问授权") { call("requestPlatformAuthorization",obj("permission" to "usage_access")) { refresh() } }
        button("应用限制授权") { call("requestPlatformAuthorization",obj("permission" to "accessibility_service")) { refresh() } }
        button("通知授权") { call("requestPlatformAuthorization",obj("permission" to "notifications")) { refresh() } }
        button("首次设置家长密码") { password("设置 6 至 12 位数字密码") { secret -> call("initializeParentSecret",obj("password" to secret)) { r ->
            if(r.optString("code")=="OK") AlertDialog.Builder(this).setTitle("请离机保存恢复码").setMessage(r.getJSONObject("result").getString("recoveryCode")).setPositiveButton("已保存",null).show()
        } } }
        button("选择娱乐应用") { call("pickManagedApplications") { r -> if(r.optString("code")=="OK") { selection=r.getJSONObject("result").getString("selectionId"); toast("已选择应用") } } }
        button("保存小学开发配置") { parent("saveConfiguration") { ticket -> command("saveConfiguration",obj("authorizationTicket" to ticket,"expectedConfigRevision" to config.optInt("revision",0),"schoolStage" to "primary","gradeTag" to null,"deviceScenario" to "child_own","controlMode" to "standard","selectedAppSetId" to selection)) } }
        button("开启管控") { parent("startSession") { command("startSession",obj("authorizationTicket" to it,"configRevision" to config.optInt("revision"))) } }
        button("打开当前试卷") { showQuestion() }
        button("主动休息 60 分钟") { call("getCurrentPaper",obj("paperId" to state.optString("paperId"))) { r -> if(r.optString("code")=="OK") command("requestRest",obj("paperId" to r.getJSONObject("result").getString("paperId"),"expectedPaperRevision" to r.getJSONObject("result").getInt("revision"))) } }
        button("家长放行本轮") { parent("parentRelease") { command("parentRelease",obj("authorizationTicket" to it)) } }
        button("家长结束管控") { parent("endSession") { command("endSession",obj("authorizationTicket" to it)) } }
        refresh()
    }
    override fun onResume() { super.onResume(); if(::status.isInitialized) call("reconcile") { refresh() } }
    private fun button(label:String,action:()->Unit) { page.addView(Button(this).apply { text=label;setOnClickListener { action() } }) }
    private fun toast(message:String) { Toast.makeText(this,message,Toast.LENGTH_LONG).show() }
    private fun call(method:String,input:JSONObject=JSONObject(),done:(JSONObject)->Unit={}) {
        GuardBridge.call(this,obj("method" to method,"input" to input).toString()) { raw ->
            val r=JSONObject(raw);r.optJSONObject("snapshot")?.let { state=it }
            if(r.optString("code") !in listOf("OK","CANCELLED")) { toast(r.optString("code"));status.text="需要处理 · "+r.optString("code") }
            done(r)
        }
    }
    private fun refresh() { call("getSnapshot") { r ->
        r.optJSONObject("result")?.let { state=it }
        status.text="阶段 ${state.optString("phase")}\n管控状态 ${state.optString("health")}\n恢复条件 ${state.optString("runtimeHold")}\n已用娱乐秒数 ${state.optString("observedUsedSeconds")}\n停止娱乐剩余秒数 ${state.optString("restRemainingSeconds")}"
        call("getConfiguration") { c -> c.optJSONObject("result")?.let { config=it; selection=it.optString("selectedAppSetId",selection ?: "") } }
    } }
    private fun password(title:String,action:(String)->Unit) {
        val input=EditText(this).apply { inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD }
        AlertDialog.Builder(this).setTitle(title).setView(input).setNegativeButton("取消",null).setPositiveButton("验证") { _,_ -> val text=input.text.toString();input.text.clear();action(text) }.show()
    }
    private fun parent(action:String,done:(String)->Unit) { password("验证家长密码") { secret -> call("verifyParentSecret",obj("password" to secret,"action" to action,"sessionId" to state.opt("sessionId"),"expectedStateVersion" to state.optInt("stateVersion"))) { r ->
        if(r.optString("code")=="OK") done(r.getJSONObject("result").getString("authorizationTicket"))
    } } }
    private fun command(name:String,p:JSONObject) { call(name,obj("requestId" to UUID.randomUUID().toString(),"sessionId" to state.opt("sessionId"),"expectedStateVersion" to state.optInt("stateVersion"),"payload" to p)) { refresh() } }
    private fun showQuestion() { call("getCurrentPaper",obj("paperId" to state.optString("paperId"))) { r ->
        if(r.optString("code")!="OK") return@call
        val p=r.getJSONObject("result");val qs=p.getJSONArray("questions"); val id=p.optString("focusInstanceId")
        val q=(0 until qs.length()).map { qs.getJSONObject(it) }.firstOrNull { it.getString("instanceId")==id } ?: return@call
        val payload=obj("paperId" to p.getString("paperId"),"expectedPaperRevision" to p.getInt("revision"),"questionInstanceId" to id)
        if(q.getString("status")=="EXPLANATION") {
            AlertDialog.Builder(this).setTitle("已追加两题，请订正原题").setMessage(q.optString("explanation")).setPositiveButton("回到原题订正") { _,_ -> command("closeExplanation",payload) }.show()
        } else if(q.getString("answerType")=="english_select2") {
            val options=q.getJSONArray("options"); val chosen=BooleanArray(options.length())
            AlertDialog.Builder(this).setTitle(q.getString("prompt")).setMultiChoiceItems((0 until options.length()).map { options.getJSONObject(it).getString("text") }.toTypedArray(),chosen) { _,i,v -> chosen[i]=v }
                .setPositiveButton("提交") { _,_ -> command("submitAnswer",payload.put("answer",obj("optionIds" to JSONArray((0 until options.length()).filter { chosen[it] }.map { options.getJSONObject(it).getString("id") })))) }.setNegativeButton("取消",null).show()
        } else {
            val input=EditText(this)
            AlertDialog.Builder(this).setTitle(q.getString("prompt")).setView(input).setPositiveButton("提交") { _,_ -> command("submitAnswer",payload.put("answer",obj("text" to input.text.toString()))) }.setNegativeButton("取消",null).show()
        }
    } }
}
