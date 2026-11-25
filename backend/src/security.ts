const enc=new TextEncoder();
export function b64url(bytes: Uint8Array): string { let s=''; for(const b of bytes) s+=String.fromCharCode(b); return btoa(s).replaceAll('+','-').replaceAll('/','_').replace(/=+$/,''); }
export function random(n=32) { return b64url(crypto.getRandomValues(new Uint8Array(n))); }
export function from64(s:string): Uint8Array<ArrayBuffer> { return Uint8Array.from(atob(s.replaceAll('-','+').replaceAll('_','/')), c=>c.charCodeAt(0)); }
export async function hash(s:string) { return b64url(new Uint8Array(await crypto.subtle.digest('SHA-256',enc.encode(s)))); }
export async function passwordHash(p:string,s:string) {
 const key=await crypto.subtle.importKey('raw',enc.encode(p),'PBKDF2',false,['deriveBits']);
 return b64url(new Uint8Array(await crypto.subtle.deriveBits({name:'PBKDF2',hash:'SHA-256',salt:from64(s),iterations:100000},key,256)));
}
export function equal(a:string,b:string) { let d=a.length^b.length; for(let i=0;i<Math.max(a.length,b.length);i++)d|=(a.charCodeAt(i)|0)^(b.charCodeAt(i)|0); return d===0; }
export const cookie=(token:string,maxAge:number)=>`__Host-time_session=${token}; Path=/; HttpOnly; Secure; SameSite=Strict; Max-Age=${maxAge}`;
export function readCookie(req:Request){return req.headers.get('Cookie')?.split(';').map(s=>s.trim()).find(s=>s.startsWith('__Host-time_session='))?.slice('__Host-time_session='.length);}
