#!/usr/bin/env python3
"""Actual signed NShield host and prior public release, official hash-pinned shell Shizuku.
Only the disposable CI emulator is touched; no network setting permission is granted."""
import json,os,re,subprocess,sys,time,xml.etree.ElementTree as ET
from pathlib import Path
host,fixture,shizuku=sys.argv[1:]
meta=json.load(open(fixture));pkg='dev.n2k02.nshield';manager='moe.shizuku.privileged.api'
toggle='Automatic installation (Shizuku)'
def adb(*args,timeout=90):
    return subprocess.check_output(['adb',*args],text=True,stderr=subprocess.STDOUT,timeout=timeout).strip()
def wait(action,seconds=90,why='condition'):
    end=time.monotonic()+seconds
    while time.monotonic()<end:
        value=action()
        if isinstance(value,ET.Element) or value:return value
        time.sleep(2)
    raise AssertionError('Bounded signed host wait failed: '+why)
def exact_package_version(raw):
    m=re.search(r'(?m)^package:'+re.escape(pkg)+r'\s+versionCode:(\d+)(?:\s|$)',raw)
    return int(m.group(1)) if m else None
# Android package filtering is substring-based; the separately installed native
# probe must never satisfy the host APK version gate.
assert exact_package_version("package:"+pkg+".probe versionCode:1\npackage:"+pkg+" versionCode:42")==42
assert exact_package_version("package:"+pkg+".probe versionCode:1") is None
def version():
    return exact_package_version(adb('shell','pm','list','packages','--show-versioncode',pkg))
def nodes():
    try:
        raw=adb('shell','uiautomator','dump','/sdcard/nshield-auto.xml')
        return list(ET.fromstring(adb('shell','cat','/sdcard/nshield-auto.xml')).iter('node'))
    except (subprocess.CalledProcessError,subprocess.TimeoutExpired,ET.ParseError):return []
def find(label,package=pkg):
    candidates=[n for n in nodes() if n.get('package')==package]
    exact=next((n for n in candidates if label in (n.get('text'),n.get('content-desc'))),None)
    if exact is not None:return exact
    return next((n for n in candidates if any(label in n.get(k,'') for k in ('text','content-desc'))),None)
