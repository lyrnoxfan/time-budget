// Disposable localhost-only HTTPS adapter for real Web/Worker/D1 UI regression.
// Run from backend: node test/web-ui-server.mjs <temporary-cert-directory>
import {readFile} from 'node:fs/promises';
import {createServer} from 'node:https';
import {randomBytes} from 'node:crypto';
import {createRequire} from 'node:module';
import {resolve,extname} from 'node:path';
import {build} from 'esbuild';
const require=createRequire(import.meta.url);
const {Miniflare}=createRequire(require.resolve('wrangler/package.json'))('miniflare');
const b=await build({entryPoints:['src/index.ts'],bundle:true,format:'esm',write:false});
const mf=new Miniflare({script:b.outputFiles[0].text,modules:true,compatibilityDate:'2025-11-24',d1Databases:['DB'],bindings:{AUTH_PEPPER:randomBytes(32).toString('hex')}});
const db=await mf.getD1Database('DB');
for(const m of ['0001_initial.sql','0002_device_app_catalog.sql'])for(const line of (await readFile('migrations/'+m,'utf8')).trim().split('\n'))await db.exec(line);
const root=resolve('../web/dist'); const origin='https://127.0.0.1:9444';
const server=createServer({cert:await readFile(process.argv[2]+'/server.pem'),key:await readFile(process.argv[2]+'/server.key')},async(req,res)=>{
 try{
  const url=new URL(req.url,origin);
  if(url.pathname.startsWith('/api/v1/')){
   const chunks=[];for await(const c of req)chunks.push(c);
   const headers=new Headers();for(const k of ['content-type','cookie','authorization','origin'])if(req.headers[k])headers.set(k,req.headers[k]);
   const r=await mf.dispatchFetch(url.href,{method:req.method,headers,body:chunks.length?Buffer.concat(chunks):undefined});
   const outgoing={'Content-Type':r.headers.get('content-type')??'application/json'};
   if(r.headers.has('set-cookie'))outgoing['Set-Cookie']=r.headers.get('set-cookie');
   res.writeHead(r.status,outgoing).end(Buffer.from(await r.arrayBuffer()));return;
  }
  const path=resolve(root,'.'+decodeURIComponent(url.pathname==='/'?'/index.html':url.pathname));
  if(!path.startsWith(root+'/')){res.writeHead(403).end();return;}
  const mime={'.html':'text/html','.css':'text/css','.js':'application/javascript','.svg':'image/svg+xml'};
  const bytes=await readFile(path);res.writeHead(200,{'Content-Type':mime[extname(path)]??'application/octet-stream'}).end(bytes);
 }catch(e){if(!res.headersSent)res.writeHead(e.code==='ENOENT'?404:500);res.end();if(e.code!=='ENOENT')console.error(e.message);}
});
server.listen(9444,'127.0.0.1',()=>console.log('READY isolated Web+Worker+D1 https://127.0.0.1:9444'));
process.on('SIGTERM',()=>server.close(async()=>{await mf.dispose();process.exit(0);}));
