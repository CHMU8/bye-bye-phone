"""API-level and native-window regressions. Refuses physical devices.

Uses the debug harness only. Usage threshold injection below tests rules/OS
restriction after a threshold; it is not proof of 20-minute usage measurement.
Do not use uiautomator dump while checking accessibility overlays: it interrupts
other accessibility services on this emulator. WindowManager + screenshots are
used instead.
"""
from pathlib import Path
import argparse,json,time,re,subprocess
from qa import adb,rpc,okay,snapshot,setup,parent_action,answer,close_explanation,request_rest,ROOT,APP

p=argparse.ArgumentParser();p.add_argument('--serial',default='emulator-5556');a=p.parse_args();s=a.serial
if not s.startswith('emulator-') or adb(s,'shell','getprop','ro.kernel.qemu').strip()!='1':raise SystemExit('Emulator only; physical devices require a separately prepared test.')
report=ROOT/'reports/local'/('emulator-'+s+'-regression.json');report.parent.mkdir(parents=True,exist_ok=True)
results=[]
def record(name,passed,**evidence):
    entry={'case':name,'passed':bool(passed),**evidence};results.append(entry)
    report.write_text(json.dumps({'platform':'Android emulator','api':adb(s,'shell','getprop','ro.build.version.sdk').strip(),'thresholdSource':'debug injection except separately recorded natural metering run','cases':results},ensure_ascii=False,indent=2))
    print(json.dumps(entry,ensure_ascii=False),flush=True)
    if not passed:raise AssertionError(name)
def wait_for(fn,timeout=15):
    deadline=time.monotonic()+timeout
    while time.monotonic()<deadline:
        try:value=fn()
        except subprocess.CalledProcessError:value=False
        if value:return value
        time.sleep(.3)
    raise TimeoutError('Expected device state did not arrive')
def launch(package):
    activity='.MainActivity' if package==APP else 'com.chmu.byephone.testtarget.MainActivity'
    adb(s,'shell','am','start','-n',package+'/'+activity)
    time.sleep(1)
def overlay():
    raw=adb(s,'shell','dumpsys','window','windows')
    return any('package='+APP+' ' in b and 'type=2032' in b and 'mHasSurface=true' in b and 'isReadyForDisplay()=true' in b for b in re.split(r'(?=  Window #)',raw))
def capture(name):
    path=report.parent/(s+'-'+name+'.png')
    from qa import ADB
    with path.open('wb') as out:subprocess.run([ADB,'-s',s,'exec-out','screencap','-p'],stdout=out,check=True)
def reconcile():return okay(rpc(s,'reconcile'))
def trigger():
    okay(rpc(s,'simulateThresholdForRules'));wait_for(lambda:snapshot(s)['phase']=='EXAM')

launch(APP)
own=APP+'/com.chmu.byephone.guard.GuardAccessibilityService'
initial_services=adb(s,'shell','settings','get','secure','enabled_accessibility_services').strip()
initial_services=[] if initial_services in ('','null') else initial_services.split(':')
if own not in initial_services:initial_services.append(own)
initial_services=':'.join(initial_services)
adb(s,'shell','appops','set',APP,'GET_USAGE_STATS','allow')
adb(s,'shell','pm','grant',APP,'android.permission.POST_NOTIFICATIONS')
adb(s,'shell','settings','put','secure','enabled_accessibility_services',initial_services)
adb(s,'shell','settings','put','secure','accessibility_enabled','1')
wait_for(lambda:not okay(rpc(s,'getCapabilities'))['missingPermissions']);reconcile();setup(s)
if snapshot(s).get('sessionId'):okay(parent_action(s,'endSession'))
okay(parent_action(s,'startSession'))
base=snapshot(s);launch('com.chmu.byephone.testtarget.one');time.sleep(5)
first=snapshot(s);launch('com.chmu.byephone.testtarget.two');time.sleep(5);second=snapshot(s)
record('selected_apps_share_usage_budget',second['cycleId']==base['cycleId'] and second['observedUsedSeconds']>first['observedUsedSeconds']>0,first=first['observedUsedSeconds'],second=second['observedUsedSeconds'])
adb(s,'shell','input','keyevent','223');time.sleep(3);first=snapshot(s);time.sleep(4);second=snapshot(s)
record('screen_lock_pauses_only',first['observedUsedSeconds']==second['observedUsedSeconds'] and second['phase']=='PLAYING',before=first['observedUsedSeconds'],after=second['observedUsedSeconds'])
adb(s,'shell','input','keyevent','224');adb(s,'shell','wm','dismiss-keyguard');launch(APP);time.sleep(2)
first=snapshot(s);time.sleep(4);second=snapshot(s)
record('unselected_app_not_metered',first['observedUsedSeconds']==second['observedUsedSeconds'],before=first['observedUsedSeconds'],after=second['observedUsedSeconds'])
adb(s,'shell','am','force-stop',APP);launch(APP);time.sleep(3);reconcile();second=snapshot(s)
record('force_stop_reopen_keeps_cycle_and_usage',second['cycleId']==first['cycleId'] and second['observedUsedSeconds']>=first['observedUsedSeconds'] and second['runtimeHold'] is None,phase=second['phase'],before=first['observedUsedSeconds'],after=second['observedUsedSeconds'])
caps=okay(rpc(s,'getCapabilities'))
if 'accessibility_service' in caps['missingPermissions']:
    record('force_stop_loss_of_accessibility_is_disclosed',second['health']=='UNAVAILABLE',missingPermissions=caps['missingPermissions'])
    # Explicit test operator re-authorization. The product must never silently enable its own accessibility service.
    adb(s,'shell','settings','put','secure','enabled_accessibility_services',initial_services)
    adb(s,'shell','settings','put','secure','accessibility_enabled','1')
    wait_for(lambda:not okay(rpc(s,'getCapabilities'))['missingPermissions']);reconcile()

