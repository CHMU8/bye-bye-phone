"""ADB helpers for the debug-only harness. Credential output is deliberately redacted."""
from pathlib import Path
import json,subprocess,shlex,uuid,secrets,os,argparse,xml.etree.ElementTree as ET,re,time
ROOT=Path(__file__).resolve().parents[2]
ADB=os.environ.get('BYEPHONE_ADB',str(ROOT/'.toolchains/android-sdk/platform-tools/adb'))
APP='com.chmu.byephone.harness'
def adb(serial,*args,**kw):
    return subprocess.run([ADB,'-s',serial,*args],capture_output=True,text=True,check=True,**kw).stdout

def rpc(serial,method,data=None):
    correlation=str(uuid.uuid4())
    payload=json.dumps({'method':method,'input':data or {},'debugRequestId':correlation},ensure_ascii=False,separators=(',',':'))
    command='am broadcast -n '+APP+'/.DebugRpcReceiver --es request '+shlex.quote(payload)
    result=subprocess.run([ADB,'-s',serial,'shell',command],capture_output=True,text=True,timeout=40)
    if result.returncode:raise RuntimeError('ADB rejected the debug request')
    path='cache/debug-rpc/'+correlation+'.json'
    deadline=time.monotonic()+15
    while time.monotonic()<deadline:
        result=subprocess.run([ADB,'-s',serial,'exec-out','run-as',APP,'cat',path],capture_output=True,text=True,timeout=10)
        if result.returncode==0 and result.stdout.lstrip().startswith('{'):
            response=json.loads(result.stdout)
            if response.get('debugRequestId')!=correlation:raise RuntimeError('Uncorrelated debug response')
            adb(serial,'shell','run-as',APP,'rm',path)
            return response
        time.sleep(0.1)
    raise TimeoutError('Timed out waiting for this exact debug request; stale responses are never accepted.')

def okay(response):
    if response.get('code')!='OK':raise RuntimeError(response.get('code','MISSING_RESPONSE')+' '+response.get('exceptionType',''))
    return response.get('result') or {}

def snapshot(serial):return okay(rpc(serial,'getSnapshot'))
def command(serial,method,payload,request_id=None):
    state=snapshot(serial)
    return rpc(serial,method,{'requestId':request_id or str(uuid.uuid4()),'sessionId':state.get('sessionId'),'expectedStateVersion':state['stateVersion'],'payload':payload})

def credential_file(serial):return ROOT/'.runtime/device-qa'/f'{serial}.json'
def credential(serial):return json.loads(credential_file(serial).read_text())
def ticket(serial,action):
    for _ in range(3):
        state=snapshot(serial)
        response=rpc(serial,'verifyParentSecret',{'password':credential(serial)['password'],'action':action,'sessionId':state.get('sessionId'),'expectedStateVersion':state['stateVersion']})
        if response.get('code')!='STALE_STATE':return okay(response)['authorizationTicket']
    raise RuntimeError('State kept changing while obtaining a parent ticket')

