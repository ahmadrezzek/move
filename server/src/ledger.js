import { createHmac } from 'node:crypto';
import { encrypt, decrypt } from './util.js';
import { policy } from './plans.js';

export function initLedger(db) {
  db.exec(`CREATE TABLE IF NOT EXISTS ledger_entries (
    cursor INTEGER PRIMARY KEY AUTOINCREMENT,
    router INTEGER NOT NULL REFERENCES routers(id) ON DELETE CASCADE,
    scope TEXT NOT NULL, book TEXT NOT NULL, pos INTEGER NOT NULL, movement TEXT NOT NULL, packed TEXT NOT NULL,
    UNIQUE(router,scope,book,pos), UNIQUE(router,scope,movement));
    CREATE INDEX IF NOT EXISTS ledger_page ON ledger_entries(router,scope,cursor);`);
}

const uuid = /^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/;
const date = x => typeof x==='string' && /^\d{4}-\d\d-\d\d$/.test(x) &&
  Number.isFinite(Date.parse(x)) && new Date(x).toISOString().slice(0,10)===x;
function valid(r) {
  if (!Array.isArray(r) || ![6,8].includes(r.length) || typeof r[0]!=='string' ||
      !uuid.test(r[0]) || !date(r[1]) || !r.slice(3,6).every(v=>Number.isSafeInteger(v)&&Math.abs(v)<=99999999999)) return false;
  if (r.length===8) return r[2]==='' && typeof r[6]==='string' && uuid.test(r[6]) &&
      typeof r[7]==='string' && r[7].trim().length>0 && r[7].length<=160 && !/[\x00-\x1f]/.test(r[7]);
  return r.slice(3).every(v=>v>=0) && (r[2]==='' ? r[3]===0 && r[4]>0 && r[5]===0 : date(r[2]) && r[2]>=r[1]);
}

// One immutable sequence per subscriber. Derive keys from the router identity and record location.
export function ledgerRequest(db,cfg,account,router,body) {
  const fail=(status,error)=>[status,{error}];
  const owner=db.prepare('SELECT serial FROM routers WHERE id=? AND account_id=?').get(router,account);
  if (!owner || !owner.serial || body?.serial!==owner.serial) return fail(404,'router mismatch');
  const flags=policy(db,account).allowed;
  if (!['billing','ledgerCloud'].every(f=>flags.includes(f))) return fail(403,'cloud billing disabled');
  const key=(book,pos)=>createHmac('sha256',Buffer.from(cfg.masterKey,'hex'))
    .update(JSON.stringify(['ledger-v1',account,router,owner.serial,book,pos])).digest('hex');
  const scope=key('scope',0);
  const decode=x=>JSON.parse(decrypt(key(x.book,x.pos),x.packed));
  if (body.restore!==undefined) {
    const k=body.restore, offset=body.offset;
    if (typeof k!=='string'||!uuid.test(k)||!Number.isSafeInteger(offset)||offset<0) return fail(400,'invalid position');
    const batch=db.prepare('SELECT * FROM ledger_entries WHERE router=? AND scope=? AND book=? AND pos>=? ORDER BY pos LIMIT 101')
      .all(router,scope,k,offset);
    return [200,{more:batch.length>100,rows:batch.slice(0,100).map(decode)}];
  }
  if (body.after!==undefined) {
    if (!Number.isSafeInteger(body.after)||body.after<0) return fail(400,'invalid cursor');
    const page=db.prepare('SELECT * FROM ledger_entries WHERE router=? AND scope=? AND cursor>? ORDER BY cursor LIMIT 101').all(router,scope,body.after);
    return [200,{more:page.length>100,items:page.slice(0,100).map(x=>[x.cursor,x.book,x.pos,decode(x)])}];
  }
  const {book,pos,rows}=body;
  if (typeof book!=='string'||!uuid.test(book)||!Number.isSafeInteger(pos)||pos<0||
      !Array.isArray(rows)||!rows.length||rows.length>100||!rows.every(valid)) return fail(400,'invalid ledger batch');
  db.exec('BEGIN IMMEDIATE');
  try {
    const all=db.prepare('SELECT * FROM ledger_entries WHERE router=? AND scope=? AND book=? ORDER BY pos').all(router,scope,book).map(decode);
    const reject=(status,error)=>{db.exec('ROLLBACK');return fail(status,error);};
    if(pos>all.length) return reject(409,'missing entries');
    let balance=all.reduce((n,r)=>n+r[3]-r[4],0);
    let end=all.findLast(r=>r[2])?.[2]??'';
    for(const [index,r] of rows.entries()) {
      const seq=pos+index;
      if(seq<all.length) {
        if(JSON.stringify(all[seq])!==JSON.stringify(r)) return reject(409,'ledger conflict');
        continue;
      }
      if(db.prepare('SELECT 1 FROM ledger_entries WHERE router=? AND scope=? AND movement=?').get(router,scope,r[0]))
        return reject(409,'duplicate movement');
      if(r.length===8) {
        if(!flags.includes('ledgerCorrect')) return reject(403,'corrections disabled');
        const original=all.find(x=>x[0]===r[6] && x.length===6);
        if(!original||all.some(x=>x[6]===r[6])||![3,4,5].every(i=>r[i]===-original[i]))
          return reject(400,'invalid reversal');
      } else if (r[2]) {
        if(r[2]<=end) return reject(409,'expiry conflict');
        end=r[2];
      }
      balance+=r[3]-r[4];
      if(balance<0 || !Number.isSafeInteger(balance)) return reject(400,'invalid balance');
      db.prepare('INSERT INTO ledger_entries(router,scope,book,pos,movement,packed) VALUES(?,?,?,?,?,?)')
        .run(router,scope,book,seq,r[0],encrypt(key(book,seq),JSON.stringify(r)));
      all.push(r);
    }
    db.exec('COMMIT');
    return [200,{accepted:pos+rows.length}];
  } catch(e) {db.exec('ROLLBACK');throw e;}
}