adb(s,'shell','appops','set',APP,'GET_USAGE_STATS','deny');reconcile();first=snapshot(s)
record('usage_permission_revocation_visible',first['health']=='UNAVAILABLE' and first['restrictionStatus']=='unknown',health=first['health'],restriction=first['restrictionStatus'])
adb(s,'shell','appops','set',APP,'GET_USAGE_STATS','allow');reconcile();second=snapshot(s)
record('usage_permission_restore_preserves_budget',second['health']=='ACTIVE' and second['cycleId']==first['cycleId'] and second['observedUsedSeconds']>=first['observedUsedSeconds'],health=second['health'])
trigger()
for name in ('one','two'):
    launch('com.chmu.byephone.testtarget.'+name);wait_for(overlay);capture('emulator-restricted-'+name)
    record('selected_'+name+'_restricted_after_injected_threshold',overlay(),simulation=True)
adb(s,'shell','input','keyevent','3');time.sleep(1)
record('launcher_remains_available',not overlay())
launch(APP)
from qa import paper
original=paper(s)['focusInstanceId']
okay(answer(s,False));first=snapshot(s);okay(close_explanation(s));okay(answer(s,False));second=snapshot(s)
record('each_wrong_submission_adds_two_and_preserves_focus',first['questionCount']==8 and second['questionCount']==10 and paper(s)['focusInstanceId']==original,first=first['questionCount'],second=second['questionCount'])
okay(close_explanation(s));okay(answer(s,True));record('correcting_original_advances_focus',paper(s)['focusInstanceId']!=original)
for _ in range(9):okay(answer(s,True))
second=snapshot(s)
record('complete_paper_grants_one_new_cycle',second['phase']=='PLAYING' and second['cycleId']!=base['cycleId'] and second['observedUsedSeconds']==0,phase=second['phase'],used=second['observedUsedSeconds'])
trigger();okay(request_rest(s));first=snapshot(s);time.sleep(4);second=snapshot(s)
record('rest_counts_elapsed_time_without_screen_lock',second['phase']=='RESTING' and second['restRemainingSeconds']<first['restRemainingSeconds'],before=first['restRemainingSeconds'],after=second['restRemainingSeconds'])
# Preserve the exact service list and restore only after this test's deliberate revocation.
services=adb(s,'shell','settings','get','secure','enabled_accessibility_services').strip();own=APP+'/com.chmu.byephone.guard.GuardAccessibilityService'
other=':'.join(x for x in services.split(':') if x!=own)
if other:adb(s,'shell','settings','put','secure','enabled_accessibility_services',other)
else:adb(s,'shell','settings','delete','secure','enabled_accessibility_services')
time.sleep(1);reconcile()
record('accessibility_revocation_visible',snapshot(s)['health']=='UNAVAILABLE')
adb(s,'shell','settings','put','secure','enabled_accessibility_services',services)
wait_for(lambda:'accessibility_service' not in okay(rpc(s,'getCapabilities'))['missingPermissions']);reconcile()
launch('com.chmu.byephone.testtarget.one');wait_for(overlay)
record('restriction_returns_after_accessibility_restore',overlay())
launch(APP);okay(parent_action(s,'parentRelease'))
record('parent_can_release_rest',snapshot(s)['phase']=='PLAYING')
trigger()
for i in range(47):
    okay(answer(s,False))
    if i<46:okay(close_explanation(s))
second=snapshot(s)
record('47_errors_stop_immediately_at_100_questions',second['questionCount']==100 and second['phase']=='RESTING' and second['restReason']=='paper_limit',questionCount=second['questionCount'],phase=second['phase'])
old_rest=second['restId'];old_cycle=second['cycleId']
adb(s,'reboot');wait_for(lambda:adb(s,'shell','getprop','sys.boot_completed').strip()=='1',timeout=60)
adb(s,'shell','input','keyevent','224');adb(s,'shell','wm','dismiss-keyguard');launch(APP);wait_for(lambda:not okay(rpc(s,'getCapabilities'))['missingPermissions']);reconcile();second=snapshot(s)
record('reboot_during_rest_requires_parent_time_recovery',second['phase']=='RESTING' and second['runtimeHold']=='CLOCK_UNTRUSTED' and second['restId']==old_rest and second['cycleId']==old_cycle,phase=second['phase'],hold=second['runtimeHold'])
okay(parent_action(s,'parentRelease'));wait_for(lambda:snapshot(s)['phase']=='PLAYING')
record('parent_recovers_rest_after_reboot',snapshot(s)['runtimeHold'] is None)
okay(parent_action(s,'endSession'));record('end_control_clears_session',snapshot(s)['phase']=='IDLE' and snapshot(s)['sessionId'] is None)
launch('com.chmu.byephone.testtarget.one');record('end_control_removes_overlay',not overlay());capture('emulator-ended')
adb(s,'shell','input','keyevent','3')
print('All emulator checks passed.',flush=True)
