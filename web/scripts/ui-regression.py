# uv run --no-project --with playwright==1.56.0 scripts/ui-regression.py
# Requires backend/test/web-ui-server.mjs, temporary TLS cert, built web/dist.
import json, datetime, pathlib, uuid
from playwright.sync_api import sync_playwright, expect
out=pathlib.Path('/tmp/tb-web-evidence');out.mkdir(exist_ok=True)
with sync_playwright() as p:
 browser=p.chromium.launch(executable_path='/usr/bin/chromium',args=['--no-sandbox'])
 context=browser.new_context(ignore_https_errors=True,viewport={'width':1440,'height':1000},timezone_id='Asia/Shanghai')
 page=context.new_page();errors=[];page.on('pageerror',lambda e:errors.append(str(e)))
 base='https://127.0.0.1:9444';page.goto(base);page.get_by_role('button',name='注册新账号').click()
 page.get_by_label('姓名',exact=True).fill('界面验收（隔离测试）')
 page.get_by_label('邮箱',exact=True).fill('visual-'+uuid.uuid4().hex+'@test.example')
 page.get_by_label('密码',exact=True).fill('local-test-password-2026')
 page.get_by_role('button',name='注册',exact=True).click();page.get_by_role('button',name='生成绑定码').click()
 code=page.locator('code');expect(code).to_be_visible()
 r=context.request.post(base+'/api/v1/devices/pair',data={'code':code.inner_text(),'name':'隔离测试手机','model':'Emulated device','android':'15'});assert r.status==201
 phone=r.json();headers={'Authorization':'Bearer '+phone['token']};route=base+'/api/v1/devices/'+phone['id']
 def send(path,body):
  r=context.request.post(route+path,data=body,headers=headers);assert r.ok,(path,r.status,r.text());return r.json()
 send('/heartbeat',{'applied':0,'usageAccess':True,'accessibility':True,'restriction':'rules_ready','push':None,'zone':'Asia/Shanghai'})
 apps=[{'pkg':'dev.test.reader','label':'阅读（测试应用）'},{'pkg':'dev.test.video','label':'视频（测试应用）'}];send('/apps',{'apps':apps})
 today=datetime.datetime.now(datetime.timezone(datetime.timedelta(hours=8))).date()
 snapshots=[]
 for i in range(7):
  ms=(45+i*7)*60000;snapshots.append({'day':str(today-datetime.timedelta(days=i)),'deviceMs':ms,'screenMs':ms+600000,'coverageMs':ms+900000,'hours':[ms]+[0]*23,'apps':[dict(apps[0],ms=ms,entries=3+i)]})
 send('/usage',{'revision':1,'snapshots':snapshots});page.reload();expect(page.get_by_role('heading',name='用量概览')).to_be_visible();expect(page.locator('.metric').first).to_contain_text('0 小时 45 分')
 page.screenshot(path=str(out/'desktop-usage.png'),full_page=True)
 page.get_by_role('button',name='时间规则',exact=True).click();page.get_by_label('上限（分钟）',exact=True).fill('60');page.get_by_role('button',name='加入草稿').click();page.get_by_role('button',name='保存并同步',exact=True).click();expect(page.get_by_role('status')).to_contain_text('规则已保存')
 page.reload();page.get_by_role('button',name='时间规则',exact=True).click();expect(page.locator('.rule')).to_contain_text('60 分钟');page.screenshot(path=str(out/'desktop-rules.png'),full_page=True)
 page.get_by_role('button',name='指令和日志').click();page.get_by_role('button',name='重新同步',exact=True).click();expect(page.get_by_role('status')).to_contain_text('指令已加入队列');expect(page.get_by_text('待发送',exact=True)).to_be_visible()
 for width in [390,320]:
  page.set_viewport_size({'width':width,'height':844})
  for tab in ['用量','时间规则','指令和日志','账号和解绑']:
   page.get_by_role('button',name=tab,exact=True).click()
   page.screenshot(path=str(out/f'mobile-{width}-{tab}.png'),full_page=True)
   assert page.evaluate('document.documentElement.scrollWidth<=innerWidth'),(width,tab,'horizontal overflow')
   controls=page.locator('button:visible,input:visible,select:visible').evaluate_all('(els)=>els.map(e=>{const r=e.getBoundingClientRect();return {text:e.textContent||e.name,left:r.left,right:r.right}}).filter(x=>x.left<0||x.right>innerWidth+1)')
   assert not controls,(width,tab,controls)
 assert not errors,errors
 (out/'result.json').write_text(json.dumps({'passed':['UI registration','UI pair code + real isolated device API','application catalog and usage upload','60 minute rule save and reload persistence','command stays pending without device ACK','1440 desktop, 390 and 320 mobile screenshots','no horizontal control overflow','no page JavaScript errors'],'scope':'Isolated localhost HTTPS, real Worker/Miniflare D1; usage data is a synthetic fixture, no physical Android device.'},ensure_ascii=False,indent=2))
 browser.close()
print('PASS isolated Web/Worker/D1 interface regression')