def setup(serial):
    parent=okay(rpc(serial,'getParentStatus'))
    if not parent['configured']:
        password=str(secrets.randbelow(900000)+100000)
        result=okay(rpc(serial,'initializeParentSecret',{'password':password}))
        path=credential_file(serial);path.parent.mkdir(parents=True,exist_ok=True)
        fd=os.open(path,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
        with os.fdopen(fd,'w') as f:json.dump({'password':password,'recoveryCode':result['recoveryCode']},f)
    elif not credential_file(serial).exists():raise RuntimeError('Existing parent setup has no matching QA credential; refusing to replace it.')
    config=okay(rpc(serial,'getConfiguration'))
    if not config.get('configured'):
        selection=okay(rpc(serial,'registerTestTargets'))['selectionId']
        okay(command(serial,'saveConfiguration',{'expectedConfigRevision':0,'schoolStage':'primary','gradeTag':None,'deviceScenario':'child_own','controlMode':'standard','selectedAppSetId':selection,'authorizationTicket':ticket(serial,'saveConfiguration')}))
    return {'configured':True,'managedApplications':['计时测试甲','计时测试乙']}

def parent_action(serial,method):
    action=method
    payload={'authorizationTicket':ticket(serial,action)}
    if method=='startSession':payload['configRevision']=okay(rpc(serial,'getConfiguration'))['revision']
    return command(serial,method,payload)

def paper(serial):return okay(rpc(serial,'getCurrentPaper',{'paperId':snapshot(serial)['paperId']}))
def answer(serial,correct):
    p=paper(serial);q=next(q for q in p['questions'] if q['instanceId']==p['focusInstanceId'])
    source=json.loads((ROOT/'content/development/bundle.json').read_text())
    definition=next(v for v in source['questions'] if v['id']==q['id'])
    if q['answerType']=='english_select2':
        right=definition['correctOptionIds'];wrong=next(o['id'] for o in q['options'] if o['id'] not in right)
        value={'optionIds':right if correct else [right[0],wrong]}
    else:value={'text':definition['acceptedAnswers'][0] if correct else ('错误答案' if q['answerType']=='poem_text' else '999999')}
    return command(serial,'submitAnswer',{'paperId':p['paperId'],'expectedPaperRevision':p['revision'],'questionInstanceId':q['instanceId'],'answer':value})

def close_explanation(serial):
    p=paper(serial)
    return command(serial,'closeExplanation',{'paperId':p['paperId'],'expectedPaperRevision':p['revision'],'questionInstanceId':p['focusInstanceId']})

def request_rest(serial):
    p=paper(serial)
    return command(serial,'requestRest',{'paperId':p['paperId'],'expectedPaperRevision':p['revision']})

def ui(serial):
    # UIAutomator temporarily suppresses accessibility services; never use this to verify the guard overlay.
    adb(serial,'shell','uiautomator','dump','/sdcard/byephone-qa-window.xml',timeout=20)
    tree=ET.fromstring(adb(serial,'exec-out','cat','/sdcard/byephone-qa-window.xml'))
    result=[]
    for node in tree.iter('node'):
        text=node.get('text','') or node.get('content-desc','')
        if 'EditText' in node.get('class','') or node.get('password')=='true':text='[输入框]'
        text=re.sub(r'\b(?:(?:[A-F0-9]{5}-){7}[A-F0-9]{5}|[A-Z2-9]{10})\b','[恢复码已隐藏]',text)
        if text or node.get('clickable')=='true':result.append({'text':text,'bounds':node.get('bounds'),'class':node.get('class'),'package':node.get('package'),'clickable':node.get('clickable')=='true','checked':node.get('checked')})
    return result

def tap_text(serial,text):
    matches=[n for n in ui(serial) if n['text']==text]
    clickable=[n for n in matches if n['clickable']]
    if clickable:matches=clickable
    if len(matches)!=1:raise RuntimeError(f'Expected one visible match for {text}, got {len(matches)}')
    coords=list(map(int,re.findall(r'\d+',matches[0]['bounds'])))
    adb(serial,'shell','input','tap',str((coords[0]+coords[2])//2),str((coords[1]+coords[3])//2))

if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('--serial',required=True);p.add_argument('action',choices=['status','capabilities','setup','start','end','release','paper','wrong','correct','close','rest','simulate-threshold','ui']);a=p.parse_args()
    result={}
    if a.action=='status':result=snapshot(a.serial)
    elif a.action=='capabilities':result=okay(rpc(a.serial,'getCapabilities'))
    elif a.action=='setup':result=setup(a.serial)
    elif a.action in ('start','end','release'):result=parent_action(a.serial,{'start':'startSession','end':'endSession','release':'parentRelease'}[a.action])
    elif a.action=='paper':
        result=paper(a.serial);result.pop('questions',None)
    elif a.action in ('wrong','correct'):result=answer(a.serial,a.action=='correct')
    elif a.action=='close':result=close_explanation(a.serial)
    elif a.action=='rest':result=request_rest(a.serial)
    elif a.action=='simulate-threshold':result=rpc(a.serial,'simulateThresholdForRules')
    elif a.action=='ui':result=ui(a.serial)
    print(json.dumps(result,ensure_ascii=False,indent=2))
