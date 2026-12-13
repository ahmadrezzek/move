import test from 'node:test';
import assert from 'node:assert/strict';
import {openDb} from '../src/db.js';
import {healthRequest,history,prune} from '../src/health.js';
import {sha256} from '../src/util.js';
function fixture(t){
  const db=openDb(':memory:');
  t.after(()=>db.close());
  const now=new Date().toISOString();
  db.prepare('INSERT INTO accounts(email,phone,password_hash,created_at,activated_at) VALUES(?,?,?,?,?)').run('demo@example.org','123','none',now,now);
  db.prepare("INSERT INTO licences(account_id,plan,status,starts_at,expires_at,created_at) VALUES(1,'trial','active',?,?,?)").run(now,new Date(Date.now()+86400000).toISOString(),now);
  db.prepare("INSERT INTO routers(account_id,name,tunnel_index,tunnel_ip,created_at,serial) VALUES(1,'a',2,'10.99.0.2',?,'ABCDEF')").run(now);
  db.prepare("INSERT INTO probe_keys(router,digest,target) VALUES(1,?,'')").run(sha256('sample'));
  return db;
}
test('one row per minute, independent retention and weighted loss',t=>{
  const db=fixture(t);
  const now=Math.floor(Date.now()/86400000)*86400000+60000;
  const sample=(at,value)=>healthRequest(db,{},1,'sample',{sample:value+';0,0,0;0,0,0;0,0,0'},'Bearer sample',null,()=>{},at);
  assert.ok(sample(now,'4,4,40000')[1].stored);
  assert.equal(sample(now+1000,'4,0,0')[1].stored,false);
  sample(now+60000,'1,0,0');
  assert.equal(history(db,1,now+60000).daily[0].loss,20);
  assert.ok(history(db,1,now+300000).stale);
  prune(db,now+2*86400000);
  assert.equal(history(db,1,now+2*86400000).count,0);
  assert.equal(history(db,1,now+2*86400000).daily.length,1);
  prune(db,now+31*86400000);
  assert.equal(db.prepare('SELECT count(*) n FROM probe_daily').get().n,0);
});
test('router replacement invalidates uploads and accounts stay isolated',t=>{
  const db=fixture(t);
  assert.equal(healthRequest(db,{},1,'history',{},'',{id:2},()=>{})[0],404);
  db.exec("UPDATE routers SET serial='NEWMAC'");
  assert.equal(db.prepare('SELECT count(*) n FROM probe_keys').get().n,0);
  assert.equal(healthRequest(db,{},1,'sample',{},'Bearer sample',null,()=>{})[0],401);
});
test('buffered probes use uptime and duplicates do not inflate summaries',t=>{
  const db=fixture(t),now=Date.now();
  const frame='4,4,40000;0,0,0;0,0,0;0,0,0';
  const send=batch=>healthRequest(db,{},1,'sample',{batch},'Bearer sample',null,()=>{},now);
  const records=Array.from({length:12},(_,i)=>(900-i*60)+':'+frame);
  assert.equal(send(records.join('|'))[1].accepted,12);
  assert.equal(send(records.join('|'))[1].accepted,0);
  assert.equal(send([...records,'1:'+frame].join('|'))[0],400);
  assert.equal(send(records.reverse().join('|'))[0],400);
  const h=history(db,1,now);
  assert.equal(h.count,12);
  assert.equal(h.rows[0].at-h.rows[11].at,660000);
  assert.equal(h.daily.reduce((n,r)=>n+r.sent,0),48);
});
