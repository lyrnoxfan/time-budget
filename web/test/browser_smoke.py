"""Local HTTPS UI + actual Worker/D1 smoke; placeholder participants exist only in test D1."""
import os, sys, uuid
from datetime import datetime, timezone
from playwright.sync_api import sync_playwright, expect

base = os.environ.get('SMOKE_BASE','https://localhost:8787')
assert base.startswith(('https://localhost:', 'https://127.0.0.1:'))
with sync_playwright() as p:
    browser = p.chromium.launch(executable_path=os.getenv('CHROMIUM','/usr/bin/chromium'),args=['--no-sandbox'])
    ctx = browser.new_context(ignore_https_errors=True,viewport={'width':390,'height':844})
    page = ctx.new_page()
    errors=[]
    page.on('pageerror', lambda e: errors.append(str(e)))
    page.goto(base,wait_until='domcontentloaded')
    expect(page.get_by_role('heading',name='登录',exact=True)).to_be_visible(timeout=20000)
    assert page.evaluate('isSecureContext')
    page.get_by_text('注册新账号',exact=True).click()
    page.get_by_label('姓名').fill('回归测试')
    page.get_by_label('邮箱').fill(f'smoke-{uuid.uuid4().hex}@local.test')
    page.get_by_label('密码').fill('local-test-password-123')
    page.get_by_role('button',name='注册',exact=True).click()
    expect(page.get_by_text('还没有绑定设备。')).to_be_visible()
    page.get_by_role('button',name='生成绑定码').click()
    code=page.locator('code').inner_text()
    def call(path, data=None, token=None, method='POST'):
        headers={'Authorization':'Bearer '+token} if token else {}
        r=ctx.request.fetch(base+'/api/v1/'+path,method=method,data=data,headers=headers)
        assert r.ok, (path,r.status,r.text())
        return r.json()
    pair=call('devices/pair',dict(code=code,name='验收设备',model='HTTPS contract fixture',android='15'))
    did,token=pair['id'],pair['token']
    d='devices/'+did
    now=datetime.now(timezone.utc)
    call(d+'/heartbeat',dict(applied=0,usageAccess=True,accessibility=True,restriction='rules_ready',push=None,zone='UTC'),token)
    call(d+'/usage',dict(revision=1,snapshots=[dict(day=now.date().isoformat(),deviceMs=3600000,screenMs=3700000,coverageMs=3800000,hours=[3600000]+[0]*23,apps=[dict(pkg='example.app',label='回归样本应用',ms=3600000,entries=4)])]),token)
    page.reload(wait_until='domcontentloaded')
    expect(page.get_by_text('回归样本应用',exact=False)).to_be_visible()
    expect(page.locator('canvas').first).to_be_visible()
    assert page.evaluate('document.documentElement.scrollWidth === innerWidth')
    print('390px: registration, pairing, dashboard, real D1 data and ECharts checked')
    if len(sys.argv)>1: page.screenshot(path=sys.argv[1],full_page=True)
    # Two device credentials in one account remain distinct in the actual UI.
    code2=call('devices/pair-code',{})['code']
    second=call('devices/pair',dict(code=code2,name='第二台验收设备',model='HTTPS contract fixture 2',android='10'))
    d2='devices/'+second['id']
    call(d2+'/usage',dict(revision=1,snapshots=[dict(day=now.date().isoformat(),deviceMs=600000,screenMs=600000,coverageMs=600000,hours=[600000]+[0]*23,apps=[dict(pkg='example.second',label='第二台样本应用',ms=600000,entries=1)])]),second['token'])
    page.reload(wait_until='domcontentloaded')
    selector=page.get_by_label('管理设备')
    expect(selector.locator('option')).to_have_count(2)
    selector.select_option(second['id'])
    expect(page.get_by_text('第二台样本应用',exact=False)).to_be_visible()
    expect(page.get_by_text('回归样本应用',exact=False)).to_have_count(0)
    selector.select_option(did)
    expect(page.get_by_text('回归样本应用',exact=False)).to_be_visible()
    expect(page.get_by_text('第二台样本应用',exact=False)).to_have_count(0)
    print('Two contract-device tokens: device selection renders only the selected device usage')
    page.get_by_role('button',name='时间规则',exact=True).click()
    expect(page.get_by_role('heading',name='时间规则 v0')).to_be_visible()
    page.get_by_label('上限（分钟）').fill('120')
    page.get_by_role('button',name='加入草稿').click()
    page.get_by_role('button',name='保存并同步').click()
    expect(page.get_by_text('规则已保存；手机同步后才会应用。')).to_be_visible()
    assert call(d+'/policy',None,token,'GET')['version']==1
    page.get_by_role('button',name='指令和日志').click()
    page.get_by_role('button',name='增加 15 分钟',exact=True).click()
    expect(page.get_by_text('待发送',exact=True)).to_be_visible()
    command=call(d+'/commands',None,token,'GET')[0]['id']
    call(f'commands/{command}/ack',dict(status='delivered'),token)
    call(f'commands/{command}/ack',dict(status='executed',result='仅测试中模拟设备回执'),token)
    expect(page.get_by_text('已执行',exact=True)).to_be_visible(timeout=25000)
    page.set_viewport_size({'width':1280,'height':840})
    assert page.evaluate('document.documentElement.scrollWidth === innerWidth')
    assert not errors, errors
    print('1280px: versioned rule, queued command, contract-device ACK and command status checked')

    if os.getenv('SMOKE_DESKTOP_OUTPUT'): page.screenshot(path=os.environ['SMOKE_DESKTOP_OUTPUT'],full_page=True)
