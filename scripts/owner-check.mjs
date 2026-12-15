import {readFileSync,statSync} from 'node:fs';
import assert from 'node:assert/strict';
import {setTimeout as sleep} from 'node:timers/promises';
import {spawnSync} from 'node:child_process';
const [, ,dir,phase]=process.argv;
const admin='http://127.0.0.1:19092';
const root='http://127.0.0.1:18082';
const keyFile=dir+'/owner.key';
assert.equal(statSync(keyFile).mode & 0o777,0o600);
const key=readFileSync(keyFile,'utf8').trim();
let token='';
async function call(path,data={},expected=200,extra={}) {
    const res=await fetch(admin+'/'+path,{method:'POST',headers:{'Content-Type':'application/json',Authorization:'Bearer '+token,...extra},body:JSON.stringify(data)});
    assert.equal(res.status,expected,path);
    return res.json();
}
for(let i=0;i<50;i++){
    try { if((await fetch(admin)).ok)break } catch {}
    await sleep(100);
}
for(const url of ['/owner/index.html','/stats','/.xchat-private/owner.key']) assert.equal((await fetch(root+url)).status,404);
await call('stats',{},401);
await call('decide',{id:1,action:'ban'},401);
await call('login',{key:'not-a-key'},401);
await call('login',{key:'not-a-key'},429);
await sleep(2050);
token=(await call('login',{key})).token;
await call('stats',{},403,{Origin:'http://invalid.example'});
const stats=()=>call('stats');
const run=mode=>{
    const r=spawnSync('java',['-cp','target/test-classes:target/classes:'+readFileSync('target/batch-two-classpath','utf8').trim(),'com.xchat.AdmissionCheck',mode],{timeout:12000});
    if(r.status!==0)throw Error(r.stderr.toString());
};
if(phase==='before'){
    run('report');
    const s=await stats();
    assert.equal(s.review.pending,2);
    assert.equal(s.traffic.limited,0);
    assert.ok(s.traffic.matches>=3 && s.traffic.messages>=2);
    assert.ok(!JSON.stringify(s).includes('private-body'));
    assert.ok(!JSON.stringify(s).includes('192.0.2.'));
    await call('decide',{id:2,action:'dismiss'});
    await call('decide',{id:1,action:'ban'});
    await call('decide',{id:1,action:'ban'},409);
    run('blocked');
}else{
    assert.equal((await stats()).review.bans,1);
    run('blocked');
    await call('decide',{id:1,action:'release'});
    run('allowed');
    assert.equal((await stats()).review.bans,0);
}
await call('logout');
await call('stats',{},401);
console.log('PASS owner auth, privacy, moderation '+phase+' restart');
