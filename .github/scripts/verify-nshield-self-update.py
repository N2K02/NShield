#!/usr/bin/env python3
"""Actual signed NShield host and prior public release, official hash-pinned shell Shizuku.
Only the disposable CI emulator is touched; no network setting permission is granted."""
import json,re,subprocess,sys,time,xml.etree.ElementTree as ET
from pathlib import Path
host,fixture,shizuku=sys.argv[1:]
meta=json.load(open(fixture));pkg='dev.n2k02.nshield';manager='moe.shizuku.privileged.api'
toggle='Automatic installation (Shizuku)'
def adb(*args,timeout=90):
    return subprocess.check_output(['adb',*args],text=True,stderr=subprocess.STDOUT,timeout=timeout).strip()
def wait(action,seconds=90):
    end=time.monotonic()+seconds
    while time.monotonic()<end:
        value=action()
        if isinstance(value,ET.Element) or value:return value
        time.sleep(2)
    raise AssertionError('Bounded signed host wait failed')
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
def launch():
    adb('shell','am','start','-W','-n',pkg+'/.MainActivity')
    wait(lambda:any(find(x) is not None for x in ('Home','OFF • Turn on','ON • Turn off')))
    if find('OFF • Turn on') is None and find('ON • Turn off') is None:click('Home')
    wait(lambda:any(find(x) is not None for x in ('OFF • Turn on','ON • Turn off')))
def open_updates():
    click('Settings');click('Updates');wait(lambda:find('Check for updates') is not None or find('Update available') is not None)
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
    for _ in range(8):
        snapshot=nodes()
        n=next((n for n in snapshot if n.get('package')==pkg and toggle in n.get('text','') and
            n.get('checkable')=='true' and n.get('checked')=='false'),None)
        if n is not None:tap(n);allow_shizuku();return
        adb('shell','input','swipe',str(w//2),str(int(h*.78)),str(w//2),str(int(h*.35)),'400')
        time.sleep(1)
    raise AssertionError('Default-off shared auto-install toggle not observed')
def no_route():
    assert adb('shell','settings','get','secure','mobile_data_preferred_uids')==before
    assert 'NativeRoutingService' not in adb('shell','dumpsys','activity','services',pkg)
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
# Unknown usage evidence, even while OFF, must not install. No existing call or route is manipulated.
launch();open_updates();enable_default_off()
wait(lambda:find('An active session is using this app'),seconds=180)
assert version()==meta['fixtureCode'],('Blocked host changed unexpectedly',version(),meta['fixtureCode']);no_route()
print('NSHIELD_AUTO_UNKNOWN_MANUAL_ONLY_OK',flush=True)
# Fresh synthetic host state (never user data). Explicit Shizuku consent remains normal UI.
adb('shell','pm','clear',pkg)
# CI-only Usage Access fixture. No secure-setting/network privilege is granted.
adb('shell','appops','set',pkg,'GET_USAGE_STATS','allow')
launch();click('OFF • Turn on');wait(lambda:find('ON • Turn off'))
click('Settings');click('Shizuku')
# Open actual permission action only if initial shell permission was lost on pm clear.
if find('Grant Shizuku access') is not None:
    click('Grant Shizuku access');allow_shizuku()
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
launch();wait(lambda:find('ON • Turn off'));open_updates();enable_default_off()
wait(lambda:version()==meta['targetCode'],seconds=300)
launch();wait(lambda:find('ON • Turn off'));no_route()
print('NSHIELD_REAL_SIGNED_AUTO_UPDATE_ON_PERSISTED_OK',flush=True)
