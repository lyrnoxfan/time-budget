#!/usr/bin/env python3
"""Disposable emulator UI evidence; local-only, no server or production changes."""
import os, subprocess, time, xml.etree.ElementTree as E, re, pathlib, json
assert os.environ.get('ANDROID_SERIAL','').startswith('emulator-')
OUT=pathlib.Path('android-emulator-evidence/visual'); OUT.mkdir(parents=True,exist_ok=True)
def adb(*a): return subprocess.check_output(['adb',*a])
assert adb('shell','getprop','ro.kernel.qemu').strip()==b'1'
def nodes():
    adb('shell','uiautomator','dump','/sdcard/visual.xml')
    raw=adb('shell','cat','/sdcard/visual.xml'); return raw,list(E.fromstring(raw).iter('node'))
def find(text,exact=True):
    raw,ns=nodes()
    for n in ns:
        if n.get('text')==text or n.get('content-desc')==text or not exact and text in n.get('text',''):
            l,t,r,b=map(int,re.findall(r'\d+',n.get('bounds')))
            if r>l and b>t:return n
    return None
def seek(text,exact=True):
    for attempt in range(60):
        n=find(text,exact)
        if n is not None:return n
        # Short drags avoid skipping a whole text field on 320px AVDs.
        swipe(fraction=.18)
    capture('failure-missing-ui')
    _,ns=nodes();print('Visible texts:',[n.get('text') for n in ns if n.get('text')],flush=True)
    raise AssertionError('Missing UI: '+text)
def tap(n):
    x,y,r,b=map(int,re.findall(r'\d+',n.get('bounds')))
    adb('shell','input','tap',str((x+r)//2),str((y+b)//2))
def capture(name):
    raw,ns=nodes(); (OUT/(name+'.xml')).write_bytes(raw)
    (OUT/(name+'.png')).write_bytes(adb('exec-out','screencap','-p'))
    print('CAPTURE',name,flush=True)
def swipe(down=False,fraction=.50):
    # Physical screenshot size tracks wm overrides as well as the runner AVD.
    from struct import unpack
    png=adb('exec-out','screencap','-p');w,h=unpack('>II',png[16:24]);x=str(w//2)
    low,high=str(int(h*.76)),str(int(h*(.76-fraction)))
    adb('shell','input','swipe',x,high if down else low,x,low if down else high,'400')
def top():
    for _ in range(60):
        n=find('TIME BUDGET  /  本机')
        if n is not None:return
        swipe(True)
    raise AssertionError('Could not return to header')
def start(): adb('shell','am','start','-W','-n','dev.screentime/.MainActivity')
start(); top(); capture('01-permission-guidance')
tap(seek('本机限制')); seek('未启用本机限制');capture('02-local-controls')
# Save a real rule through the UI, not seeded preferences. It remains opt-in disabled.
field=seek('上限分钟数（仅定时可留空）');capture('02a-rule-entry');tap(field);adb('shell','input','text','60');adb('shell','input','keyevent','BACK')
tap(seek('保存本机规则'));seek('已添加本机规则')
raw=adb('shell','run-as','dev.screentime','cat','shared_prefs/local-controls.xml')
policy=next(n.text for n in E.fromstring(raw).findall('string') if n.get('name')=='policy')
assert any(r.get('pkg') is None and r.get('limitMinutes')==60 for r in json.loads(policy)['rules'])
top();seek('整个设备 · 每日 · 60 分钟');capture('02b-rule-saved-through-ui')
# Reveal the real form without granting or simulating a server binding.
top();tap(seek('收起本机限制'));tap(seek('网页绑定'));seek('服务器 HTTPS 地址');capture('03-pairing-form')
assert seek('同意并绑定').get('enabled')=='false'
capture('03b-pairing-consent-disabled')
top();tap(seek('收起网页绑定'))
adb('shell','cmd','appops','set','--user','0','dev.screentime','GET_USAGE_STATS','allow')
adb('shell','am','force-stop','dev.screentime');start();seek('设备活跃使用',False);capture('04-usage-granted')
# A narrow, large-text rendering check. Restore global test-device settings even on failure.
try:
    adb('shell','wm','size','1080x1920');adb('shell','wm','density','480')
    adb('shell','settings','put','system','font_scale','1.3')
    adb('shell','am','force-stop','dev.screentime');start();top();capture('05-narrow-large-text')
    tap(seek('本机限制'));seek('未启用本机限制');capture('06-narrow-controls')
finally:
    adb('shell','settings','put','system','font_scale','1.0');adb('shell','wm','size','reset');adb('shell','wm','density','reset')
    adb('shell','am','force-stop','dev.screentime');start()
print('PASS UI rule persistence, visual navigation and pairing consent guard; screenshots require human visual review',flush=True)
