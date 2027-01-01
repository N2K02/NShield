#!/usr/bin/env python3
"""Actual signed APK; synthetic no-Shizuku lifecycle only, no permission or routing writes."""
import re,subprocess,sys,time,xml.etree.ElementTree as ET
from pathlib import Path
apk,probe=sys.argv[1:]
PKG='dev.n2k02.nshield'
def adb(*args,check=True):
    return subprocess.run(['adb',*args],check=check,capture_output=True,text=True,timeout=120).stdout.strip()
def shell(cmd):return adb('shell',cmd)
def launch():
    shell(f'am start -W -n {PKG}/.MainActivity')
    time.sleep(4)
def nodes():
    shell('rm -f /sdcard/nshield-ui.xml; uiautomator dump /sdcard/nshield-ui.xml')
    raw=shell('cat /sdcard/nshield-ui.xml')
    return list(ET.fromstring(raw[raw.index('<?xml'):]).iter('node'))
def target(label):
    for _ in range(12):
        try:
            match=[n for n in nodes() if n.get('package')==PKG and label in (n.get('text'),n.get('content-desc'))]
            if match:
                coords=list(map(int,re.findall(r'\d+',match[-1].get('bounds'))))
                return (coords[0]+coords[2])//2,(coords[1]+coords[3])//2
        except (ValueError,ET.ParseError,subprocess.CalledProcessError):pass
        time.sleep(1)
    raise AssertionError('Missing UI control '+label)
def tap(label):
    x,y=target(label);shell(f'input tap {x} {y}');time.sleep(2)
def healthy():
    assert shell('pidof '+PKG), 'App process not running'
    assert PKG not in adb('logcat','-b','crash','-d'), 'App crash'
    assert 'NativeRoutingService' not in shell('dumpsys activity services '+PKG), 'Service must not start without authorized Shizuku'
adb('install','-g',apk)
adb('install','-g',probe)
out=adb('shell','am instrument -w dev.n2k02.nshield.probe/.NativeProbe');print(out)
assert 'NSHIELD_NATIVE_ASSERTIONS_PASSED' in out
before=shell('settings get secure mobile_data_preferred_uids')
adb('logcat','-c');launch();target('OFF • Turn on');healthy()
tap('OFF • Turn on');target('ON • Turn off');healthy()
# Own-package replacement and process restart preserve enabled intent, but don't bypass missing privileges.
adb('install','-r',apk);launch();target('ON • Turn off');healthy()
shell(f'am force-stop {PKG}');launch();target('ON • Turn off');healthy()
tap('ON • Turn off');target('OFF • Turn on');healthy()
shell(f'am force-stop {PKG}');launch();target('OFF • Turn on');healthy()
assert shell('settings get secure mobile_data_preferred_uids')==before,'Unexpected route write'
print('SIGNED_RUNTIME_PERSISTENCE_PASSED: native, ON replacement/restart, OFF restart, no service/route write')

# Actual signed UI; both platform seeds must change control colors while dark
# page/group surfaces remain charcoal. Test settings at larger font, not a mock.
import os,json
from collections import Counter
from PIL import Image
out=Path(os.environ['RUNNER_TEMP'])/'nshield-ui-screenshots';out.mkdir(exist_ok=True)
palette=shell('settings get secure theme_customization_overlay_packages')
font=shell('settings get system font_scale')
def image(label):
    data=subprocess.check_output(['adb','exec-out','screencap','-p'],timeout=30)
    p=out/(label+'.png');p.write_bytes(data)
    assert len(data)>10000
    return Image.open(p).convert('RGB')
def fill_color(label,shot):
    matches=[n for n in nodes() if n.get('package')==PKG and label in (n.get('text'),n.get('content-desc'))]
    assert matches,label
    bounds=tuple(map(int,re.findall(r'\d+',matches[-1].get('bounds'))))
    assert bounds[2]>bounds[0] and bounds[3]>bounds[1]
    return Counter(shot.crop(bounds).getdata()).most_common(1)[0][0]
def apply_seed(value):
    p=json.dumps({'android.theme.customization.system_palette':value,'android.theme.customization.theme_style':'TONAL_SPOT'},separators=(',',':'))
    shell("settings put secure theme_customization_overlay_packages '"+p+"'")
def palette_frame(mode,seed,previous=None):
    shell('cmd uimode night '+('yes' if mode=='dark' else 'no'));apply_seed(seed)
    # Actual live theme changes may recreate the Activity. Wait for selected role to update.
    for _ in range(20):
        launch()
        target('OFF • Turn on')
        shot=image(mode+'-'+seed)
        c=fill_color('OFF • Turn on',shot)
        if c!=previous:
            if mode=='dark':
                count=Counter(shot.getdata())
                assert count[(16,16,16)]>shot.width*shot.height*.07,'Missing neutral dark root'
                assert sum(count[v] for v in [(28,28,28),(32,32,32),(37,37,37)])>shot.width*shot.height*.04,'Missing neutral cards'
            return c
        time.sleep(2)
    raise AssertionError('System role did not update')
try:
    a=palette_frame('dark','006E3C')
    b=palette_frame('dark','B3261E',a)
    assert a!=b
    a=palette_frame('light','006E3C')
    b=palette_frame('light','B3261E',a)
    assert a!=b
    shell('cmd uimode night yes');shell('settings put system font_scale 1.5')
    launch();tap('Settings');target('App connections');target('Shizuku');image('dark-large-settings')
    print('NSHIELD_SIGNED_SYSTEM_PALETTES_LARGE_SETTINGS_OK',flush=True)
finally:
    if palette=='null':shell('settings delete secure theme_customization_overlay_packages')
    else:shell("settings put secure theme_customization_overlay_packages '"+palette+"'")
    if font=='null':shell('settings delete system font_scale')
    else:shell('settings put system font_scale '+font)
    shell('cmd uimode night no')
