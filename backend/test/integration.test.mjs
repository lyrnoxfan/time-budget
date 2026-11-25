import {test,before,after} from 'node:test';
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {readFile} from 'node:fs/promises';
import {randomUUID} from 'node:crypto';
import {build} from 'esbuild';
const require=createRequire(import.meta.url);const {Miniflare}=createRequire(require.resolve('wrangler/package.json'))('miniflare');
let mf, alice,bob,phone,phone2;
const base='https://budget.test';
async function req(path,{method='GET',body,actor,origin,status=200}={}){
 const headers=new Headers();if(body!==undefined)headers.set('Content-Type','application/json');if(actor?.cookie)headers.set('Cookie',actor.cookie);if(actor?.token)headers.set('Authorization',`Bearer ${actor.token}`);if(origin)headers.set('Origin',origin);
 const r=await mf.dispatchFetch(base+'/api/v1/'+path,{method,headers,body:body===undefined?undefined:JSON.stringify(body)});
 const payload=await r.json();assert.equal(r.status,status,`${method} ${path}: ${JSON.stringify(payload)}`);return {payload,cookie:r.headers.get('Set-Cookie')?.split(';')[0]};
}
const password='example-local-12-chars';
async function register(name){return await req('auth/register',{method:'POST',body:{email:`${name}@test.example`,name,password},status:201});}
async function pair(actor,name){const {payload:{code}}=await req('devices/pair-code',{method:'POST',actor,status:201});const r={method:'POST',body:{code,name,model:'Contract-test fixture',android:'15'}};const {payload}=await req('devices/pair',{...r,status:201});await req('devices/pair',{...r,status:404});return payload;}
before(async()=>{
 const b=await build({entryPoints:['src/index.ts'],bundle:true,format:'esm',write:false});
 mf=new Miniflare({script:b.outputFiles[0].text,modules:true,compatibilityDate:'2025-11-18',d1Databases:['DB'],bindings:{AUTH_PEPPER:'test-only-string-at-least-32-characters'}});
 const db=await mf.getD1Database('DB');for(const migration of ['0001_initial.sql','0002_device_app_catalog.sql']){const sql=await readFile(`migrations/${migration}`,'utf8');for(const line of sql.trim().split('\n'))await db.exec(line);}
 alice=await register('alice');bob=await register('bob');phone=await pair(alice,'Alice phone');phone2=await pair(alice,'Alice secondary');
});
after(async()=>{await mf?.dispose();});
test('account isolation, exact device token scope, CSRF origin',async()=>{
 assert.equal((await req('devices',{actor:alice})).payload.length,2);
 assert.deepEqual((await req('devices',{actor:bob})).payload,[]);
 await req(`devices/${phone.id}/policy`,{actor:bob,status:404});
 await req(`devices/${phone.id}/policy`,{actor:phone2,status:404});
 await req('devices/pair-code',{method:'POST',actor:alice,origin:'https://unrelated.test',status:403});
});
test('versioned policy with compare-and-swap and scoped heartbeat',async()=>{
 const d=`devices/${phone.id}`;
 const policy={rules:[{id:randomUUID(),pkg:null,period:'DAY',limitMinutes:120,enabled:true}],whitelist:[]};
 assert.deepEqual((await req(`${d}/policy`,{method:'PUT',actor:alice,body:{baseVersion:0,policy}})).payload,{version:1});
 await req(`${d}/policy`,{method:'PUT',actor:alice,body:{baseVersion:0,policy},status:409});
 assert.deepEqual((await req(`${d}/policy`,{actor:phone})).payload,{version:1,policy});
 await req(`${d}/heartbeat`,{method:'POST',actor:phone,body:{applied:1,usageAccess:true,accessibility:false,restriction:'disabled',push:null,zone:'Asia/Shanghai'}});
 assert.equal((await req(d,{actor:alice})).payload.applied,1);
});
test('commands are pending until device acknowledgement, which is scoped and idempotent',async()=>{
 const d=`devices/${phone.id}/commands`,body={requestId:randomUUID(),kind:'extend',minutes:15};
 const {payload:a}=await req(d,{method:'POST',actor:alice,body,status:202});assert.equal(a.status,'pending');
 const {payload:b}=await req(d,{method:'POST',actor:alice,body,status:202});assert.equal(a.id,b.id);
 await req(d,{method:'POST',actor:alice,body:{...body,minutes:30},status:409});
 const route=`commands/${a.id}/ack`;
 assert.equal((await req(d,{actor:phone})).payload[0].status,'pending');
 await req(route,{method:'POST',actor:phone2,body:{status:'delivered'},status:404});
 await req(route,{method:'POST',actor:phone,body:{status:'executed'},status:409});
 await req(route,{method:'POST',actor:phone,body:{status:'delivered'}});
 assert.equal((await req(d,{actor:alice})).payload[0].status,'delivered');
 for(let i=0;i<2;i++)await req(route,{method:'POST',actor:phone,body:{status:'executed',result:'contract fixture result'}});
 assert.equal((await req(d,{actor:alice})).payload[0].status,'executed');
 assert.deepEqual((await req(d,{actor:phone})).payload,[]);
});
test('expired commands are never returned to the device',async()=>{
 const d=`devices/${phone.id}/commands`;
 const {payload:a}=await req(d,{method:'POST',actor:alice,body:{requestId:randomUUID(),kind:'sync'},status:202});
 const db=await mf.getD1Database('DB');await db.prepare('UPDATE commands SET expires=1 WHERE id=?').bind(a.id).run();
 assert.deepEqual((await req(d,{actor:phone})).payload,[]);
 assert.equal((await req(d,{actor:alice})).payload.find(c=>c.id===a.id).status,'expired');
});
test('usage snapshots replace by revision and stale retries never add usage',async()=>{
 const d=`devices/${phone.id}/usage`,day='2026-11-25';
 function body(revision,ms,pkg){return {revision,snapshots:[{day,deviceMs:ms,screenMs:6000,coverageMs:8000,hours:[ms,...Array(23).fill(0)],apps:[{pkg,label:'Fixture',ms,entries:1}]}]};}
 for(const v of [body(2,2000,'dev.old.app'),body(3,3000,'dev.new.app'),body(2,2000,'dev.old.app'),body(3,3000,'dev.new.app')])await req(d,{method:'POST',actor:phone,body:v});
 const {payload:q}=await req(d+`?from=${day}&to=${day}`,{actor:alice});assert.equal(q.days[0].device_ms,3000);assert.deepEqual(q.apps.map(x=>x.pkg),['dev.new.app']);
 const catalog=`devices/${phone.id}/apps`;
 await req(catalog,{method:'POST',actor:phone,body:{apps:[{pkg:'dev.launcher.app',label:'启动器应用'}]}});
 await req(catalog,{method:'POST',actor:phone,body:{replace:false,apps:[{pkg:'dev.launcher.second',label:'第二个应用'}]}});
 assert.deepEqual((await req(catalog,{actor:alice})).payload,[{pkg:'dev.launcher.app',label:'启动器应用'},{pkg:'dev.launcher.second',label:'第二个应用'}]);
 await req(catalog,{method:'POST',actor:phone,body:{apps:[{pkg:'dev.launcher.second',label:'第二个应用'}]}});
 assert.deepEqual((await req(catalog,{actor:alice})).payload,[{pkg:'dev.launcher.second',label:'第二个应用'}]);
 await req(catalog,{actor:bob,status:404});
 await req(catalog,{method:'POST',actor:phone,body:{apps:[{pkg:'bad package',label:'invalid'}]},status:400});
 await req(d+`?from=${day}&to=${day}`,{actor:bob,status:404});
});
test('unbind invalidates device credential and changing password invalidates sessions',async()=>{
 await req(`devices/${phone2.id}`,{method:'DELETE',actor:alice});
 await req(`devices/${phone2.id}/policy`,{actor:phone2,status:404});
 await req('auth/password',{actor:bob,method:'POST',body:{current:password,next:'new-example-password'}});
 await req('auth/me',{actor:bob,status:401});
 await req('auth/login',{method:'POST',body:{email:'bob@test.example',password},status:401});
 assert.ok((await req('auth/login',{method:'POST',body:{email:'bob@test.example',password:'new-example-password'}})).cookie);
});

