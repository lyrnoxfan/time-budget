import {z} from 'zod';
import * as S from './schema';
import {cookie,equal,hash,passwordHash,random,readCookie} from './security';
import {wakeDevice} from './fcm';
interface Env { DB:D1Database; AUTH_PEPPER?:string; FIREBASE_SERVICE_ACCOUNT?:string; LOCAL_DEV?:string }
interface User { id:string; email:string; name:string; password_hash:string; salt:string }
interface Device { id:string; user_id:string; push:string|null; applied:number }
class Fault extends Error { constructor(public status:number,public code:string){super(code);} }
const fail=(n:number,s:string):never=>{throw new Fault(n,s);};
const HOUR=3600000, DAY=24*HOUR;
const hdr={'Cache-Control':'no-store','X-Content-Type-Options':'nosniff','Referrer-Policy':'no-referrer'};
const ok=(data:unknown,status=200,extra:HeadersInit={})=>Response.json(data,{status,headers:{...hdr,...extra}});
async function read<T>(req:Request,zod:z.ZodType<T>):Promise<T> {
 if (!req.headers.get('Content-Type')?.toLowerCase().startsWith('application/json') || !req.body) return fail(415,'json_required');
 const reader=req.body.getReader(); const decoder=new TextDecoder(); let bytes=0,raw='';
 try { for(;;){const {value,done}=await reader.read(); if(done)break; bytes+=value.length;if(bytes>256000){await reader.cancel();return fail(413,'too_large');}raw+=decoder.decode(value,{stream:true});}raw+=decoder.decode(); } finally {reader.releaseLock();}
 let data:unknown;try{data=JSON.parse(raw);}catch{return fail(400,'invalid_json');}
 const r=zod.safeParse(data);if(!r.success)return fail(400,'invalid_fields');return r.data;
}
export default {async fetch(req:Request,env:Env,ctx:ExecutionContext):Promise<Response>{
 try {
  const u=new URL(req.url), bits=u.pathname.slice(1).split('/'), path=bits.slice(2).join('/'), method=req.method;
  if(bits[0]!=='api'||bits[1]!=='v1')return fail(404,'not_found');
  if(u.protocol!=='https:'&&!(env.LOCAL_DEV==='1'&&['127.0.0.1','localhost'].includes(u.hostname)))return fail(400,'https_required');
  if(!env.AUTH_PEPPER||env.AUTH_PEPPER.length<32)return fail(503,'auth_not_configured');
  if(!['GET','HEAD'].includes(method)) {
   const origin=req.headers.get('Origin');
   if(origin!==null && origin!==u.origin)return fail(403,'bad_origin');
   if(req.headers.get('Sec-Fetch-Site')==='cross-site')return fail(403,'bad_origin');
  }
  const now=Date.now(), db=env.DB, stmt=(s:string,...params:unknown[])=>db.prepare(s).bind(...params);
  const pw=(p:string,s:string)=>passwordHash(`${p}\u0000${env.AUTH_PEPPER}`,s);
  const limit=async(key:string,cap:number,unit=900000)=>{
   const window=Math.floor(now/unit)*unit;
   const row=await stmt('INSERT INTO auth_limits(key,window,count) VALUES(?,?,1) ON CONFLICT(key,window) DO UPDATE SET count=min(count+1,?) RETURNING count',key,window,cap+1).first<{count:number}>();
   if((row?.count??cap+1)>cap)return fail(429,'rate_limited');
   if(crypto.getRandomValues(new Uint8Array(1))[0]===0)ctx.waitUntil(stmt('DELETE FROM auth_limits WHERE window < ?',now-DAY).run().catch(()=>{}));
  };
  const session=async(userId:string)=>{
   const token=random();await stmt('INSERT INTO sessions(token,user_id,expires) VALUES (?,?,?)',await hash(token),userId,now+7*DAY).run();return cookie(token,7*DAY/1000);
  };
  const user=async():Promise<User>=>{
   const token=readCookie(req); if(!token||token.length!==43)return fail(401,'login_required');
   return await stmt('SELECT u.* FROM users u JOIN sessions s ON u.id=s.user_id WHERE s.token=? AND s.expires>?',await hash(token),now).first<User>()??fail(401,'login_required');
  };
  const device=async(id?:string):Promise<Device>=>{
   const token=req.headers.get('Authorization')?.match(/^Bearer ([\w-]{43})$/)?.[1];if(!token)return fail(401,'device_token_required');
   const d=await stmt('SELECT id,user_id,push,applied FROM devices WHERE token=? AND revoked IS NULL',await hash(token)).first<Device>();
   if(!d||id&&d.id!==id)return fail(404,'device_not_found');return d;
  };
  const owned=async(id:string,owner:string):Promise<Device>=>await stmt('SELECT id,user_id,push,applied FROM devices WHERE id=? AND user_id=? AND revoked IS NULL',id,owner).first<Device>()??fail(404,'device_not_found');
  const audit=(account:string,did:string|null,action:string,details:string|null=null)=>stmt('INSERT INTO enforcement_logs (id,user_id,device_id,action,created,details) VALUES (?,?,?,?,?,?)',crypto.randomUUID(),account,did,action,now,details);
  const notify=(push:string|null)=>ctx.waitUntil(wakeDevice(env.FIREBASE_SERVICE_ACCOUNT,push).catch(()=>{console.warn('FCM wake failed');}));
  if (method==='POST'&&(path==='auth/register'||path==='auth/login')) {
   const reg=path.endsWith('/register');
   const input=await read(req,z.object({email:S.email,password:S.password,name:S.text(80).optional()}).strict());
   const addr=req.headers.get('CF-Connecting-IP')??'local';
   await limit('ip:'+await hash(addr),25);await limit('mail:'+await hash(input.email),8);
   if(reg){
    if(!input.name)return fail(400,'name_required');
    const id=crypto.randomUUID(), salt=random(16);
    const r=await stmt('INSERT OR IGNORE INTO users(id,email,name,password_hash,salt,created) VALUES (?,?,?,?,?,?)',id,input.email,input.name,await pw(input.password,salt),salt,now).run();
    if(!r.meta.changes)return fail(409,'registration_conflict');
    return ok({id,email:input.email,name:input.name},201,{'Set-Cookie':await session(id)});
   }
   const a=await stmt('SELECT * FROM users WHERE email=?',input.email).first<User>();
   const got=await pw(input.password,a?.salt??random(16));
   if(!a||!equal(got,a.password_hash))return fail(401,'invalid_credentials');
   return ok({id:a.id,email:a.email,name:a.name},200,{'Set-Cookie':await session(a.id)});
  }
  if (path==='auth/me'&&method==='GET') {const a=await user();return ok({id:a.id,name:a.name,email:a.email});}
  if (path==='auth/logout'&&method==='POST') {const token=readCookie(req);if(token?.length===43)await stmt('DELETE FROM sessions WHERE token=?',await hash(token)).run();return ok({},200,{'Set-Cookie':cookie('',0)});}
  if (path==='auth/password'&&method==='POST') {
   const a=await user();await limit('password:'+a.id,6);
   const p=await read(req,z.object({current:S.password,next:S.password}).strict());
   if(!equal(await pw(p.current,a.salt),a.password_hash))return fail(401,'invalid_credentials');
   const salt=random(16);
   const changed=await stmt('UPDATE users SET password_hash=?,salt=? WHERE id=? AND password_hash=?',await pw(p.next,salt),salt,a.id,a.password_hash).run();
   if(!changed.meta.changes)return fail(409,'password_changed');
   await db.batch([stmt('DELETE FROM sessions WHERE user_id=?',a.id),audit(a.id,null,'password_change')]);
   return ok({},200,{'Set-Cookie':cookie('',0)});
  }
  if (path==='devices/pair-code'&&method==='POST') {
   const a=await user();await limit('pair:'+a.id,10);
   const code=random(12);await stmt('INSERT INTO pair_codes(code,user_id,expires) VALUES (?,?,?)',await hash(code),a.id,now+600000).run();
   return ok({code,expires:now+600000},201);
  }
  if (path==='devices/pair'&&method==='POST') {
   await limit('pair-ip:'+await hash(req.headers.get('CF-Connecting-IP')??'local'),25);
   const p=await read(req,z.object({code:z.string().regex(/^[\w-]{16}$/),name:S.text(80),model:S.text(100),android:S.text(30)}).strict());
   const secret=random(), id=crypto.randomUUID(), code=await hash(p.code);
   const results=await db.batch([
    stmt('INSERT INTO devices (id,user_id,token,name,model,android,seen) SELECT ?,user_id,?,?,?,?,? FROM pair_codes WHERE code=? AND used IS NULL AND expires>?',id,await hash(secret),p.name,p.model,p.android,now,code,now),
    stmt('UPDATE pair_codes SET used=? WHERE code=? AND used IS NULL AND EXISTS (SELECT 1 FROM devices WHERE id=?)',now,code,id),
    stmt("INSERT INTO enforcement_logs(id,user_id,device_id,action,created) SELECT ?,user_id,id,'pair',? FROM devices WHERE id=?",crypto.randomUUID(),now,id),
   ]);
   if(!results[0].meta.changes)return fail(404,'pair_unavailable');return ok({id,token:secret},201);
  }
  if(path==='devices'&&method==='GET') {
   const a=await user();const rows=await stmt('SELECT id,name,model,android,seen,applied,usage_access,accessibility,restriction,zone FROM devices WHERE user_id=? AND revoked IS NULL ORDER BY name,id',a.id).all();
   return ok(rows.results.map(row=>({...row,recent:typeof row.seen==='number'&&now-row.seen<20*60000}))); }
  if(bits[2]==='commands'&&bits[4]==='ack'&&bits.length===5&&method==='POST'&&S.id.safeParse(bits[3]).success){
   const d=await device(), ack=await read(req,S.ack), cid=bits[3];
   const c=await stmt('SELECT status,expires FROM commands WHERE id=? AND device_id=?',cid,d.id).first<{status:string,expires:number}>();
   if(!c)return fail(404,'command_not_found');
   if(c.status===ack.status&&['executed','failed'].includes(c.status))return ok({status:c.status});
   if(c.expires<=now) { await stmt("UPDATE commands SET status='expired',updated=? WHERE id=? AND status IN ('pending','delivered')",now,cid).run();return fail(409,'command_expired'); }
   if(c.status===ack.status)return ok({status:c.status});
   if(c.status==='pending'&&ack.status!=='delivered' || c.status==='delivered'&&ack.status==='delivered' || !['pending','delivered'].includes(c.status))return fail(409,'invalid_transition');
   const w=await stmt('UPDATE commands SET status=?,result=?,updated=? WHERE id=? AND device_id=? AND status=?',ack.status,ack.result??null,now,cid,d.id,c.status).run();
   if(!w.meta.changes)return fail(409,'state_changed');return ok({status:ack.status});
  }
  if(bits[2]!=='devices'||!S.id.safeParse(bits[3]).success||bits.length>5)return fail(404,'not_found');
  const id=bits[3], section=bits[4], bearer=req.headers.has('Authorization');
  if(!section&&method==='DELETE') {
   const a=await user();await owned(id,a.id);
   await db.batch([stmt('UPDATE devices SET revoked=?,push=NULL WHERE id=? AND user_id=?',now,id,a.id),stmt("UPDATE commands SET status='expired',updated=? WHERE device_id=? AND status IN ('pending','delivered')",now,id),audit(a.id,id,'unpair')]);return ok({});
  }
  if(!section&&method==='GET') {const a=await user();await owned(id,a.id);return ok(await stmt('SELECT id,name,model,android,seen,applied,usage_access,accessibility,restriction,zone FROM devices WHERE id=?',id).first());}
  if(section==='detach'&&method==='POST') {
   const d=await device(id);
   await db.batch([stmt('UPDATE devices SET revoked=?,push=NULL WHERE id=? AND revoked IS NULL',now,id),stmt("UPDATE commands SET status='expired',updated=? WHERE device_id=? AND status IN ('pending','delivered')",now,id),audit(d.user_id,id,'unpair')]);return ok({});
  }
  if(section==='policy'&&method==='GET') {
   if(bearer)await device(id);else await owned(id,(await user()).id);
   const p=await stmt('SELECT version,body FROM policies WHERE device_id=? ORDER BY version DESC LIMIT 1',id).first<{version:number,body:string}>();return ok(p?{version:p.version,policy:JSON.parse(p.body)}:{version:0,policy:{rules:[],whitelist:[]}});
  }
  if(section==='policy'&&method==='PUT') {
   const a=await user(), d=await owned(id,a.id), p=await read(req,z.object({baseVersion:z.number().int().nonnegative(),policy:S.policy}).strict());
   const res=await db.batch([stmt('INSERT OR IGNORE INTO policies(device_id,version,body,created) SELECT ?,?, ?,? WHERE (SELECT COALESCE(MAX(version),0) FROM policies WHERE device_id=?)=? AND EXISTS (SELECT 1 FROM devices WHERE id=? AND revoked IS NULL)',id,p.baseVersion+1,JSON.stringify(p.policy),now,id,p.baseVersion,id),stmt("INSERT INTO enforcement_logs(id,user_id,device_id,action,created,details) SELECT ?,?,?,'policy',?,? WHERE changes()>0",crypto.randomUUID(),a.id,id,now,String(p.baseVersion+1))]);
   if(!res[0].meta.changes)return fail(409,'version_conflict');notify(d.push);return ok({version:p.baseVersion+1});
  }
  if(section==='heartbeat'&&method==='POST') {
   await device(id);
   const p=await read(req,z.object({applied:z.number().int().nonnegative(),usageAccess:z.boolean(),accessibility:z.boolean(),restriction:z.enum(['unknown','disabled','rules_ready','paused','stopped']),push:z.string().min(10).max(4096).nullable(),zone:z.string().min(1).max(80).refine(s=>{try{new Intl.DateTimeFormat('en',{timeZone:s});return true;}catch{return false;}}).default('UTC')}).strict());
   const result=await stmt('UPDATE devices SET seen=?,applied=?,usage_access=?,accessibility=?,restriction=?,push=?,zone=? WHERE id=? AND revoked IS NULL AND ? <= (SELECT COALESCE(MAX(version),0) FROM policies WHERE device_id=?)',now,p.applied,Number(p.usageAccess),Number(p.accessibility),p.restriction,p.push,p.zone,id,p.applied,id).run();
   if(!result.meta.changes)return fail(409,'version_unknown');return ok({serverNow:now});
  }
  if(section==='apps'&&method==='POST') {
   await device(id);
   const p=await read(req,z.object({apps:z.array(z.object({pkg:S.pkg,label:S.text(160)}).strict()).max(1000),replace:z.boolean().default(true)}).strict().refine(x=>new Set(x.apps.map(a=>a.pkg)).size===x.apps.length));
   await db.batch([...(p.replace?[stmt('DELETE FROM device_app_catalog WHERE device_id=?',id)]:[]),...p.apps.flatMap(a=>[stmt('INSERT INTO device_app_catalog(device_id,pkg,label) VALUES (?,?,?) ON CONFLICT(device_id,pkg) DO UPDATE SET label=excluded.label',id,a.pkg,a.label),stmt('INSERT INTO device_apps(device_id,pkg,label) VALUES (?,?,?) ON CONFLICT(device_id,pkg) DO UPDATE SET label=excluded.label',id,a.pkg,a.label)])]);
   return ok({accepted:true,count:p.apps.length});
  }
  if(section==='apps'&&method==='GET') {
   const a=await user();await owned(id,a.id);
   return ok((await stmt('SELECT pkg,label FROM device_app_catalog WHERE device_id=? ORDER BY label COLLATE NOCASE,pkg',id).all()).results);
  }
  if(section==='usage'&&method==='POST') {
   await device(id);
   const p=await read(req,z.object({revision:z.number().int().positive().max(Number.MAX_SAFE_INTEGER),snapshots:z.array(S.snapshot).min(1).max(7)}).strict().refine(x=>new Set(x.snapshots.map(s=>s.day)).size===x.snapshots.length));
   const batch:D1PreparedStatement[]=[];
   for(const v of p.snapshots){
    batch.push(stmt('INSERT INTO usage_daily(device_id,day,device_ms,screen_ms,coverage_ms,hours,revision) VALUES (?,?,?,?,?,?,?) ON CONFLICT(device_id,day) DO UPDATE SET device_ms=excluded.device_ms,screen_ms=excluded.screen_ms,coverage_ms=excluded.coverage_ms,hours=excluded.hours,revision=excluded.revision WHERE excluded.revision>usage_daily.revision',id,v.day,v.deviceMs,v.screenMs,v.coverageMs,JSON.stringify(v.hours),p.revision));
    batch.push(stmt('DELETE FROM usage_app_daily WHERE device_id=? AND day=? AND revision<? AND (SELECT revision FROM usage_daily WHERE device_id=? AND day=?)=?',id,v.day,p.revision,id,v.day,p.revision));
    batch.push(stmt("INSERT OR IGNORE INTO usage_app_daily(device_id,day,pkg,ms,entries,revision) SELECT ?,?,json_extract(value,'$.pkg'),json_extract(value,'$.ms'),json_extract(value,'$.entries'),? FROM json_each(?) WHERE (SELECT revision FROM usage_daily WHERE device_id=? AND day=?)=?",id,v.day,p.revision,JSON.stringify(v.apps),id,v.day,p.revision));
    batch.push(stmt("INSERT INTO device_apps(device_id,pkg,label) SELECT ?,json_extract(value,'$.pkg'),json_extract(value,'$.label') FROM json_each(?) WHERE (SELECT revision FROM usage_daily WHERE device_id=? AND day=?)=? ON CONFLICT(device_id,pkg) DO UPDATE SET label=excluded.label",id,JSON.stringify(v.apps),id,v.day,p.revision));
   }
   await db.batch(batch);return ok({accepted:true});
  }
  if(section==='usage'&&method==='GET') {
   await owned(id,(await user()).id);
   const f=S.day.safeParse(u.searchParams.get('from')), t=S.day.safeParse(u.searchParams.get('to'));
   if(!f.success||!t.success||t.data<f.data||Date.parse(t.data)-Date.parse(f.data)>92*DAY)return fail(400,'invalid_range');
   const [d,a]=await db.batch([stmt('SELECT day,device_ms,screen_ms,coverage_ms,hours FROM usage_daily WHERE device_id=? AND day BETWEEN ? AND ? ORDER BY day',id,f.data,t.data),stmt('SELECT a.pkg, COALESCE(n.label,a.pkg) AS label,SUM(a.ms) AS ms,SUM(a.entries) AS entries FROM usage_app_daily a LEFT JOIN device_apps n ON n.device_id=a.device_id AND n.pkg=a.pkg WHERE a.device_id=? AND a.day BETWEEN ? AND ? GROUP BY a.pkg ORDER BY ms DESC LIMIT 180',id,f.data,t.data)]);
   return ok({days:d.results.map(v=>({...(v as Record<string,unknown>),hours:JSON.parse(String((v as Record<string,unknown>).hours))})),apps:a.results});
  }
  if(section==='commands'&&method==='POST') {
   const a=await user(), d=await owned(id,a.id), p=await read(req,S.command);await limit('commands:'+a.id,90,60000);
   const args=JSON.stringify({minutes:p.minutes,pkg:p.pkg});
   await db.batch([stmt("INSERT OR IGNORE INTO commands(id,device_id,request_id,kind,args,created,expires,status,updated) VALUES (?,?,?,?,?,?,?,'pending',?)",crypto.randomUUID(),id,p.requestId,p.kind,args,now,now+30*60000,now),stmt("INSERT INTO enforcement_logs(id,user_id,device_id,action,created,details) SELECT ?,?,?,'issue_command',?,? WHERE changes()>0",crypto.randomUUID(),a.id,id,now,p.kind)]);
   const c=await stmt('SELECT id,status,args,kind,expires FROM commands WHERE device_id=? AND request_id=?',id,p.requestId).first<{args:string,kind:string}>();
   if(!c||c.args!==args||c.kind!==p.kind)return fail(409,'request_id_conflict');notify(d.push);return ok(c,202);
  }
  if(section==='commands'&&method==='GET') {
   if(bearer)await device(id);else await owned(id,(await user()).id);
   await stmt("UPDATE commands SET status='expired',updated=? WHERE device_id=? AND expires<=? AND status IN ('pending','delivered')",now,id,now).run();
   const r=await stmt(`SELECT id,kind,args,created,expires,status,result,updated FROM commands WHERE device_id=? ${bearer?"AND status IN ('pending','delivered') ORDER BY created ASC LIMIT 20":"ORDER BY created DESC LIMIT 60"}`,id).all();
   return ok(r.results.map(c=>({...c,args:JSON.parse(String(c.args))})));
  }
  if(section==='enforcements'&&method==='POST') {
   const d=await device(id);
   const p=await read(req,z.object({events:z.array(z.object({id:S.id,at:z.number().int().min(now-31*DAY).max(now+HOUR),pkg:S.pkg,reason:z.enum(['设备已暂停','设备用量已达上限','应用用量已达上限','当前为限制时段'])}).strict()).min(1).max(50)}).strict());
   await stmt("INSERT OR IGNORE INTO enforcement_logs(id,user_id,device_id,action,created,details) SELECT json_extract(value,'$.id'),?,?, 'limit_displayed',json_extract(value,'$.at'),json_extract(value,'$.reason')||' · '||json_extract(value,'$.pkg') FROM json_each(?)",d.user_id,d.id,JSON.stringify(p.events)).run();
   return ok({accepted:true});
  }
  if(section==='logs'&&method==='GET') {
   const a=await user();await owned(id,a.id);return ok((await stmt('SELECT action,created,details FROM enforcement_logs WHERE user_id=? AND device_id=? ORDER BY created DESC LIMIT 80',a.id,id).all()).results);
  }
  return fail(404,'not_found');
 } catch(e) { if(e instanceof Fault)return ok({error:e.code},e.status);console.error('request failed',e instanceof Error?e.name:'unknown');return ok({error:'internal'},500); }
}};
