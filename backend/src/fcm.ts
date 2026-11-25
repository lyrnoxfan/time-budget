import {b64url} from './security';
interface Account { project_id: string; client_email: string; private_key: string }
const scope='https://www.googleapis.com/auth/firebase.messaging';
const tokenEndpoint='https://oauth2.googleapis.com/token';
const enc=new TextEncoder();
let cached: {account:string,token:string,expires:number} | undefined;
export async function wakeDevice(secret: string|undefined, push: string|null|undefined) {
 if (!secret || !push) return;
 const account=JSON.parse(secret) as Account;
 if (!/^[a-z][a-z0-9-]{4,40}$/.test(account.project_id)) throw Error('invalid firebase config');
 const now=Math.floor(Date.now()/1000);
 if(!cached || cached.account!==account.client_email || cached.expires<now+60) {
   const jwt= [b64url(enc.encode(JSON.stringify({alg:'RS256',typ:'JWT'}))),b64url(enc.encode(JSON.stringify({iss:account.client_email,scope,aud:tokenEndpoint,iat:now,exp:now+3600})))].join('.');
   const pk=Uint8Array.from(atob(account.private_key.replace(/-----[^-]+-----|\s+/g,'')), c=>c.charCodeAt(0));
   const key=await crypto.subtle.importKey('pkcs8',pk,{name:'RSASSA-PKCS1-v1_5',hash:'SHA-256'},false,['sign']);
   const sig=b64url(new Uint8Array(await crypto.subtle.sign('RSASSA-PKCS1-v1_5',key,enc.encode(jwt))));
   const r=await fetch(tokenEndpoint,{method:'POST',body:new URLSearchParams({grant_type:'urn:ietf:params:oauth:grant-type:jwt-bearer',assertion:`${jwt}.${sig}`})});
   if(!r.ok) throw Error('firebase oauth');
   const v=await r.json<{access_token:string,expires_in:number}>(); cached={account:account.client_email,token:v.access_token,expires:now+v.expires_in};
 }
 const r=await fetch(`https://fcm.googleapis.com/v1/projects/${account.project_id}/messages:send`,{method:'POST',headers:{Authorization:`Bearer ${cached.token}`,'Content-Type':'application/json'},body:JSON.stringify({message:{token:push,data:{type:'sync'},android:{priority:'normal',ttl:'300s',collapse_key:'time-sync'}}})});
 if(!r.ok) throw Error('firebase send');
}