test('enforcement events use real D1 ownership and deduplicate repeats',async()=>{
 const d=`devices/${phone.id}`;
 const event={id:randomUUID(),at:Date.now(),pkg:'example.app',reason:'应用用量已达上限'};
 await req(`${d}/enforcements`,{method:'POST',actor:phone2,body:{events:[event]},status:404});
 for(let i=0;i<2;i++)await req(`${d}/enforcements`,{method:'POST',actor:phone,body:{events:[event]}});
 const result=(await req(`${d}/logs`,{actor:alice})).payload.filter(x=>x.action==='limit_displayed');
 assert.equal(result.length,1);assert.equal(result[0].details,'应用用量已达上限 · example.app');
});
test('device-initiated detach revokes only that device',async()=>{
 const newPhone=await pair(alice,'Temporary phone');
 const d=`devices/${newPhone.id}`;
 await req(`${d}/detach`,{method:'POST',actor:newPhone,body:{}});
 await req(`${d}/policy`,{actor:newPhone,status:404});
 assert.equal((await req(`devices/${phone.id}/policy`,{actor:phone})).payload.version,1);
});

// Independent accounts and credentials for each side; no Android execution is simulated here.
test('two accounts and three device tokens isolate policies, commands, usage, heartbeats and revocation',async()=>{
 const ownerA=await register('isolation-a'),ownerB=await register('isolation-b');
 const a1=await pair(ownerA,'A1'),a2=await pair(ownerA,'A2'),b1=await pair(ownerB,'B1');
 const path=p=>`devices/${p.id}`;
 for(const [device,actor,limit] of [[a1,ownerA,12],[a2,ownerA,24],[b1,ownerB,48]]){
  const policy={rules:[{id:randomUUID(),pkg:null,period:'DAY',limitMinutes:limit,enabled:true}],whitelist:[]};
  await req(path(device)+'/policy',{method:'PUT',actor,body:{baseVersion:0,policy}});
  assert.equal((await req(path(device)+'/policy',{actor:device})).payload.policy.rules[0].limitMinutes,limit);
 }
 for(const [other,target] of [[a1,a2],[a1,b1],[b1,a1]]){
  for(const endpoint of ['policy','commands','usage?from=2026-11-25&to=2026-11-25'])
   await req(path(target)+'/'+endpoint,{actor:other,status:endpoint.startsWith('usage?')?401:404});
  await req(path(target)+'/heartbeat',{method:'POST',actor:other,body:{applied:1,usageAccess:true,accessibility:true,restriction:'rules_ready',push:null,zone:'UTC'},status:404});
 }
 for(const [owner,target] of [[ownerA,b1],[ownerB,a1]]){
  for(const endpoint of ['', '/policy','/commands','/logs','/usage?from=2026-11-25&to=2026-11-25'])
   await req(path(target)+endpoint,{actor:owner,status:404});
  await req(path(target)+'/commands',{method:'POST',actor:owner,body:{requestId:randomUUID(),kind:'stop'},status:404});
  await req(path(target)+'/policy',{method:'PUT',actor:owner,body:{baseVersion:1,policy:{rules:[],whitelist:[]}},status:404});
  await req(path(target),{method:'DELETE',actor:owner,status:404});
 }
 const commandA=(await req(path(a1)+'/commands',{method:'POST',actor:ownerA,body:{requestId:randomUUID(),kind:'stop'},status:202})).payload;
 const commandB=(await req(path(b1)+'/commands',{method:'POST',actor:ownerB,body:{requestId:randomUUID(),kind:'resume'},status:202})).payload;
 assert.deepEqual((await req(path(a2)+'/commands',{actor:a2})).payload,[]);
 assert.deepEqual((await req(path(a1)+'/commands',{actor:a1})).payload.map(c=>c.id),[commandA.id]);
 assert.deepEqual((await req(path(b1)+'/commands',{actor:b1})).payload.map(c=>c.id),[commandB.id]);
 for(const wrong of [a2,b1])await req(`commands/${commandA.id}/ack`,{method:'POST',actor:wrong,body:{status:'delivered'},status:404});
 assert.equal((await req(path(a1)+'/commands',{actor:ownerA})).payload[0].status,'pending');
 for(const [device,actor,ms] of [[a1,ownerA,1000],[a2,ownerA,2000],[b1,ownerB,3000]]){
  await req(path(device)+'/usage',{method:'POST',actor:device,body:{revision:1,snapshots:[{day:'2026-11-25',deviceMs:ms,screenMs:ms,coverageMs:ms,hours:[ms,...Array(23).fill(0)],apps:[]}]}});
  const rows=(await req(path(device)+'/usage?from=2026-11-25&to=2026-11-25',{actor})).payload.days;
  assert.equal(rows[0].device_ms,ms);
 }
 await req(path(a1),{method:'DELETE',actor:ownerA});
 await req(path(a1)+'/policy',{actor:a1,status:404});
 assert.equal((await req(path(a2)+'/policy',{actor:a2})).payload.version,1);
 assert.equal((await req(path(b1)+'/policy',{actor:b1})).payload.version,1);
});

test('bounded validation rejects oversized collections and bodies without writes',async()=>{
 const target=await pair(alice,'Validation boundary');const d=`devices/${target.id}`;
 const rule=()=>({id:randomUUID(),pkg:null,period:'DAY',limitMinutes:120,enabled:true});
 await req(d+'/policy',{method:'PUT',actor:alice,body:{baseVersion:0,policy:{rules:Array.from({length:257},rule),whitelist:[]}},status:400});
 await req(d+'/policy',{method:'PUT',actor:alice,body:{baseVersion:0,policy:{rules:[],whitelist:Array(201).fill('example.app')}},status:400});
 await req(d+'/policy',{method:'PUT',actor:alice,body:{padding:'x'.repeat(256001)},status:413});
 const stored=(await req(d+'/policy',{actor:target})).payload;
 assert.equal(stored.version,0);
 assert.deepEqual(stored.policy.rules,[]);
 await req(d+'/commands',{method:'POST',actor:alice,body:{requestId:randomUUID(),kind:'extend',minutes:16},status:400});
 assert.deepEqual((await req(d+'/commands',{actor:target})).payload,[]);
});
