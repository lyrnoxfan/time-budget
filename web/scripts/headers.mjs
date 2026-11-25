import fs from 'node:fs/promises';
import {createHash} from 'node:crypto';
const html=await fs.readFile('dist/index.html','utf8');
const hashes=[...new Set(Array.from(html.matchAll(/<script\b([^>]*)>([\s\S]*?)<\/script>/gi)).filter(m=>!/\bsrc\s*=/.test(m[1])&&m[2]).map(m=>`'sha256-${createHash('sha256').update(m[2]).digest('base64')}'`))];
const input=await fs.readFile('public/_headers','utf8');
await fs.writeFile('dist/_headers',input.replace(/script-src[^;]+;/,`script-src 'self' ${hashes.join(' ')};`));
