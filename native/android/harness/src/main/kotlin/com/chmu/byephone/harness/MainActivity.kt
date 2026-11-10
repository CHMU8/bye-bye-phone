package com.chmu.byephone.harness

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.*
import android.window.OnBackInvokedDispatcher
import com.chmu.byephone.guard.GuardBridge
import com.chmu.byephone.guard.ui.*
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

internal const val RECOVERY_CODE_TAG = "parent-recovery-code"

/** Product-facing native preview. Native coordinator remains the only source of business truth. */
class MainActivity : Activity() {
    companion object { @Volatile internal var visibleForTesting:java.lang.ref.WeakReference<MainActivity>?=null }
    internal fun debugVisibleRoot():View? = if(BuildConfig.DEBUG && resumed) sheet?.window?.decorView ?: window.decorView else null
    private lateinit var ui: AppUi
    private lateinit var root: LinearLayout
    private var scroll: ScrollView? = null
    private var body: LinearLayout? = null
    private val handler=Handler(Looper.getMainLooper())
    private var resumed=false
    private var refreshing=false
    private var busy=false
    private var loaded=false
    private var screen="home"
    private var state=JSONObject()
    private var config=JSONObject()
    private var capabilities=JSONObject()
    private var paper=JSONObject()
    private var records=JSONArray()
    private var historyAuthorized=false
    private var hasParent=false
    private var stage="primary"
    private var scenario="child_own"
    private var mode="standard"
    private var selection=""
    private var selectedCount=0
    private var entertainmentMinutesDraft = 20
    private var restMinutesDraft = 60
    private var draftDirty=false
    private var draftLoaded=false
    private var answerDraft=""
    private val selectedOptions=linkedSetOf<String>()
    private var answerFocus=""
    private var message=""
    private var renderKey=""
    private var displayedPage=""
    private var sheet:Dialog?=null
    private var liveTime:TextView?=null
    private var liveRing:SpringRing?=null
    private var submitControl:TextView?=null
    private val ticker=object:Runnable { override fun run(){if(resumed){if(!busy && sheet==null)refreshSnapshot();handler.postDelayed(this,2000)}} }
    private fun obj(vararg pairs:Pair<String,Any?>)=JSONObject().also{o->pairs.forEach{o.put(it.first,it.second?:JSONObject.NULL)}}
    private fun phase()=state.optString("phase","IDLE").takeUnless{it=="null"}?:"IDLE"
    private fun active()=phase()!="IDLE"
    private fun hold()=if(state.isNull("runtimeHold")) "" else state.optString("runtimeHold")
    private fun missing():List<String> = capabilities.optJSONArray("missingPermissions")?.let{a->(0 until a.length()).map{a.getString(it)}}?:emptyList()
    private fun question():JSONObject? {val id=paper.optString("focusInstanceId");val qs=paper.optJSONArray("questions")?:return null;return (0 until qs.length()).map{qs.getJSONObject(it)}.firstOrNull{it.optString("instanceId")==id}}
    private fun dp(n:Int)=ui.dp(n)

    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState);ui=AppUi(this);visibleForTesting=java.lang.ref.WeakReference(this)
        screen=savedInstanceState?.getString("screen")?.takeIf{it in setOf("home","learn","parent")}?:"home"
        window.setDecorFitsSystemWindows(false)
        root=ui.column().apply{setBackgroundColor(Spring.background)};setContentView(root)
        window.insetsController?.setSystemBarsAppearance(WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        root.setOnApplyWindowInsetsListener { view,insets->
            val bars=insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val keyboard=insets.getInsets(WindowInsets.Type.ime())
            view.setPadding(bars.left,bars.top,bars.right,maxOf(bars.bottom,keyboard.bottom));insets
        }
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT){
            if(sheet!=null)sheet?.dismiss() else if(screen!="home")navigate("home") else moveTaskToBack(true)
        }
        render();refreshAll()
    }
    override fun onResume(){super.onResume();resumed=true;if(::root.isInitialized){rpc("reconcile",showErrors=false){refreshAll()};handler.removeCallbacks(ticker);handler.postDelayed(ticker,2000)}}
    override fun onPause(){super.onPause();resumed=false;handler.removeCallbacks(ticker);if(screen=="history"){records=JSONArray();historyAuthorized=false;renderKey=""}}
    override fun onDestroy(){if(visibleForTesting?.get()===this)visibleForTesting=null;handler.removeCallbacksAndMessages(null);sheet?.dismiss();sheet=null;super.onDestroy()}
    override fun onSaveInstanceState(outState:Bundle){outState.putString("screen",if(screen=="history")"home" else screen);super.onSaveInstanceState(outState)}

    private fun rpc(method:String,input:JSONObject=JSONObject(),showErrors:Boolean=true,done:(JSONObject)->Unit={}) {
        GuardBridge.call(this,obj("method" to method,"input" to input).toString()){raw->
            if(isFinishing || isDestroyed)return@call
            val r=try{JSONObject(raw)}catch(_:Exception){obj("code" to "STORAGE_UNAVAILABLE")}
            r.optJSONObject("snapshot")?.let{
                val previous=phase();state=it
                if(previous!=phase() && screen!="parent" && sheet==null){
                    if(phase() in setOf("EXAM","RESTING"))screen="learn"
                    else if(previous in setOf("EXAM","RESTING","ARMING_PLAY","STOPPING") && phase() in setOf("PLAYING","IDLE"))screen="home"
                }
            }
            if(showErrors && r.optString("code") !in setOf("OK","CANCELLED")){message=errorText(r.optString("code"));if(sheet==null)render(true)}
            done(r)
        }
    }
    private fun refreshAll() {
        if(refreshing)return;refreshing=true
        rpc("getConfiguration",showErrors=false){c->
            if(c.optString("code")=="OK") {config=c.optJSONObject("result")?:JSONObject();if(!draftLoaded || !draftDirty){
                stage=config.optString("schoolStage","primary");scenario=config.optString("deviceScenario","child_own");mode=config.optString("controlMode","standard")
                selection=config.optString("selectedAppSetId","");selectedCount=config.optInt("selectedApplicationCount",0)
                entertainmentMinutesDraft = config.optInt("entertainmentMinutes", 20)
                restMinutesDraft = config.optInt("restMinutes", 60)
                draftLoaded=true
            }}
            rpc("getParentStatus",showErrors=false){p->hasParent=p.optJSONObject("result")?.optBoolean("configured")==true
                rpc("getCapabilities",showErrors=false){capa->capabilities=capa.optJSONObject("result")?:JSONObject();refreshing=false;loaded=true;refreshSnapshot(true)}
            }
        }
    }
    private fun refreshSnapshot(force:Boolean=false) {
        if(refreshing)return;refreshing=true;val previous=phase()
        rpc("getSnapshot",showErrors=false){r->
            if(r.optString("code")=="OK")state=r.optJSONObject("result")?:state else message=errorText(r.optString("code"))
            val now=phase()
            if(previous!=now && screen!="parent" && sheet==null){
                if(now in setOf("EXAM","RESTING"))screen="learn"
                if(previous in setOf("EXAM","RESTING","ARMING_PLAY","STOPPING") && now in setOf("PLAYING","IDLE"))screen="home"
            }
            if(now=="EXAM" && !state.isNull("paperId"))rpc("getCurrentPaper",obj("paperId" to state.optString("paperId")),showErrors=false){p->
                if(p.optString("code")=="OK") {paper=p.optJSONObject("result")?:JSONObject();val focus=paper.optString("focusInstanceId")
                    if(answerFocus!=focus){answerFocus=focus;answerDraft="";selectedOptions.clear()}}
                refreshing=false;render(force)
            } else {refreshing=false;render(force)}
        }
    }
    private fun command(name:String,payload:JSONObject,done:(JSONObject)->Unit={}) {
        if(busy)return;busy=true;message="";render(true)
        rpc(name,obj("requestId" to UUID.randomUUID().toString(),"sessionId" to state.opt("sessionId"),"expectedStateVersion" to state.optInt("stateVersion"),"payload" to payload)){r->
            busy=false;done(r);refreshSnapshot(true)
        }
    }
    private fun navigate(to:String){
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken,0)
        if(screen=="history" && to!="history"){historyAuthorized=false;records=JSONArray()}
        screen=to;message="";renderKey="";render();if(to=="parent")refreshAll()
    }
    private fun key()=listOf(screen,loaded,busy,phase(),state.optString("health"),hold(),paper.optInt("revision"),stage,scenario,mode,selectedCount,entertainmentMinutesDraft,restMinutesDraft,budgetSeconds(),restDurationSeconds(),hasParent,historyAuthorized,missing().joinToString(),message).joinToString("|")
    private fun render(force:Boolean=false) {
        if(!::root.isInitialized)return
        val next=key();if(!force && next==renderKey){updateLive();return};renderKey=next
        val oldY=scroll?.scrollY?:0
        val pageIdentity=if(screen=="learn")"$screen:${phase()}:${paper.optString("focusInstanceId")}:${question()?.optString("status")}" else screen
        val preserve=pageIdentity==displayedPage;displayedPage=pageIdentity
        liveTime=null;liveRing=null;submitControl=null;root.removeAllViews()
        root.addView(topBar())
        scroll=ScrollView(this).apply{isFillViewport=true;isVerticalScrollBarEnabled=false;clipToPadding=false;layoutParams=LinearLayout.LayoutParams(-1,0,1f)}
        body=ui.column().apply{setPadding(dp(20),dp(8),dp(20),dp(20))};scroll!!.addView(body);root.addView(scroll)
        if(message.isNotEmpty())body!!.addView(notice(message))
        if(!loaded){body!!.addView(ui.gap(80));body!!.addView(ui.text("正在读取本机状态…",15f,Spring.secondary).apply{gravity=Gravity.CENTER})}
        else when(screen){"home"->homePage();"learn"->learningPage();"parent"->parentPage();"history"->historyPage()}
        if(screen in setOf("home","learn","history") && !(screen=="learn" && phase() in setOf("EXAM","RESTING")))root.addView(bottomNavigation())
        if(screen=="parent")root.addView(parentFooter())
        updateLive();if(preserve)scroll?.post{scroll?.scrollTo(0,oldY)}
    }
    private fun topBar()=ui.row().apply {
        setPadding(dp(20),dp(12),dp(20),dp(12));minimumHeight=dp(60)
        if(screen=="home") {
            addView(ui.icon("leaf",Spring.green,28));addView(ui.text("不玩手机",20f,Spring.ink,true).apply{layoutParams=LinearLayout.LayoutParams(0,-2,1f).apply{marginStart=dp(8)}})
            addView(ui.row().apply{
                setPadding(dp(12),dp(10),dp(12),dp(10));background=Spring.ripple(Spring.white,dp(20).toFloat(),Spring.line);layoutParams=LinearLayout.LayoutParams(-2,-2)
                addView(ui.icon("shield",Spring.greenDark,17));addView(ui.text("家长",12f,Spring.greenDark,true).apply{layoutParams=LinearLayout.LayoutParams(-2,-2).apply{marginStart=dp(5)}})
                isFocusable=true;contentDescription="家长中心";setOnClickListener{navigate("parent")}
            })
        } else {
            val back=FrameLayout(this@MainActivity).apply{layoutParams=LinearLayout.LayoutParams(dp(44),dp(44));background=Spring.ripple(Spring.background,dp(20).toFloat());contentDescription="返回首页";isFocusable=true;setOnClickListener{navigate("home")}}
            back.addView(ui.icon("back",Spring.ink,23),FrameLayout.LayoutParams(dp(23),dp(23),Gravity.CENTER));addView(back)
            val title=when(screen){"parent"->"家长中心";"history"->"本机记录";else->if(phase()=="RESTING")"休息一下" else "轻练习"}
            addView(ui.text(title,18f,Spring.ink,true).apply{gravity=Gravity.CENTER;layoutParams=LinearLayout.LayoutParams(0,-2,1f)})
            if(screen=="learn" && phase()=="EXAM")addView(ui.tag(subject(question()?.optString("subject")?:"")))
            else addView(View(this@MainActivity).apply{layoutParams=LinearLayout.LayoutParams(dp(44),1)})
        }
    }
    private fun bottomNavigation()=ui.row().apply{
        setPadding(dp(8),dp(6),dp(8),dp(6));setBackgroundColor(Spring.white)
        for((id,label,symbol) in listOf(Triple("home","今日","home"),Triple("learn","练习","book"),Triple("history","记录","chart"))){
            val chosen=screen==id
            addView(ui.column().apply{
                gravity=Gravity.CENTER;setPadding(dp(8),dp(8),dp(8),dp(7));layoutParams=LinearLayout.LayoutParams(0,-2,1f)
                background=Spring.ripple(Spring.white,dp(18).toFloat());addView(ui.icon(symbol,if(chosen)Spring.green else Spring.secondary,24))
                addView(ui.gap(4));addView(ui.text(label,11f,if(chosen)Spring.greenDark else Spring.secondary,chosen).apply{gravity=Gravity.CENTER})
                isFocusable=true;contentDescription=label;setOnClickListener{if(id=="history")openHistory() else navigate(id)}
            })
        }
    }
    private fun notice(copy:String)=ui.column(14).apply{
        background=Spring.rounded(Spring.amberLight,dp(16).toFloat());addView(ui.text(copy,13f,Spring.amber));addView(ui.gap(4))
        addView(ui.text("收起",12f,Spring.amber,true).apply{setPadding(0,dp(8),0,0);setOnClickListener{message="";render(true)}})
        layoutParams=LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(14)}
    }
    private fun add(view:View){body!!.addView(view)}
    private fun gap(n:Int=18){add(ui.gap(n))}
    private fun privacy(copy:String="学习记录仅保存在本机")=ui.row().apply{
        gravity=Gravity.CENTER;setPadding(0,dp(18),0,dp(4));addView(ui.icon("lock",Spring.secondary,13));addView(ui.text(copy,11f,Spring.secondary).apply{layoutParams=LinearLayout.LayoutParams(-2,-2).apply{marginStart=dp(6)}})
    }

    private fun homePage() {
        add(ui.heading("今天，也有好节奏","玩一会儿，也学一会儿"))
        val hero=FrameLayout(this).apply{background=GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(Color.rgb(231,248,216),Color.rgb(218,242,207))).apply{cornerRadius=dp(27).toFloat()};clipToOutline=true}
        hero.addView(SpringArt(this,false),FrameLayout.LayoutParams(dp(140),dp(140),Gravity.BOTTOM or Gravity.END).apply{bottomMargin=dp(58);marginEnd=-dp(30)})
        val inner=ui.column(22);val row=ui.row()
        row.addView(ui.text(when(phase()){ "EXAM"->"这一轮小练习";"RESTING"->"剩余休息时间";else->"每段娱乐时间"},13f,Spring.greenDark,true).apply{layoutParams=LinearLayout.LayoutParams(0,-2,1f)})
        row.addView(ui.tag(statusLabel(),Spring.greenDark,0xC8FFFFFF.toInt()));inner.addView(row);inner.addView(ui.gap(14))
        liveTime=ui.text(homeTime(),58f,Spring.ink,true).apply{gravity=Gravity.CENTER;letterSpacing=.01f};inner.addView(liveTime)
        inner.addView(ui.gap(4));inner.addView(ui.text(homeCaption(),12f,Spring.secondary).apply{gravity=Gravity.CENTER});inner.addView(ui.gap(21))
        val label=when { !config.optBoolean("configured") || !hasParent->"完成家长设置";phase()=="EXAM"->"进入这一轮练习";phase()=="RESTING"->"查看休息进度";phase()=="PLAYING"->"查看守护状态";phase() in setOf("ARMING_PLAY","STOPPING")->"重新核对状态";missing().isNotEmpty()->"完善守护权限";else->"开启本机守护" }
        inner.addView(ui.action(if(busy)"正在处理…" else label,enabled=!busy){
            when {phase() in setOf("EXAM","RESTING")->navigate("learn");phase() in setOf("ARMING_PLAY","STOPPING") || hold().isNotEmpty()->reconcile();!config.optBoolean("configured") || !hasParent || missing().isNotEmpty() || phase()=="PLAYING"->navigate("parent");else->startControl()}
        });hero.addView(inner,FrameLayout.LayoutParams(-1,-2));add(hero);gap(14)
        val rules=ui.row().apply{background=Spring.rounded(Spring.white,dp(22).toFloat());setPadding(dp(4),dp(16),dp(4),dp(16))}
        for((icon,title,labelText) in listOf(Triple("game",durationLabel(budgetSeconds()),"娱乐"),Triple("book","6 题起","小练习"),Triple("clock",durationLabel(restDurationSeconds()),"可选休息"))){
            rules.addView(ui.column().apply{gravity=Gravity.CENTER;layoutParams=LinearLayout.LayoutParams(0,-2,1f);addView(ui.icon(icon,Spring.greenDark,23));addView(ui.gap(8));addView(ui.text(title,13f,Spring.ink,true).apply{gravity=Gravity.CENTER});addView(ui.gap(3));addView(ui.text(labelText,11f,Spring.secondary).apply{gravity=Gravity.CENTER})})
        };rules.contentDescription="使用约定，点按了解规则";rules.setOnClickListener{showRules()};add(rules);gap(14)
        add(ui.card(0).apply{addView(ui.setting("apps","受管应用",if(selectedCount>0)"已选择 $selectedCount 个" else "等待家长选择"){navigate("parent")});addView(ui.separator());addView(ui.setting("book","学习阶段",stageLabel()){navigate("parent")})})
        if(active() && (missing().isNotEmpty() || hold().isNotEmpty() || state.optString("health")!="ACTIVE")){
            gap(12);add(ui.setting("shield","守护需要检查",if(hold().isNotEmpty())errorText(hold()) else "系统授权发生变化，请由家长处理"){navigate("parent")})
        }
        add(privacy())
    }
    private fun statusLabel()=when {state.optString("health")=="UNAVAILABLE"->"权限待完善";hold().isNotEmpty()->"需要核对";phase()=="PLAYING"->"守护中";phase()=="EXAM"->"练习中";phase()=="RESTING"->"休息中";phase()=="ARMING_PLAY"->"准备中";phase()=="STOPPING"->"清理中";else->"待开启"}
    private fun homeTime()=when(phase()){
        "EXAM"->"${paper.optInt("correctCount")} / ${paper.optInt("questionCount",6)}"
        "RESTING"->if(state.isNull("restRemainingSeconds"))"待核对" else formatTime(state.optInt("restRemainingSeconds"))
        "PLAYING"->if(state.isNull("observedUsedSeconds") || state.optString("measurementPrecision")=="threshold_only")"计时中" else formatTime((budgetSeconds()-state.optInt("observedUsedSeconds")).coerceAtLeast(0))
        "ARMING_PLAY"->"准备中";"STOPPING"->"清理中";else->formatTime(budgetSeconds())
    }
    private fun homeCaption()=when(phase()){"EXAM"->"完成练习后，恢复一段娱乐时间";"RESTING"->"不用一直关屏，必要功能仍可使用";"PLAYING"->"只计算受管应用使用，锁屏会暂停";"ARMING_PLAY"->"正在核对系统计量和放行状态";"STOPPING"->"等待本应用的限制清理完成";else->"受管应用共享这一段时间"}
    private fun updateLive(){liveTime?.text=if(screen=="learn" && phase()=="RESTING")restTime() else homeTime();if(screen=="learn" && phase()=="RESTING")liveRing?.fraction=if(state.isNull("restRemainingSeconds"))0f else state.optInt("restRemainingSeconds") / restDurationSeconds().toFloat()}
    private fun budgetSeconds() = state.optInt("budgetSeconds", 1200)
    private fun restDurationSeconds() = state.optInt("restDurationSeconds", 3600)
    private fun durationLabel(seconds: Int) = (seconds / 60).toString() + " 分钟"
    private fun formatTime(s:Int)="%02d:%02d".format(Locale.ROOT,s.coerceAtLeast(0)/60,s.coerceAtLeast(0)%60)
    private fun restTime()=if(state.isNull("restRemainingSeconds"))"待核对" else formatTime(state.optInt("restRemainingSeconds"))
    private fun stageLabel()=when(stage){"junior"->"初中";"senior"->"高中";else->"小学"}
    private fun scenarioLabel()=if(scenario=="parent_loan")"家长临时借出" else "孩子自己的手机"
    private fun subject(s:String)=when(s){"english"->"英语";"chinese"->"语文";"math"->"数学";else->"练习"}

    private fun learningPage() {
        if(phase()=="RESTING"){restPage();return}
        val q=question()
        if(phase()!="EXAM" || q==null){
            gap(40);add(ui.iconTile("book",size=68).apply{layoutParams=LinearLayout.LayoutParams(dp(68),dp(68)).apply{gravity=Gravity.CENTER_HORIZONTAL}});gap(22)
            add(ui.text(if(phase()=="PLAYING")"这一段，安心去玩" else "练习会在合适的时候开始",24f,Spring.ink,true).apply{gravity=Gravity.CENTER});gap(12)
            add(ui.text(if(phase()=="PLAYING")"受管应用的时间用完后，\n这里会准备好一轮小练习。" else "先由家长完成设置并开启本机守护。",14f,Spring.secondary).apply{gravity=Gravity.CENTER});gap(28)
            add(ui.action("回到今日"){navigate("home")});return
        }
        add(ui.text(if(q.optString("status")=="CORRECTION_REQUIRED")"换个思路，再试一次" else "专心做好这一题",24f,Spring.ink,true));gap(10)
        add(ui.text("已完成 ${paper.optInt("correctCount")} 题，共 ${paper.optInt("questionCount")} 题",13f,Spring.secondary));gap(12)
        add(ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{max=paper.optInt("questionCount",6);progress=paper.optInt("correctCount");progressTintList=ColorStateList.valueOf(Spring.green);progressBackgroundTintList=ColorStateList.valueOf(Spring.line);layoutParams=LinearLayout.LayoutParams(-1,dp(5));background=Spring.rounded(Spring.line,dp(3).toFloat());clipToOutline=true});gap(22)
        val card=ui.card(20);card.addView(ui.text(q.optString("prompt"),21f,Spring.ink,true));card.addView(ui.gap(18))
        if(q.optString("status")=="EXPLANATION"){
            card.addView(ui.tag("本次已追加 2 题",Spring.amber,Spring.amberLight));card.addView(ui.gap(18))
            card.addView(ui.text("先理解，再订正",17f,Spring.ink,true));card.addView(ui.gap(10));card.addView(ui.text(q.optString("explanation"),16f,Spring.secondary));card.addView(ui.gap(22))
            card.addView(ui.action("回到原题订正",enabled=!busy){val p=paperPayload().put("questionInstanceId",q.optString("instanceId"));command("closeExplanation",p){answerDraft="";selectedOptions.clear()}})
        } else {
            if(q.optString("answerType")=="english_select2"){
                card.addView(ui.text("请选择两个选项 · 已选 ${selectedOptions.size}/2",12f,Spring.secondary));card.addView(ui.gap(6))
                val options=q.optJSONArray("options")?:JSONArray()
                for(i in 0 until options.length()){
                    val option=options.getJSONObject(i);val id=option.getString("id");val selected=id in selectedOptions
                    val row=ui.row().apply{
                        minimumHeight=dp(48);setPadding(dp(16),dp(12),dp(14),dp(12));background=Spring.ripple(if(selected)Spring.greenLight else Spring.white,dp(13).toFloat(),if(selected)Spring.green else Spring.line)
                        layoutParams=LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)};isFocusable=true;contentDescription=option.getString("text")+if(selected)"，已选择" else "，未选择"
                        addView(ui.text(option.getString("text"),17f,Spring.ink,selected).apply{layoutParams=LinearLayout.LayoutParams(0,-2,1f)})
                        addView(FrameLayout(this@MainActivity).apply{layoutParams=LinearLayout.LayoutParams(dp(21),dp(21));background=Spring.rounded(if(selected)Spring.green else Spring.white,dp(11).toFloat(),if(selected)Spring.green else Color.rgb(180,190,181));if(selected)addView(ui.icon("check",Spring.white,15),FrameLayout.LayoutParams(dp(15),dp(15),Gravity.CENTER))})
                        setOnClickListener{if(!busy){if(selected)selectedOptions.remove(id) else if(selectedOptions.size<2)selectedOptions.add(id);render(true)}}
                    };card.addView(row)
                }
            } else {
                val field=input(if(q.optString("answerType")=="poem_text")"写下缺少的诗句" else "输入数字或英文字母",false,if(q.optString("answerType")=="poem_text")128 else 32)
                field.setText(answerDraft)
                if(q.optString("answerType")=="math_ascii" && q.optString("mathAnswerMode")=="integer")field.inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
                field.addTextChangedListener(object:TextWatcher{override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){};override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){answerDraft=s.toString();updateSubmitEnabled()};override fun afterTextChanged(s:Editable?){}})
                card.addView(field)
            }
        }
        add(card);gap(20)
        if(q.optString("status")!="EXPLANATION"){
            submitControl=ui.action(if(busy)"正在提交…" else "提交答案",enabled=!busy && canSubmit()){submitAnswer()};add(submitControl!!);gap(4)
        }
        add(quietAction("想休息一会儿"){confirmRest()})
        add(quietAction("需要家长帮忙"){parentRelease()})
        if(hold().isNotEmpty()){gap(10);add(notice(errorText(hold())))}
    }
    private fun canSubmit()=if(question()?.optString("answerType")=="english_select2")selectedOptions.size==2 else answerDraft.trim().isNotEmpty()
    private fun updateSubmitEnabled(){submitControl?.let{it.isEnabled=!busy && canSubmit();it.alpha=if(it.isEnabled)1f else .42f}}
    private fun paperPayload()=obj("paperId" to paper.optString("paperId"),"expectedPaperRevision" to paper.optInt("revision"))
    private fun submitAnswer(){val q=question()?:return;if(!canSubmit())return
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken,0)
        val value=if(q.optString("answerType")=="english_select2")obj("optionIds" to JSONArray(selectedOptions.toList())) else obj("text" to answerDraft)
        command("submitAnswer",paperPayload().put("questionInstanceId",q.optString("instanceId")).put("answer",value)){r->if(r.optString("code")=="OK"){answerDraft="";selectedOptions.clear()}}
    }
    private fun restPage(){
        gap(16);add(ui.iconTile("sun",Spring.green,Spring.greenLight,76).apply{background=Spring.rounded(Spring.greenLight,dp(38).toFloat());layoutParams=LinearLayout.LayoutParams(dp(76),dp(76)).apply{gravity=Gravity.CENTER_HORIZONTAL}});gap(24)
        add(ui.text("给眼睛，放个小假",26f,Spring.ink,true).apply{gravity=Gravity.CENTER});gap(10)
        add(ui.text("放下娱乐，接电话和必要使用不受影响",13f,Spring.secondary).apply{gravity=Gravity.CENTER});gap(30)
        val clock=FrameLayout(this).apply{layoutParams=LinearLayout.LayoutParams(dp(244),dp(244)).apply{gravity=Gravity.CENTER_HORIZONTAL}}
        liveRing=SpringRing(this);clock.addView(liveRing,FrameLayout.LayoutParams(-1,-1))
        clock.addView(ui.column().apply{gravity=Gravity.CENTER;liveTime=ui.text(restTime(),49f,Spring.ink,true).apply{gravity=Gravity.CENTER};addView(liveTime);addView(ui.gap(8));addView(ui.text(if(state.isNull("restRemainingSeconds"))"需要家长核对时间" else "剩余休息时间",13f,Spring.secondary).apply{gravity=Gravity.CENTER})},FrameLayout.LayoutParams(-1,-1));add(clock);gap(22)
        add(ui.text("休息结束后，恢复 " + durationLabel(budgetSeconds()) + "娱乐",13f,Spring.secondary).apply{gravity=Gravity.CENTER});gap(24)
        add(ui.row().apply{background=Spring.rounded(Spring.greenLight,dp(18).toFloat());setPadding(dp(18),dp(17),dp(18),dp(17));addView(ui.icon("leaf",Spring.greenDark,24));addView(ui.text("看看远处，活动一下身体",14f,Spring.greenDark).apply{layoutParams=LinearLayout.LayoutParams(0,-2,1f).apply{marginStart=dp(12)}})})
        if(state.optString("restReason")=="paper_limit"){gap(12);add(ui.text("本轮题量达到 100 题，休息后再继续。",12f,Spring.secondary).apply{gravity=Gravity.CENTER})}
        if(hold().isNotEmpty()){gap(12);add(ui.text(errorText(hold()),13f,Spring.amber).apply{gravity=Gravity.CENTER})}
        gap(24);add(ui.action("家长放行",false,enabled=!busy){parentRelease()});add(quietAction("结束本次守护"){endControl()})
    }
    private fun parentPage(){
        add(ui.text("把规则设置好，陪伴轻松一点",13f,Spring.secondary).apply{gravity=Gravity.CENTER});gap(22)
        add(ui.row().apply{background=Spring.rounded(Spring.greenLight,dp(22).toFloat());setPadding(dp(18),dp(17),dp(18),dp(17));addView(ui.icon("shield",Spring.green,32));addView(ui.column().apply{layoutParams=LinearLayout.LayoutParams(0,-2,1f).apply{marginStart=dp(13)};addView(ui.text("本机守护",17f,Spring.ink,true));addView(ui.gap(4));addView(ui.text(scenarioLabel(),12f,Spring.secondary))});addView(ui.tag(if(active())statusLabel() else if(config.optBoolean("configured"))"已配置" else "待配置"))})
        gap(18);add(ui.section("使用与学习"))
        add(ui.card(0).apply{
            addView(ui.compactSetting("phone","使用场景",scenarioLabel(),!active()){choose("使用场景",listOf("child_own" to "孩子自己的手机","parent_loan" to "家长临时借出"),scenario){scenario=it;draftDirty=true;render(true)}})
            addView(ui.separator());addView(ui.compactSetting("book","学习阶段",stageLabel(),!active()){choose("学习阶段",listOf("primary" to "小学","junior" to "初中","senior" to "高中"),stage){stage=it;draftDirty=true;render(true)}})
            addView(ui.separator());addView(ui.compactSetting("apps","受管应用",if(selectedCount>0)"已选择 $selectedCount 个" else "请选择娱乐应用",!active()){pickApps()})
            val entertainment = if (active()) budgetSeconds() / 60 else entertainmentMinutesDraft
            val rest = if (active()) restDurationSeconds() / 60 else restMinutesDraft
            addView(ui.separator())
            addView(ui.compactSetting("clock", "时间设置", "娱乐 ${entertainment} 分 / 休息 ${rest} 分", !active()) {
                showDurationSettings()
            })
            if(capabilities.optBoolean("supportsManagedMode")){addView(ui.separator());addView(ui.compactSetting("shield","管控方式",if(mode=="managed")"专用受管设备" else "普通模式",!active()){choose("管控方式",listOf("standard" to "普通模式","managed" to "专用受管设备"),mode){mode=it;draftDirty=true;render(true)}})}
        })
        if(active()){gap(8);add(ui.text("本次守护进行中。结束后可调整时长、学段和受管应用。",12f,Spring.secondary).apply{setPadding(dp(6),0,dp(6),0)})}
        gap(18);add(ui.section("安全与权限"))
        add(ui.card(0).apply{
            addView(ui.compactSetting("lock","家长密码",if(hasParent)"已设置" else "请设置独立管理密码"){if(hasParent)showRecoveryOptions() else initializePassword()})
            addView(ui.separator());addView(ui.compactSetting("shield","系统授权",if(missing().isEmpty())"3 项已开启" else "${missing().size} 项待完善"){permissionsSheet()})
            addView(ui.separator());addView(ui.compactSetting("info","恢复码","管理"){showRecoveryOptions()})
        })
        gap(18);add(ui.card(0).apply{addView(ui.compactSetting("info","关于不玩手机","内测版"){aboutSheet()})})
        if(hold().isNotEmpty() || state.optString("health")=="UNAVAILABLE"){
            gap(16);add(notice(if(hold().isNotEmpty())errorText(hold()) else "部分系统授权已关闭，守护暂时不可用。请检查授权后重新核对。"));add(ui.action("重新核对状态",false,enabled=!busy){reconcile()})
        }
        add(privacy("本机管理，无需儿童账号"));gap(18)
        if(!hasParent){gap(10);add(ui.text("先设置家长密码，再保存本机设置。",12f,Spring.secondary).apply{gravity=Gravity.CENTER})}
    }
    private fun parentFooter()=ui.column().apply{
        setPadding(dp(20),dp(10),dp(20),dp(14));setBackgroundColor(Spring.background)
        if(!active()){
            val label=if(!hasParent)"设置家长密码" else if(selectedCount==0)"选择受管应用" else if(busy)"正在保存…" else "保存设置"
            addView(ui.action(label,enabled=!busy){if(!hasParent)initializePassword() else if(selectedCount==0)pickApps() else saveSettings()})
        }else{
            if(phase() in setOf("EXAM","RESTING"))addView(ui.action("家长放行本轮",false,enabled=!busy){parentRelease()})
            addView(quietAction("结束本次守护",Spring.red){endControl()})
        }
    }
    private fun showDurationSettings() {
        showSheet("时间设置", "以整分钟设置。确定后，在家长中心保存，下次开启守护时生效。") { content, dialog ->
            val entertainment = minuteInput(content, "每段娱乐", entertainmentMinutesDraft)
            val rest = minuteInput(content, "每次休息", restMinutesDraft)
            val error = ui.text("", 13f, Spring.red).apply { visibility = View.GONE }
            content.addView(error)
            content.addView(ui.action("确定时长") {
                val playValue = entertainment.text.toString().toIntOrNull()
                val restValue = rest.text.toString().toIntOrNull()
                if (playValue == null || restValue == null || playValue !in 1..120 || restValue !in 1..120) {
                    error.text = "请输入 1–120 的整数分钟。"
                    error.visibility = View.VISIBLE
                    return@action
                }
                entertainmentMinutesDraft = playValue
                restMinutesDraft = restValue
                draftDirty = true
                dialog.dismiss()
                render(true)
            })
            content.addView(quietAction("取消") { dialog.dismiss() })
        }
    }

    private fun minuteInput(content: LinearLayout, label: String, initial: Int): EditText {
        content.addView(ui.text(label + "（分钟）", 15f, Spring.ink, true))
        content.addView(ui.gap(8))
        val field = input(label + "分钟数", max = 12).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            gravity = Gravity.CENTER
            setSelectAllOnFocus(true)
            setText(initial.toString())
            layoutParams = LinearLayout.LayoutParams(0, dp(54), 1f).apply {
                setMargins(dp(8), 0, dp(8), 0)
            }
        }
        val row = ui.row()
        for (delta in listOf(-1, 1)) {
            if (delta == 1) row.addView(field)
            val symbol = if (delta < 0) "−" else "+"
            val button = ui.action(symbol, primary = false) {
                val current = (field.text.toString().toIntOrNull() ?: initial).coerceIn(1, 120)
                field.setText((current + delta).coerceIn(1, 120).toString())
            }.apply {
                contentDescription = label + if (delta < 0) "减少 1 分钟" else "增加 1 分钟"
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(54))
            }
            row.addView(button)
        }
        content.addView(row)
        content.addView(ui.gap(16))
        return field
    }

    private fun pickApps(){
        rpc("pickManagedApplications"){r->if(r.optString("code")=="OK"){val result=r.getJSONObject("result");selection=result.getString("selectionId");selectedCount=result.getInt("count");draftDirty=true;render(true)}}
    }
    private fun saveSettings(){parent("saveConfiguration","保存本机设置"){ticket->
        command("saveConfiguration",obj("authorizationTicket" to ticket,"expectedConfigRevision" to config.optInt("revision"),"schoolStage" to stage,"gradeTag" to null,"deviceScenario" to scenario,"controlMode" to mode,"selectedAppSetId" to selection,
            "entertainmentMinutes" to entertainmentMinutesDraft, "restMinutes" to restMinutesDraft)){r->
            if(r.optString("code")=="OK"){draftDirty=false;config.put("configured",true);config.put("revision",r.optJSONObject("result")?.optInt("configRevision")?:config.optInt("revision"));navigate("home");refreshAll()}
        }
    }}
    private fun startControl(){parent("startSession","开启本机守护"){ticket->command("startSession",obj("authorizationTicket" to ticket,"configRevision" to config.optInt("revision")))}}
    private fun parentRelease(){parent("parentRelease","放行本轮"){ticket->command("parentRelease",obj("authorizationTicket" to ticket))}}
    private fun endControl(){parent("endSession","结束本次守护"){ticket->command("endSession",obj("authorizationTicket" to ticket)){r->if(r.optString("code")=="OK")navigate("home")}}}
    private fun reconcile(){if(busy)return;busy=true;rpc("reconcile"){busy=false;refreshAll()}}
    private fun choose(title:String,options:List<Pair<String,String>>,selected:String,done:(String)->Unit){
        showSheet(title,"选择后，记得保存设置。"){content,d->
            for((id,label) in options){content.addView(ui.action(if(id==selected)"$label  ✓" else label,false){d.dismiss();done(id)});content.addView(ui.gap(9))}
        }
    }
    private fun permissionsSheet(){
        showSheet("系统授权","这三项权限用于本机计时、应用限制和状态提醒。"){content,d->
            val items=listOf(Triple("usage_access","使用情况访问","只统计所选娱乐应用的使用时间"),Triple("accessibility_service","应用限制服务","娱乐暂停时，显示练习与休息入口"),Triple("notifications","状态通知","显示本机守护正在运行的提示"))
            for((id,title,detail) in items){content.addView(ui.setting(if(id=="notifications")"info" else "shield",title,if(id in missing())detail else "已开启"){d.dismiss();rpc("requestPlatformAuthorization",obj("permission" to id)){}});content.addView(ui.gap(8))}
            content.addView(ui.text("关闭权限、强行停止或卸载应用会中断普通模式的守护。",12f,Spring.secondary));content.addView(ui.gap(16));content.addView(ui.action("重新检查",false){d.dismiss();refreshAll()})
        }
    }
    private fun quietAction(label:String,color:Int=Spring.secondary,click:()->Unit)=ui.text(label,13f,color).apply{
        gravity=Gravity.CENTER;minimumHeight=dp(46);setPadding(dp(10),dp(12),dp(10),dp(12));background=Spring.ripple(Color.TRANSPARENT,dp(14).toFloat());isFocusable=true;setOnClickListener{if(!busy)click()}
    }
    private fun input(hint:String,password:Boolean=false,max:Int=128)=EditText(this).apply{
        this.hint=hint;setTextColor(Spring.ink);setHintTextColor(Spring.secondary);textSize=16f;isSingleLine=true
        inputType=if(password)InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD else InputType.TYPE_CLASS_TEXT
        filters=arrayOf(InputFilter.LengthFilter(max));background=Spring.rounded(Spring.background,dp(15).toFloat(),Spring.line)
        setPadding(dp(16),dp(14),dp(16),dp(14));minHeight=dp(54);layoutParams=LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(12)}
        importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    }
    private fun clearInputs(view:View){if(view is EditText)view.text.clear();if(view is android.view.ViewGroup)for(i in 0 until view.childCount)clearInputs(view.getChildAt(i))}
    private fun showSheet(title:String,subtitle:String,secure:Boolean=false,build:(LinearLayout,Dialog)->Unit){
        sheet?.dismiss();val d=Dialog(this);d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val content=ui.column(24).apply{background=Spring.rounded(Spring.white,dp(28).toFloat());isFocusableInTouchMode=true}
        content.addView(View(this).apply{background=Spring.rounded(Spring.line,dp(3).toFloat());layoutParams=LinearLayout.LayoutParams(dp(34),dp(4)).apply{gravity=Gravity.CENTER_HORIZONTAL;bottomMargin=dp(20)}})
        content.addView(ui.text(title,23f,Spring.ink,true));if(subtitle.isNotEmpty()){content.addView(ui.gap(10));content.addView(ui.text(subtitle,13f,Spring.secondary))};content.addView(ui.gap(22))
        build(content,d)
        val scroller=ScrollView(this).apply{isVerticalScrollBarEnabled=false;addView(content)}
        val outer=FrameLayout(this).apply{setPadding(dp(10),dp(12),dp(10),dp(12));addView(scroller)}
        d.setContentView(outer);d.window?.apply{setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT));addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);setDimAmount(.25f);setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);if(secure)addFlags(WindowManager.LayoutParams.FLAG_SECURE)}
        d.setOnDismissListener{clearInputs(content);if(sheet===d)sheet=null}
        sheet=d;d.show();d.window?.setLayout(-1,-2);d.window?.setGravity(Gravity.BOTTOM)
        outer.post{val maxHeight=(resources.displayMetrics.heightPixels*.86f).toInt();if(outer.height>maxHeight)d.window?.setLayout(-1,maxHeight)}
    }
    private fun parent(action:String,title:String,
        subtitle:String="输入独立的家长密码。验证不会改变当前练习或休息进度。",done:(String)->Unit){
        if(!hasParent){navigate("parent");initializePassword();return}
        showSheet(title,subtitle,true){content,d->
            val pin=input("6 至 12 位管理密码",true,12);content.addView(pin)
            val error=ui.text("",12f,Spring.red).apply{visibility=View.GONE};content.addView(error)
            lateinit var verify:TextView
            verify=ui.action("验证并继续"){
                if(pin.text.length !in 6..12){error.text="请输入 6 至 12 位数字密码。";error.visibility=View.VISIBLE;return@action}
                verify.isEnabled=false;verify.text="正在验证…"
                rpc("getSnapshot",showErrors=false){s->
                    if(!d.isShowing)return@rpc
                    if(s.optString("code")!="OK"){error.text=errorText(s.optString("code"));error.visibility=View.VISIBLE;verify.isEnabled=true;verify.text="验证并继续";return@rpc}
                    rpc("verifyParentSecret",obj("password" to pin.text.toString(),"action" to action,"sessionId" to state.opt("sessionId"),"expectedStateVersion" to state.optInt("stateVersion")),false){r->
                        if(d.isShowing){verify.isEnabled=true;verify.text="验证并继续"
                            if(r.optString("code")=="OK"){val ticket=r.getJSONObject("result").getString("authorizationTicket");pin.text.clear();d.dismiss();done(ticket)}
                            else{error.text=errorText(r.optString("code"));error.visibility=View.VISIBLE;pin.text.clear()}
                        }
                    }
                }
            };content.addView(verify);content.addView(quietAction("取消"){d.dismiss()})
        }
    }
    private fun initializePassword(){
        showSheet("设置家长密码","请使用与孩子解锁手机不同的 6 至 12 位数字密码。",true){content,d->
            val first=input("输入管理密码",true,12);val second=input("再次输入管理密码",true,12);content.addView(first);content.addView(second)
            val error=ui.text("",12f,Spring.red).apply{visibility=View.GONE};content.addView(error)
            lateinit var submit:TextView
            submit=ui.action("设置并生成恢复码"){
                if(first.text.length !in 6..12 || first.text.toString()!=second.text.toString()){error.text="请检查密码长度，并确保两次输入一致。";error.visibility=View.VISIBLE;return@action}
                submit.isEnabled=false;d.setCancelable(false)
                rpc("initializeParentSecret",obj("password" to first.text.toString()),false){r->
                    submit.isEnabled=true;d.setCancelable(true)
                    if(r.optString("code")=="OK"){hasParent=true;val code=r.getJSONObject("result").getString("recoveryCode");d.dismiss();showRecovery(code)}
                    else{error.text=errorText(r.optString("code"));error.visibility=View.VISIBLE}
                }
            };content.addView(submit);content.addView(quietAction("稍后设置"){d.dismiss()})
        }
    }
    private fun showRecovery(code:String){
        showSheet("请保存恢复码","这 10 位恢复码只展示一次，忘记家长密码时可用它重设。输入时大小写均可。",true){content,d->
            d.setCancelable(false);d.setCanceledOnTouchOutside(false)
            content.addView(ui.text(code,24f,Spring.greenDark,true).apply {
                tag = RECOVERY_CODE_TAG
                typeface = Typeface.MONOSPACE
                gravity = Gravity.CENTER
                setTextIsSelectable(true)
                setPadding(dp(12), dp(18), dp(12), dp(18))
                background = Spring.rounded(Spring.greenLight, dp(16).toFloat())
            })
            content.addView(ui.gap(22));content.addView(ui.action("我已离机保存"){d.dismiss();refreshAll()})
        }
    }
    private fun showRecoveryOptions(){
        if(!hasParent){initializePassword();return}
        showSheet("家长密码与恢复码","可以验证家长密码来换码。忘记密码时，可用已保存的恢复码重设。"){content,d->
            content.addView(ui.action("更换恢复码"){d.dismiss();rotateRecoveryCode()})
            content.addView(ui.gap(10))
            content.addView(ui.action("使用恢复码重设密码",false){d.dismiss();recoverPassword()})
            content.addView(quietAction("知道了"){d.dismiss()})
        }
    }
    private fun rotateRecoveryCode() {
        if (busy) return
        parent("rotateRecoveryCode", "更换恢复码", "验证家长密码后生成 10 位新恢复码，旧码随即失效。") { ticket ->
            busy = true
            rpc("rotateRecoveryCode", obj("authorizationTicket" to ticket)) { response ->
                busy = false
                if (response.optString("code") == "OK") showRecovery(response.getJSONObject("result").getString("recoveryCode"))
                else render(true)
            }
        }
    }
    private fun recoverPassword(){
        showSheet("重设家长密码","当前练习和休息进度会保留。成功后，旧恢复码会失效。",true){content,d->
            val recovery = input("输入离机保存的恢复码").apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
            val pin=input("新的 6 至 12 位密码",true,12);val confirm=input("再次输入新密码",true,12);content.addView(recovery);content.addView(pin);content.addView(confirm)
            val error=ui.text("",12f,Spring.red).apply{visibility=View.GONE};content.addView(error)
            lateinit var submit:TextView
            submit=ui.action("重设并生成新恢复码"){
                if(pin.text.length !in 6..12 || pin.text.toString()!=confirm.text.toString()){error.text="请检查新密码长度，并确保两次输入一致。";error.visibility=View.VISIBLE;return@action}
                submit.isEnabled=false;d.setCancelable(false)
                rpc("recoverParentSecret",obj("recoveryCode" to recovery.text.toString().trim(),"newPassword" to pin.text.toString()),false){r->
                    submit.isEnabled=true;d.setCancelable(true)
                    if(r.optString("code")=="OK"){val code=r.getJSONObject("result").getString("recoveryCode");d.dismiss();showRecovery(code)}else{error.text=errorText(r.optString("code"));error.visibility=View.VISIBLE}
                }
            };content.addView(submit);content.addView(quietAction("取消"){d.dismiss()})
        }
    }
    private fun confirmRest(){
        val duration = durationLabel(restDurationSeconds())
        showSheet("休息也是一种进步","现在开始休息 $duration，本轮练习会结束。休息到期后恢复一段娱乐时间，不用重新完成旧试卷。"){content,d->
            content.addView(ui.action("开始休息 $duration"){d.dismiss();command("requestRest",paperPayload())});content.addView(quietAction("继续这一轮练习"){d.dismiss()})
        }
    }
    private fun showRules(){
        showSheet("一个简单的约定","一起约定，慢慢养成。"){content,d->
            val rules=listOf(("每段娱乐 " + durationLabel(budgetSeconds())) to "只计算所选应用的实际使用，锁屏会暂停计量。","每轮从 6 题开始" to "英语、语文、数学各两题。答错一次追加两题，订正原题后再继续。","也可以选择休息" to ("主动休息或题量达到 100 题后，休息 " + durationLabel(restDurationSeconds()) + "。必要功能仍可使用。"),"由家长把握节奏" to "完成整卷或休息结束后恢复一段额度。每日娱乐总量默认不设上限，家长可以放行或结束守护。")
            rules.forEach{(a,b)->content.addView(ui.text(a,16f,Spring.ink,true));content.addView(ui.gap(6));content.addView(ui.text(b,13f,Spring.secondary));content.addView(ui.gap(20))}
            content.addView(ui.action("知道了"){d.dismiss()})
        }
    }
    private fun aboutSheet(){
        showSheet("关于不玩手机","春日绿 · ${BuildConfig.VERSION_NAME}"){content,d->
            content.addView(ui.text("只管理这台设备，不需要儿童账号。学习记录留在本机。",15f,Spring.ink));content.addView(ui.gap(16))
            content.addView(ui.text("当前为内测版本，题库仍待人工审校，完整品牌兼容验收尚未完成。普通安装无法阻止强行停止、卸载或撤销授权。",13f,Spring.secondary));content.addView(ui.gap(20))
            content.addView(ui.action("了解使用规则",false){d.dismiss();showRules()});content.addView(quietAction("查看脱敏诊断"){d.dismiss();parent("exportDiagnostics","查看脱敏诊断"){ticket->command("exportDiagnostics",obj("authorizationTicket" to ticket)){r->if(r.optString("code")=="OK")diagnosticsSheet(r.getJSONObject("result"))}}})
        }
    }
    private fun diagnosticsSheet(data:JSONObject){showSheet("脱敏诊断","仅用于排查，不包含密码、原始答案或受管应用列表。",true){content,d->content.addView(ui.text(data.toString(2),11f,Spring.secondary).apply{typeface=Typeface.MONOSPACE;setTextIsSelectable(true)});content.addView(ui.gap(16));content.addView(ui.action("关闭"){d.dismiss()})}}

    private fun openHistory(){
        if(!hasParent){navigate("history");return}
        if(historyAuthorized && screen=="history")return
        parent("viewHistory","查看本机记录"){ticket->command("getLearningSummary",obj("authorizationTicket" to ticket)){r->if(r.optString("code")=="OK"){records=r.getJSONObject("result").optJSONArray("papers")?:JSONArray();historyAuthorized=true;navigate("history")}}}
    }
    private fun historyPage(){
        add(ui.heading("每一点进步，\n都值得记住","最近 100 轮练习，仅保存在本机"))
        if(!historyAuthorized){
            add(ui.card(24).apply{gravity=Gravity.CENTER;addView(ui.iconTile("lock",size=56));addView(ui.gap(18));addView(ui.text("由家长查看学习记录",18f,Spring.ink,true).apply{gravity=Gravity.CENTER});addView(ui.gap(9));addView(ui.text("验证家长密码后，查看本机真实的练习与订正记录。",13f,Spring.secondary).apply{gravity=Gravity.CENTER});addView(ui.gap(22));addView(ui.action(if(hasParent)"验证并查看" else "先完成家长设置"){if(hasParent)openHistory() else navigate("parent")})});return
        }
        if(records.length()==0){add(ui.card(28).apply{gravity=Gravity.CENTER;addView(ui.iconTile("book",size=64));addView(ui.gap(20));addView(ui.text("第一份进步，还在路上",19f,Spring.ink,true).apply{gravity=Gravity.CENTER});addView(ui.gap(10));addView(ui.text("完成一轮练习后，记录会出现在这里。",13f,Spring.secondary).apply{gravity=Gravity.CENTER})});return}
        val rows=(0 until records.length()).map{records.getJSONObject(it)}
        add(ui.row().apply{background=Spring.rounded(Spring.greenLight,dp(22).toFloat());setPadding(dp(4),dp(20),dp(4),dp(20));for((value,label)in listOf(records.length() to "已记录轮次",rows.count{it.optString("status")=="COMPLETED"} to "完成整卷",rows.sumOf{it.optInt("correctCount")} to "答对题数")){addView(ui.column().apply{gravity=Gravity.CENTER;layoutParams=LinearLayout.LayoutParams(0,-2,1f);addView(ui.text(value.toString(),29f,Spring.greenDark,true).apply{gravity=Gravity.CENTER});addView(ui.gap(7));addView(ui.text(label,11f,Spring.secondary).apply{gravity=Gravity.CENTER})})}});gap(20)
        for(row in rows){val completed=row.optString("status")=="COMPLETED";add(ui.card(18).apply{
            val header=ui.row();header.addView(ui.iconTile(if(completed)"check" else "book",if(completed)Spring.green else Spring.amber,if(completed)Spring.greenLight else Spring.amberLight));header.addView(ui.column().apply{layoutParams=LinearLayout.LayoutParams(0,-2,1f).apply{marginStart=dp(12)};addView(ui.text(paperStatus(row.optString("status")),15f,Spring.ink,true));addView(ui.gap(5));addView(ui.text(SimpleDateFormat("M月d日 HH:mm",Locale.CHINA).format(Date(row.optLong("createdAtMs"))),11f,Spring.secondary))});addView(header);addView(ui.gap(14));addView(ui.text("完成 ${row.optInt("correctCount")} / ${row.optInt("questionCount")} 题 · 错误提交 ${row.optInt("incorrectCount")} 次",13f,Spring.secondary))
        });gap(12)}
    }
    private fun paperStatus(s:String)=when(s){"COMPLETED"->"这一轮，全部完成";"CAPPED"->"达到题量上限，进入休息";"ABANDONED_REST"->"主动选择了休息";"PARENT_RELEASED"->"家长已处理";else->"练习进行中"}
    private fun errorText(code:String)=when(code){
        "STALE_STATE"->"状态刚刚有变化，请重新操作。进度已保留。"
        "PARENT_AUTH_REQUIRED"->"请重新验证家长密码。"
        "PARENT_AUTH_FAILED"->"密码或恢复码不正确，请检查后再试。"
        "PARENT_AUTH_RATE_LIMITED"->"连续尝试次数较多，请等待后再试。休息时间不受影响。"
        "INVALID_PARENT_SECRET_FORMAT"->"请使用 6 至 12 位数字密码。"
        "INVALID_ANSWER_FORMAT"->"请检查答案格式。英语需选两个不同选项，数学仅接受规定的数字或字母。"
        "CONTENT_UNAVAILABLE"->"本轮题库暂时不可用，进度已保留，请由家长处理。"
        "CLOCK_UNTRUSTED"->"设备重启或时间依据变化，需要家长放行本轮或结束守护。"
        "STORAGE_UNAVAILABLE"->"暂时无法读取本机数据。请保留应用数据并重新打开。"
        "POLICY_RECOVERY_REQUIRED","POLICY_APPLY_FAILED"->"系统守护需要重新核对，请检查权限。"
        "MONITOR_REGISTRATION_FAILED"->"系统计量尚未准备好，请重新核对后再继续。"
        "POLICY_CLEANUP_PENDING"->"限制清理尚未完成，请重新核对状态。"
        "PERMISSION_REQUIRED"->"请先完善系统授权。"
        "CORE_CAPABILITY_UNVERIFIED","UNSUPPORTED_PLATFORM"->"当前平台的守护能力尚未完成验证，暂时不能开启。"
        "INVALID_PHASE"->"当前状态已变化，请刷新后再操作。"
        else->"操作暂未完成，请核对后重试。"
    }
}
