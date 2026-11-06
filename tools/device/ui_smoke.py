"""UI interaction checks for the native preview. Only runs on this project's emulators.

The debug-only inspector reads this app's actual visible views. It does not
connect UiAutomation, read other apps, expose text inputs, or change UI state.
All interactions below use ADB touches/keyboard input. Rule thresholds and some
remaining fixture answers explicitly use the existing debug RPC.
"""
import argparse,json,time,subprocess
from pathlib import Path
from qa import adb,ADB,APP,ROOT,rpc,okay,snapshot,credential,paper,answer,parent_action
p=argparse.ArgumentParser();p.add_argument('--serial',default='emulator-5558');a=p.parse_args();s=a.serial
if not s.startswith('emulator-') or adb(s,'shell','getprop','ro.kernel.qemu').strip()!='1':raise SystemExit('Emulator-only UI checks')
folder=ROOT/'reports/local/spring-ui';folder.mkdir(parents=True,exist_ok=True);results=[]
def view():return okay(rpc(s,'getUiForTesting'))
def elements():return view()['elements']
def wait(fn,seconds=15):
 end=time.monotonic()+seconds
 while time.monotonic()<end:
  try:r=fn()
  except (RuntimeError,KeyError):r=None
  if r:return r
  time.sleep(.2)
 raise TimeoutError('UI condition did not arrive')
