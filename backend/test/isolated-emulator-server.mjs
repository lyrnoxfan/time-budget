import { readFile } from 'node:fs/promises';
import { createServer } from 'node:https';
import { randomBytes } from 'node:crypto';
import { createRequire } from 'node:module';
import { build } from 'esbuild';
const require = createRequire(import.meta.url);
const {Miniflare} = createRequire(require.resolve('wrangler/package.json'))('miniflare');
const dir = process.argv[2];
const b = await build({entryPoints:['src/index.ts'], bundle:true, format:'esm', write:false});
const mf = new Miniflare({script:b.outputFiles[0].text, modules:true, compatibilityDate:'2025-11-24',
  d1Databases:['DB'], bindings:{AUTH_PEPPER:randomBytes(32).toString('hex')}});
const db = await mf.getD1Database('DB');
for (const migration of ['0001_initial.sql','0002_device_app_catalog.sql']) for (const line of (await readFile(`migrations/${migration}`,'utf8')).trim().split('\n')) await db.exec(line);
const origin='https://127.0.0.1:9443';
const server = createServer({cert:await readFile(dir+'/server.pem'), key:await readFile(dir+'/server.key')}, async (req,res) => {
  try {
    const target = new URL(req.url, origin);
    if (target.origin !== origin || !target.pathname.startsWith('/api/v1/')) { res.writeHead(404).end(); return; }
    const chunks=[]; for await (const part of req) chunks.push(part);
    const headers=new Headers();
    for(const k of ['content-type','cookie','authorization','origin']) if(req.headers[k]) headers.set(k,req.headers[k]);
    const upstream=await mf.dispatchFetch(target.href,{method:req.method,headers, body:chunks.length ? Buffer.concat(chunks) : undefined});
    const outgoing={ 'content-type':upstream.headers.get('content-type') ?? 'application/json' };
    if(upstream.headers.has('set-cookie')) outgoing['set-cookie']=upstream.headers.get('set-cookie');
    res.writeHead(upstream.status,outgoing).end(Buffer.from(await upstream.arrayBuffer()));
  } catch(e) { console.error('Disposable TLS adapter error:', e.name); res.writeHead(500).end(); }
});
server.listen(9443,'127.0.0.1',()=>console.log('Ready: isolated HTTPS Worker/D1'));
process.on('SIGTERM',()=>server.close(async()=>{await mf.dispose();process.exit(0);}));
