import test from 'node:test';
import assert from 'node:assert/strict';
import {randomUUID} from 'node:crypto';
import {openDb} from '../src/db.js';
import {initPlans,plans,features,additions,policy} from '../src/plans.js';
import {saveEvents} from '../src/activity.js';

function fixture(t) {
  const db=openDb(':memory:');
  t.after(()=>db.close());
  const now=new Date().toISOString();
  db.prepare('INSERT INTO accounts(email,phone,password_hash,created_at,activated_at) VALUES(?,?,?,?,?)').run('demo@example.org','123','none',now,now);
  db.prepare("INSERT INTO licences(account_id,plan,status,starts_at,expires_at,created_at) VALUES(1,'trial','active',?,?,?)")
    .run(now,new Date(Date.now()+86400000).toISOString(),now);
  db.prepare("INSERT INTO routers(account_id,name,tunnel_index,tunnel_ip,created_at) VALUES(1,'example',2,'10.99.0.2',?)").run(now);
  return db;
}
test('4.3 migration preserves custom choices and does not enable revoked flags again',t=>{
  const db=fixture(t);
  db.exec("DELETE FROM feature_versions; UPDATE feature_plans SET flags='[]' WHERE id='trial'");
  const original=Object.keys(features).filter(k=>!Object.hasOwn(additions,k));
  db.prepare("UPDATE feature_plans SET flags=? WHERE id IN ('global','paid')").run(JSON.stringify(original));
  db.prepare("INSERT INTO feature_plans(id,name,days,cents,flags) VALUES('custom','Custom',30,5,?)").run(JSON.stringify(original));
  initPlans(db);
  const flags=id=>plans(db).find(p=>p.id===id).flags;
  assert.deepEqual(flags('custom'),original);
  assert.deepEqual(flags('trial'),[]);
  for (const k of Object.keys(additions)) assert.ok(flags('global').includes(k)&&flags('paid').includes(k));
  db.exec("UPDATE feature_plans SET flags='[]' WHERE id='global'");
  initPlans(db);
  assert.deepEqual(flags('global'),[]);
});
test('every add-on supports independent revocation without affecting the original tools',t=>{
  const db=fixture(t);
  const rules=Object.fromEntries(Object.keys(additions).map(k=>[k,{allow:false}]));
  db.prepare('INSERT INTO feature_overrides(account_id,rules) VALUES(1,?)').run(JSON.stringify(rules));
  const {allowed}=policy(db,1);
  assert.ok(allowed.includes('free') && allowed.includes('dhcp'));
  assert.ok(Object.keys(additions).every(k=>!allowed.includes(k)));
});
test('all add-on events are accepted, deduplicated and linked to a snapshot request',t=>{
  const db=fixture(t);
  const events=Object.keys(additions).flatMap(k=>['On','Off','Error'].map(s=>({id:randomUUID(),time:Date.now(),action:k+s,subscriber:''})));
  assert.equal(saveEvents(db,{id:1},events).stored,events.length);
  assert.equal(saveEvents(db,{id:1},events).stored,0);
  assert.equal(db.prepare('SELECT count(*) AS n FROM backup_requests WHERE router_id=1').get().n,1);
});
