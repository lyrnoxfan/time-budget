import datetime, json, os, re, ssl, subprocess, sys, time, urllib.error, urllib.request, uuid
from pathlib import Path

pkg = 'dev.screentime'
fixture = 'dev.screentime.quotafixture'

def adb(*args):
    # Do not echo adb args on failure; instrumentation inputs include disposable pairing codes.
    result = subprocess.run(['adb', *args], capture_output=True, text=True, timeout=85)
    if result.returncode:
        raise RuntimeError(f'adb command {args[0]} failed ({result.returncode})')
    return result.stdout.strip()

assert os.environ.get('CI') == 'true' and os.environ.get('GITHUB_ACTIONS') == 'true'
assert re.fullmatch(r'emulator-\d+', os.environ.get('ANDROID_SERIAL', ''))
assert adb('shell','getprop','ro.kernel.qemu') == '1'
lab = Path(sys.argv[1])
context = ssl.create_default_context(cafile=str(lab/'ca.pem'))
base = 'https://127.0.0.1:9443/api/v1/'

def api(path, method='GET', body=None, cookie=None, status=200):
    headers = {'Content-Type': 'application/json'}
    if cookie:
        headers['Cookie'] = cookie
    r = urllib.request.Request(base+path, json.dumps(body).encode() if body is not None else None, headers, method=method)
    try:
        response = urllib.request.urlopen(r, context=context, timeout=8)
    except urllib.error.HTTPError as err:
        response = err
    with response:
        assert response.status == status, (path, method, response.status, status)
        return json.load(response), response.headers.get('Set-Cookie','').split(';',1)[0]

def probe(phase, code=None):
    adb('shell','run-as',pkg,'rm','-f','files/ci-result.json')
    args = ['shell','am','broadcast','-n',f'{pkg}/.RestSyncProbe','--es','phase',phase]
    if code:
        args += ['--es','code',code]
    adb(*args)
    for _ in range(60):
        read = subprocess.run(['adb','shell','run-as',pkg,'cat','files/ci-result.json'],capture_output=True,text=True,timeout=10)
        if read.returncode == 0:
            result=json.loads(read.stdout)
            break
        time.sleep(1)
    else:
        raise AssertionError('CI sync receiver timed out')
    assert result.get('probe') == 'ok', (phase,result)
    return result

for i in range(30):
    try:
        api('auth/me', status=401)
        break
    except (urllib.error.URLError, TimeoutError):
        if i==29: raise
        time.sleep(1)

def register(name):
    _, cookie=api('auth/register','POST',{'email':f'{name}@test.example','name':name,'password':uuid.uuid4().hex},status=201)
    assert cookie
    return cookie

alice,bob=register('emulator-owner'),register('emulator-unrelated')
assert 'Success' in adb('install','-r',str(lab/'android/app/build/outputs/apk/debug/app-debug.apk'))
adb('reverse','tcp:9443','tcp:9443')
try:
    code,_=api('devices/pair-code','POST',cookie=alice,status=201)
    probe('pair',code['code'])
    devices,_=api('devices',cookie=alice)
    assert len(devices)==1 and devices[0]['name']==f"Android API {adb('shell','getprop','ro.build.version.sdk')} REST emulator"
    d='devices/'+devices[0]['id']
    assert api('devices',cookie=bob)[0]==[]
    api(d+'/policy',cookie=bob,status=404)
    print('PASS Android TLS pairing through real one-time code; unrelated account denied',flush=True)
    # Access is enabled only on the disposable emulator and can be revoked normally.
    for op in [('cmd','appops','set','--user','0',pkg,'GET_USAGE_STATS','allow'),
               ('settings','put','secure','enabled_accessibility_services',pkg+'/.LimitService'),
               ('settings','put','secure','accessibility_enabled','1')]:
        adb('shell',*op)
    adb('shell','am','start','-W','-n',pkg+'/.MainActivity')
    for attempt in range(15):
        dump = adb('shell','dumpsys','accessibility')
        bound = next((l for l in dump.splitlines() if l.strip().startswith('Bound services:{')), '')
        if 'Service[label=时光预算限制服务,' in bound:
            break
        time.sleep(1)
    else:
        raise AssertionError('Android LimitService did not bind before a remote command could be tested')
    print('PASS Android LimitService bound before testing remote commands',flush=True)
    assert api(d+'/policy','PUT',{'baseVersion':0,'policy':{'rules':[{'id':str(uuid.uuid4()),'pkg':fixture,'period':'DAY','limitMinutes':180,'enabled':True}],'whitelist':[]}},alice)[0]=={'version':1}
    assert probe('sync')['policyVersion']=='1'
    assert api(d,cookie=alice)[0]['applied']==1
    print('PASS Android fetched and persisted policy v1; device heartbeat reported it',flush=True)
    for kind, want in [('stop','true'),('resume','false')]:
        entry,_=api(d+'/commands','POST',{'requestId':str(uuid.uuid4()),'kind':kind},alice,202)
        assert entry['status']=='pending'
        observed=probe('sync')
        history=api(d+'/commands',cookie=alice)[0]
        result=next(row for row in history if row['id']==entry['id'])
        assert result['status']=='executed' and result['result'] and observed['localStop']==want, (kind, result['status'], result['result'], observed)
        adb('shell','am','start','-W','-n',fixture+'/.FixtureActivity')
        for _ in range(12):
            windows=adb('shell','dumpsys','window','windows')
            blocks=re.split(r'\n\s*Window #\d+ ',windows)
            overlay=any(pkg in b and re.search(r'(?:ACCESSIBILITY_OVERLAY|\bty=2032\b)', b) and 'mHasSurface=true' in b for b in blocks[1:])
            if overlay == (kind=='stop'):
                break
            time.sleep(1)
        if overlay != (kind=='stop'):
            print(windows, flush=True)
            print(adb('logcat','-d','-b','crash'), flush=True)
        assert overlay == (kind=='stop'), (kind,'foreground overlay did not match remote state')
        print(f'PASS {kind}: API pending -> Android persisted state -> Android executed acknowledgement -> foreground overlay matched',flush=True)
    day0=datetime.date.today()-datetime.timedelta(days=1)
    day1=datetime.date.today()+datetime.timedelta(days=1)
    usage=api(d+f'/usage?from={day0}&to={day1}',cookie=alice)[0]
    measured=sum(row['ms'] for row in usage['apps'] if row['pkg']==fixture)
    assert measured>=60_000, ('fixture usage uploaded ms',measured)
    print(f'PASS real emulator foreground usage reached D1: {measured} ms',flush=True)
finally:
    adb('reverse','--remove','tcp:9443')