def tap(n):
    x1,y1,x2,y2=map(int,re.findall(r'\d+',n.get('bounds','')))
    assert x2>x1 and y2>y1
    adb('shell','input','tap',str((x1+x2)//2),str((y1+y2)//2));time.sleep(1)
def click(label):
    size=re.findall(r'(\d+)x(\d+)',adb('shell','wm','size'))[-1];w,h=map(int,size)
    for _ in range(8):
        n=find(label)
        if n is not None:tap(n);return
        adb('shell','input','swipe',str(w//2),str(int(h*.78)),str(w//2),str(int(h*.35)),'400')
        time.sleep(1)
    raise AssertionError('Missing action '+label)
def power_state(allow_legacy=False):
    matches=[n for n in nodes() if n.get('package')==pkg and n.get('checkable')=='true' and
        'Accelerator power' in (n.get('text'),n.get('content-desc'))]
    if len(matches)==1:return matches[0].get('checked')=='true'
    # The previous public APK is the real update payload. Earlier versions
    # expressed the persisted desired state using a labelled action button.
    if allow_legacy:
        if find('ON • Turn off') is not None:return True
        if find('OFF • Turn on') is not None:return False
    return None
def launch(allow_legacy=False):
    adb('shell','am','start','-W','-n',pkg+'/.MainActivity')
    wait(lambda:find('Home') is not None or power_state(allow_legacy) is not None)
    if power_state(allow_legacy) is None:click('Home')
    wait(lambda:power_state(allow_legacy) is not None)
def turn_on():
    assert power_state() is False
    matches=[n for n in nodes() if n.get('package')==pkg and n.get('checkable')=='true' and
        'Accelerator power' in (n.get('text'),n.get('content-desc'))]
    assert len(matches)==1 and matches[0].get('enabled')=='true'
    tap(matches[0]);wait(lambda:power_state() is True)
def open_updates():
    click('Settings');click('Updates')
    # App-owned header is present even while the remote metadata panel is
    # checking/failed/offscreen. Actual offer + install assertions follow.
    wait(lambda:find('Automatic updates require restored, safely idle routing') is not None,
        why='actual NShield Updates page')
def allow_shizuku():
    end=time.monotonic()+45
    while time.monotonic()<end:
        opts=nodes()
        grant=next((n for n in opts if n.get('package')==manager and n.get('text','').strip().lower() in ('allow all the time','allow')),None)
        if grant is not None:tap(grant);return
        if any(n.get('package')==pkg and toggle in n.get('text','') and n.get('checked')=='true' for n in opts):return
        if version()==meta['targetCode']:return
        time.sleep(1)
def enable_default_off():
    # Scroll until the real shared toggle is exported; assert fresh default OFF.
    size=re.findall(r'(\d+)x(\d+)',adb('shell','wm','size'))[-1];w,h=map(int,size)
    for attempt in range(24):
        snapshot=nodes()
        n=next((n for n in snapshot if n.get('package')==pkg and toggle in n.get('text','') and
            n.get('checkable')=='true' and n.get('checked')=='false'),None)
        if n is not None:tap(n);allow_shizuku();return
        # Page may enter before the sticky official binder callback arrives.
        # Alternate bounded swipes back to the top, never enable a different row.
        start,end=(.35,.78) if attempt%6==5 else (.78,.35)
        adb('shell','input','swipe',str(w//2),str(int(h*start)),str(w//2),str(int(h*end)),'400')
        time.sleep(2)
    raise AssertionError('Default-off shared auto-install toggle not observed')
def no_route():
    assert adb('shell','settings','get','secure','mobile_data_preferred_uids')==before
    assert 'NativeRoutingService' not in adb('shell','dumpsys','activity','services',pkg)
def record_failure(kind,exc,tb):
    try:
        directory=Path(os.environ.get('RUNNER_TEMP','/tmp'))/'nshield-ui-screenshots'
        directory.mkdir(exist_ok=True)
        screen=directory/'auto-fixture-failure.png'
        screen.write_bytes(subprocess.check_output(['adb','exec-out','screencap','-p'],timeout=30))
        snapshot=nodes()
        ui=[(n.get('package'),n.get('text'),n.get('content-desc'),n.get('checked')) for n in snapshot if n.get('text') or n.get('content-desc')]
        (directory/'auto-fixture-failure-ui.json').write_text(json.dumps(ui,ensure_ascii=False,indent=2))
        print("Synthetic fixture visible accessibility labels:",ui,flush=True)
        print("Synthetic fixture version:",version(),"expected",meta,flush=True)
        (directory/'auto-fixture-runtime.txt').write_text(adb('logcat','-b','crash','-d')[-12000:])
    except Exception as capture:print("Fixture diagnostics unavailable:",type(capture).__name__)
    sys.__excepthook__(kind,exc,tb)
sys.excepthook=record_failure
assert adb('shell','id','-u')=='2000'
before=adb('shell','settings','get','secure','mobile_data_preferred_uids')
# Reuse same verified signed test probe from the prior native smoke.
adb('uninstall',pkg);adb('install','-r',host,timeout=180)
assert version()==meta['fixtureCode'],('Actual host package version mismatch',version(),meta['fixtureCode'])
adb('install','-r',shizuku,timeout=180)
location=adb('shell','pm','path',manager).splitlines()[0].removeprefix('package:')
assert re.fullmatch(r'/data/app/[A-Za-z0-9_./=~+-]+/base\.apk',location)
d=adb('shell','dumpsys','package',manager)
native=re.search(r'(?m)^\s*(?:nativeLibraryDir|legacyNativeLibraryDir)=([^\s]+)',d)
assert native
starter=native.group(1)
if not starter.endswith('/x86_64'):starter+='/x86_64'
starter+='/libshizuku.so'
assert re.fullmatch(r'/data/app/[A-Za-z0-9_./=~+-]+/lib/x86_64/libshizuku\.so',starter)
adb('shell','am','start','-W','-n',manager+'/moe.shizuku.manager.MainActivity')
adb('shell',starter,'--apk='+location,timeout=40)
# Actual prominent authorization action; use only the normal Shizuku consent dialog,
# never grant WRITE_SECURE_SETTINGS or touch third-party routing in this fixture.
launch();click('Settings');click('Shizuku')
button=wait(lambda:find('Authorize Shizuku'),why='primary Shizuku authorization button')
assert button.get('enabled')=='true'
directory=Path(os.environ.get('RUNNER_TEMP','/tmp'))/'nshield-ui-screenshots';directory.mkdir(exist_ok=True)
(directory/'shizuku-authorize.png').write_bytes(subprocess.check_output(['adb','exec-out','screencap','-p'],timeout=30))
tap(button);allow_shizuku()
wait(lambda:find('Grant access to save and restore system network preferences') is not None or
            find('All required permissions are granted') is not None,why='actual shell consent applied')
print('NSHIELD_PRIMARY_SHIZUKU_AUTHORIZATION_OK',flush=True)
# Unknown usage evidence, even while OFF, must not install. No existing call or route is manipulated.
open_updates();enable_default_off()
wait(lambda:find('An active session is using this app'),seconds=180,why='actual blocked update notice')
assert version()==meta['fixtureCode'],('Blocked host changed unexpectedly',version(),meta['fixtureCode']);no_route()
print('NSHIELD_AUTO_UNKNOWN_MANUAL_ONLY_OK',flush=True)
# Fresh synthetic host state (never user data). Explicit Shizuku consent remains normal UI.
adb('shell','pm','clear',pkg)
# CI-only Usage Access fixture. No secure-setting/network privilege is granted.
adb('shell','appops','set',pkg,'GET_USAGE_STATS','allow')
launch();turn_on()
click('Settings');click('Shizuku')
# Open actual permission action only if initial shell permission was lost on pm clear.
if find('Authorize Shizuku') is not None:
    click('Authorize Shizuku');allow_shizuku()
# Return Home and let recent foreground evidence settle. No permission or traffic data fabricated.
adb('shell','am','force-stop',pkg);launch()
# The production foreground tracker deliberately protects recent eligible apps for 10 minutes.
# Recheck the actual signed host guard, bounded to 12 minutes on this disposable emulator.
end=time.monotonic()+720
while True:
    out=adb('shell','am','instrument','-w','-e','guard','true','dev.n2k02.nshield.probe/.NativeProbe',timeout=90)
    if 'NSHIELD_HOST_IDLE_LEASE_PASSED' in out:
        print('NSHIELD_HOST_IDLE_LEASE_PASSED',flush=True);break
    if time.monotonic()>=end:raise AssertionError('Could not prove safe real host idle: '+out[-600:])
    launch();time.sleep(30)
launch();wait(lambda:power_state() is True);open_updates();enable_default_off()
wait(lambda:version()==meta['targetCode'],seconds=300,why='actual newer signed package install')
launch(allow_legacy=True);wait(lambda:power_state(True) is True);no_route()
print('NSHIELD_REAL_SIGNED_AUTO_UPDATE_ON_PERSISTED_OK',flush=True)
