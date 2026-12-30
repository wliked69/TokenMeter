"""Target only the isolated API-34 AVD created by start-emulator.ps1."""
from pathlib import Path
import os, sys, time, subprocess, re, xml.etree.ElementTree as ET
sys.stdout.reconfigure(encoding="utf-8")
sys.stderr.reconfigure(encoding="utf-8")

HERE = Path(__file__).parent.resolve()
OUT = HERE / 'output'
OUT.mkdir(exist_ok=True)
ADB = Path(os.environ['USERPROFILE']) / 'AppData/Local/Android/Sdk/platform-tools/adb.exe'
APK = HERE.parent / 'app/build/outputs/apk/release/TokenMeter-Android.apk'
PKG = 'dev.tokenmeter.app'
VERSION = '1.1.1'
SERIAL = 'emulator-5564'

def adb(*args, binary=False, timeout=60):
    prefix = [str(ADB), '-P', '5047', '-s', SERIAL]
    for attempt in range(4):
        p = subprocess.run(prefix + list(map(str, args)), stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)
        if not p.returncode or not any(e in p.stderr for e in [b'not found',b'device offline',b'no devices/emulators found',b'daemon not running']):
            break
        time.sleep(1)
        subprocess.run(prefix+['wait-for-device'],timeout=30,stdout=subprocess.PIPE,stderr=subprocess.PIPE)
    valid_dump = args[:2] == ('exec-out','uiautomator') and b'</hierarchy>' in p.stdout
    if p.returncode and not valid_dump:
        raise RuntimeError(f'{args[:3]}: {p.stderr.decode("utf-8","replace")} {p.stdout[:160]!r}')
    return p.stdout if binary else p.stdout.decode('utf-8','replace').strip()

def shell(*args):
    return adb('shell', *args)

def verify():
    name = adb('emu','avd','name').splitlines()[0].strip()
    assert name == 'TokenMeter14', name
    for _ in range(4):
        try:
            if shell('getprop','sys.boot_completed') == '1': break
        except (RuntimeError,subprocess.TimeoutExpired):
            pass
        time.sleep(1)
    else: raise AssertionError('AVD still starting')
    print(name, 'Android', shell('getprop','ro.build.version.release'), shell('wm','size'), flush=True)

def start(install=False):
    if install:
        print(adb('install','-r',APK,timeout=90), flush=True)
    shell('input','keyevent','KEYCODE_WAKEUP')
    shell('wm','dismiss-keyguard')
    print(shell('am','start','-S','-W','-n',PKG+'/.MainActivity'), flush=True)
    time.sleep(2.3)
    if not shell('pidof',PKG):
        raise RuntimeError('App failed to launch')

def snap(name, delay=.35):
    if delay: time.sleep(delay)
    png = adb('exec-out','screencap','-p',binary=True)
    assert png.startswith(b'\x89PNG')
    (OUT / (name+'.png')).write_bytes(png)
    print('screenshot',name,len(png),flush=True)

def dump(name=None):
    for _ in range(3):
        try: raw=adb('exec-out','uiautomator','dump','/dev/tty',timeout=30)
        except (RuntimeError,subprocess.TimeoutExpired):
            time.sleep(.45)
            continue
        if '<hierarchy' in raw and '</hierarchy>' in raw:
            xml=raw[raw.index('<hierarchy'):raw.index('</hierarchy>')+len('</hierarchy>')]
            if name: (OUT/(name+'.xml')).write_text(xml,encoding='utf-8')
            return list(ET.fromstring(xml).iter('node'))
        time.sleep(.35)
    raise AssertionError("Could not read Android test UI")

def tap(x,y,wait=.45):
    shell('input','tap',int(x),int(y))
    time.sleep(wait)

def key(k,wait=.32):
    shell('input','keyevent',k)
    time.sleep(wait)

def swipe(x,y,x1,y1,duration=330,wait=.65):
    shell('input','swipe',x,y,x1,y1,duration)
    time.sleep(wait)

def find(text,nodes=None):
    if nodes is None: nodes=dump()
    return next((e for e in nodes if text in (e.get('text'),e.get('content-desc'))),None)

def hit(text,nodes=None,wait=.5):
    if nodes is None: nodes=dump()
    e=find(text,nodes)
    assert e is not None, (text, [i.get('text') for i in nodes if i.get('text')])
    x,y,x2,y2=map(int,re.findall(r'\d+',e.get('bounds')))
    tap((x+x2)//2,(y+y2)//2,wait)

def info(nodes):
    for n in nodes:
        text=n.get('text') or n.get('content-desc') or ''
        if n.get('password')=='true': text='[masked]'
        if text or n.get('class').endswith('EditText'):
            print(n.get('class').split('.')[-1],n.get('bounds'),text[:105])

if __name__ == '__main__':
    verify()
    if sys.argv[1]=='start':
        start(True)
        snap('start')
        info(dump('start'))
    elif sys.argv[1]=='inspect':
        snap('inspect')
        info(dump('inspect'))
