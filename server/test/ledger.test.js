import test from 'node:test';
import assert from 'node:assert/strict';
import {openDb} from '../src/db.js';
function fixture(t){
  const db=openDb(':memory:');
  t.after(()=>db.close());
  const now=new Date().toISOString();
  db.prepare('INSERT INTO accounts(email,phone,password_hash,created_at,activated_at) VALUES(?,?,?,?,?)').run('demo@example.org','123','none',now,now);
  db.prepare("INSERT INTO licences(account_id,plan,status,starts_at,expires_at,created_at) VALUES(1,'trial','active',?,?,?)").run(now,new Date(Date.now()+86400000).toISOString(),now);
  db.prepare("INSERT INTO routers(account_id,name,tunnel_index,tunnel_ip,created_at,serial) VALUES(1,'a',2,'10.99.0.2',?,'ABCDEF')").run(now);
  return db;
}
import {randomUUID} from 'node:crypto';
import {ledgerRequest} from '../src/ledger.js';
const cfg={masterKey:'AB'.repeat(32)};
const book=randomUUID(), day='2026-12-13';
const sale=[randomUUID(),day,'2027-01-12',2000,1000,500];
const pay=[randomUUID(),day,'',0,300,0];
const undo=[randomUUID(),day,'',0,-300,0,pay[0],'wrong amount'];
const request=(db,body,account=1)=>ledgerRequest(db,cfg,account,1,{serial:'ABCDEF',book,pos:0,...body});
test('encrypted, repeatable, paginated, scoped to owner and serial',t=>{
 const db=fixture(t);
 const rows=[sale,pay,undo];
 for (let i=0;i<2;i++) assert.equal(request(db,{rows})[1].accepted,3);
 assert.equal(request(db,{after:0},2)[0],404);
 assert.equal(request(db,{serial:'OTHER',after:0})[0],404);
 assert.deepEqual(request(db,{after:0})[1].items.map(x=>x[3]),rows);
 assert.equal(request(db,{after:2})[1].items.length,1);
 assert.ok(!db.prepare('SELECT packed FROM ledger_entries').all().some(x=>/wrong amount|2026-/.test(x.packed)));
 db.exec("UPDATE routers SET serial='OTHER'");
 assert.equal(request(db,{after:0,serial:'OTHER'})[1].items.length,0);
 db.exec("DELETE FROM accounts");
 assert.equal(db.prepare('SELECT count(*) n FROM ledger_entries').get().n,0);
});
test('rejects conflicts, overpayment, duplicate reversals and invalid batches atomically',t=>{
 const db=fixture(t);
 assert.equal(request(db,{rows:[sale,pay,pay]})[0],409);
 assert.equal(request(db,{after:0})[1].items.length,0);
 assert.equal(request(db,{rows:[sale,pay]})[0],200);
 assert.equal(request(db,{rows:[pay]})[0],409);
 assert.equal(request(db,{pos:2,rows:[[randomUUID(),day,'',0,701,0]]})[0],400);
 assert.equal(request(db,{pos:2,rows:[undo]})[0],200);
 assert.equal(request(db,{pos:3,rows:[[randomUUID(),...undo.slice(1)]]})[0],400);
 assert.equal(request(db,{pos:3,rows:[[randomUUID(),day,'',0,-1,0]]})[0],400);
});
test('plan permission and tamper checks',t=>{
 const db=fixture(t);
 request(db,{rows:[sale,pay]});
 db.exec("UPDATE feature_plans SET flags='[\"billing\",\"ledgerCloud\"]' WHERE id='trial'");
 assert.equal(request(db,{pos:2,rows:[undo]})[0],403);
 db.exec("UPDATE ledger_entries SET packed='broken'");
 assert.throws(()=>request(db,{after:0}));
 db.exec("UPDATE feature_plans SET flags='[]' WHERE id='global'");
 assert.equal(request(db,{after:0})[0],403);
});
test('101 entries restore in order across page boundaries and a lost response is safe to retry',t=>{
 const db=fixture(t);
 const rows=[sale,...Array.from({length:99},()=>[randomUUID(),day,'',0,1,0])];
 assert.equal(request(db,{rows})[1].accepted,100);
 const tail=[randomUUID(),day,'',0,2,0];
 assert.equal(request(db,{rows:[rows[99],tail],pos:99})[1].accepted,101);
 const first=request(db,{after:0})[1];
 assert.equal(first.more,true);
 assert.equal(first.items.length,100);
 assert.deepEqual(request(db,{after:first.items.at(-1)[0]})[1].items[0][3],tail);
 assert.deepEqual(request(db,{restore:book,offset:100})[1],{more:false,rows:[tail]});
});