def has(text):return any(text in x['text'] for x in elements())
def tap(text,scroll=True):
 for _ in range(5 if scroll else 1):
  tree=view();nodes=[n for n in tree['elements'] if n['text']==text]
  clickable=[n for n in nodes if n['clickable']]
  if clickable:nodes=clickable
  if len(nodes)==1:
   n=nodes[0]
   if not n['enabled']:raise RuntimeError('Control disabled: '+text)
   x,y,r,b=n['bounds'];adb(s,'shell','input','tap',str((x+r)//2),str((y+b)//2));time.sleep(.15);return
  if len(nodes)>1:raise RuntimeError('Ambiguous UI text: '+text)
  bottom=max(n['bounds'][3] for n in tree['elements']);top=min(n['bounds'][1] for n in tree['elements']);x=tree['width']//2
  adb(s,'shell','input','swipe',str(x),str(bottom-100),str(x),str(top+200),'280')
 raise RuntimeError('Visible control missing: '+text)
def fill(hint,value):
 n=wait(lambda:next((x for x in elements() if x.get('hint')==hint),None));x,y,r,b=n['bounds']
 adb(s,'shell','input','tap',str((x+r)//2),str((y+b)//2))
 try:adb(s,'shell','input','text',value)
 except subprocess.CalledProcessError:raise RuntimeError('Test input was rejected; input value is not logged') from None
def verify(pin=None):
 fill('6 至 12 位管理密码',pin or credential(s)['password']);tap('验证并继续')
def record(name,passed,**evidence):
 results.append({'case':name,'passed':bool(passed),**evidence});(folder/('ui-'+s+'.json')).write_text(json.dumps({'device':'Android emulator','api':adb(s,'shell','getprop','ro.build.version.sdk').strip(),'cases':results},ensure_ascii=False,indent=2)+'\n');print(json.dumps(results[-1],ensure_ascii=False),flush=True)
 if not passed:raise AssertionError(name)
def capture(name):
    # Only non-sensitive initial screens are captured here. Password dialogs use
    # FLAG_SECURE; other visual checks use a fresh Activity and persisted state.
 with (folder/(s+'-'+name+'.png')).open('wb') as f:subprocess.run([ADB,'-s',s,'exec-out','screencap','-p'],stdout=f,check=True)
def config():return okay(rpc(s,'getConfiguration'))
def source_question(q):
 return next(x for x in json.loads((ROOT/'content/development/bundle.json').read_text())['questions'] if x['id']==q['id'])
def current():
 p=paper(s);return next(x for x in p['questions'] if x['instanceId']==p['focusInstanceId'])
def choose_words(ids,q):
 for id in ids:tap(next(x['text'] for x in q['options'] if x['id']==id))

if snapshot(s).get('sessionId'):okay(parent_action(s,'endSession'))
adb(s,'shell','am','start','-f','0x14000000','-n',APP+'/.MainActivity')
wait(lambda:has('今天，也有好节奏'));capture('android-home')
tap('家长中心');wait(lambda:has('把规则设置好'));capture('android-parent')
record('parent_save_action_visible',any(x['text']=='保存设置' for x in elements()))
tap('学习阶段');tap('初中');tap('保存设置');verify()
wait(lambda:config()['schoolStage']=='junior');wait(lambda:has('今天，也有好节奏'))
record('grade_selection_saved_through_parent_ui',config()['schoolStage']=='junior')
tap('家长中心');tap('学习阶段');tap('小学');tap('保存设置');verify();wait(lambda:config()['schoolStage']=='primary');wait(lambda:has('今天，也有好节奏'))
record('settings_can_be_restored_through_ui',config()['schoolStage']=='primary')
tap('开启本机守护')
secret=credential(s)['password'];wrong=secret[:-1]+str((int(secret[-1])+1)%10);verify(wrong)
wait(lambda:has('密码或恢复码不正确'));record('wrong_parent_password_does_not_start_control',snapshot(s)['phase']=='IDLE')
verify();wait(lambda:snapshot(s)['phase']=='PLAYING');wait(lambda:has('守护中'));record('parent_start_action_reaches_native_coordinator',snapshot(s)['health']=='ACTIVE')
okay(rpc(s,'simulateThresholdForRules'));wait(lambda:has('专心做好这一题'));record('threshold_opens_quiz_page',snapshot(s)['phase']=='EXAM',threshold='debug injection')
q=current();definition=source_question(q);right=definition['correctOptionIds'];wrong_id=next(x['id'] for x in q['options'] if x['id'] not in right);original=q['instanceId']
choose_words([right[0],wrong_id],q);tap('提交答案');wait(lambda:has('本次已追加 2 题'));record('wrong_choice_shows_explanation_and_adds_two',snapshot(s)['questionCount']==8)
tap('回到原题订正');wait(lambda:has('换个思路，再试一次'));record('explanation_returns_to_original_question',paper(s)['focusInstanceId']==original)
choose_words(right,q);tap('提交答案');wait(lambda:paper(s)['focusInstanceId']!=original)
wait(lambda:has(current()['prompt']));record('new_question_resets_scroll_to_prompt',has(current()['prompt']))
q=current()
if q['answerType']=='poem_text':
 fill('写下缺少的诗句','draft123');time.sleep(4.2)
 record('text_draft_survives_snapshot_refresh',any(x['text']=='提交答案' and x['enabled'] for x in elements()))
 okay(answer(s,True));wait(lambda:current()['instanceId']!=q['instanceId'])
q=current()
if q['answerType']=='math_ascii':
 value=source_question(q)['acceptedAnswers'][0];fill('输入数字或英文字母',value);tap('提交答案');wait(lambda:current()['instanceId']!=q['instanceId'])
 record('math_text_submitted_through_ui',snapshot(s)['correctCount']>=3)
for _ in range(12):
 if snapshot(s)['phase']!='EXAM':break
 okay(answer(s,True))
wait(lambda:snapshot(s)['phase']=='PLAYING');wait(lambda:has('今天，也有好节奏'));record('completed_paper_returns_home_with_new_budget',snapshot(s)['observedUsedSeconds']==0,remainingAnswers='fixture RPC')
okay(rpc(s,'simulateThresholdForRules'));wait(lambda:has('专心做好这一题'));tap('想休息一会儿');wait(lambda:has('现在开始休息 60 分钟'));tap('继续这一轮练习')
record('cancel_rest_keeps_current_paper',snapshot(s)['phase']=='EXAM')
tap('想休息一会儿');tap('开始休息 60 分钟');wait(lambda:snapshot(s)['phase']=='RESTING');wait(lambda:has('给眼睛，放个小假'));record('rest_confirmation_reaches_native_state',snapshot(s)['restRemainingSeconds']>3500)
tap('家长放行');verify();wait(lambda:snapshot(s)['phase']=='PLAYING');wait(lambda:has('今天，也有好节奏'));record('parent_release_works_from_rest_page',snapshot(s)['runtimeHold'] is None)
tap('记录');verify();wait(lambda:has('每一点进步'));record('history_requires_parent_verification_and_shows_actual_records',has('答对题数'))
tap('今日');tap('记录');wait(lambda:has('输入独立的家长密码'));tap('取消');record('leaving_history_requires_fresh_parent_verification',has('今天，也有好节奏'))
tap('家长中心');tap('结束本次守护');verify();wait(lambda:snapshot(s)['phase']=='IDLE');wait(lambda:has('今天，也有好节奏'))
record('parent_end_clears_control_from_ui',snapshot(s).get('sessionId') is None)
print('Native UI smoke checks passed.',flush=True)
