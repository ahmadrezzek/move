import {sha256,token} from './util.js';
import {policy} from './plans.js';
import {isIPv4} from 'node:net';

const minute=60000, day=1440;
export function initHealth(db) {
  db.exec(`CREATE TABLE IF NOT EXISTS probe_keys(
    router INTEGER PRIMARY KEY REFERENCES routers(id) ON DELETE CASCADE,
    digest TEXT, pending TEXT, deadline INTEGER, target TEXT, next_target TEXT);
    CREATE TABLE IF NOT EXISTS probes(
    router INTEGER REFERENCES routers(id) ON DELETE CASCADE, slot INTEGER, target TEXT, sample TEXT,
    PRIMARY KEY(router,slot)) WITHOUT ROWID;
    CREATE INDEX IF NOT EXISTS probe_age ON probes(slot);
    CREATE TABLE IF NOT EXISTS probe_daily(
    router INTEGER REFERENCES routers(id) ON DELETE CASCADE, date INTEGER, destination INTEGER, label TEXT,
    sent INTEGER, received INTEGER, total INTEGER, PRIMARY KEY(router,date,destination,label)) WITHOUT ROWID;
    CREATE INDEX IF NOT EXISTS daily_age ON probe_daily(date);
    CREATE TRIGGER IF NOT EXISTS clear_probes_on_replace AFTER UPDATE OF serial ON routers
    WHEN OLD.serial IS NOT NEW.serial BEGIN
      DELETE FROM probe_keys WHERE router=NEW.id;
      DELETE FROM probes WHERE router=NEW.id;
      DELETE FROM probe_daily WHERE router=NEW.id;
    END;`);
}
export function prune(db,now=Date.now()) {
  const slot=Math.floor(now/minute);
  db.prepare('DELETE FROM probes WHERE slot<=?').run(slot-day);
  db.prepare('DELETE FROM probe_daily WHERE date<=?').run(Math.floor(slot/day)-30);
}
const validHost = s => typeof s==='string' && (s==='' || isIPv4(s) ||
  (s.length<=253 && /^[a-z]{2,63}$/.test(s.split('.').at(-1)) &&
    s.includes('.') && s.split('.').every(part=>/^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$/.test(part))));

export function probeScript(url,id,key,target) {
  if(!/^https:\/\/[a-z0-9.-]+$/i.test(url) || !Number.isSafeInteger(id) || !/^[A-Za-z0-9_-]+$/.test(key) || !validHost(target)) throw Error('invalid probe configuration');
  // The scheduler contains only a write-only telemetry credential, never a device or enrolment token.
  return [
    ':local probe do={',
    '  :local dst $1; :local got 0; :local sumUs 0; :local sentCount 0',
    '  :if ([:len $dst] = 0) do={ :return "0,0,0" }',
    '  :do {',
    '    :foreach result in=[/ping address=$dst count=4 interval=500ms as-value] do={',
    '      :set sentCount ($sentCount + 1)',
    '      :if ([:typeof ($result->"time")] = "time") do={',
    '        :set got ($got + 1); :set sumUs ($sumUs + ([:tonsec ($result->"time")] / 1000))',
    '      }',
    '    }',
    '  } on-error={ :return "0,0,0" }',
    '  :return ($sentCount . "," . $got . "," . $sumUs)',
    '}',
    ':local gw ""',
    ':do { :foreach routeId in=[/ip route find where active=yes and dst-address="0.0.0.0/0" and routing-table="main"] do={',
    '  :local hop [:tostr [/ip route get $routeId immediate-gw]]; :local pos [:find $hop "%"]',
    '  :if ([:typeof $pos] = "num") do={ :set hop [:pick $hop 0 $pos] }',
    '  :if (([:len $gw] = 0) && ([:typeof [:toip $hop]] = "ip")) do={ :set gw $hop }',
    '} } on-error={ :set gw "" }',
    `:local sample ([$probe "8.8.8.8"] . ";" . [$probe "${new URL(url).hostname}"] . ";" . [$probe $gw] . ";" . [$probe "${target}"])`,
    ':global aramHealthBuffer; :global aramHealthEdition',
    `:if ($aramHealthEdition != "${sha256(key).slice(0,16)}") do={ :set aramHealthBuffer ""; :set aramHealthEdition "${sha256(key).slice(0,16)}" }`,
    ':local stamp ([:tonsec [/system resource get uptime]] / 1000000000)',
    ':local frame ($stamp . ":" . $sample)',
    ':if ([:len $aramHealthBuffer] > 0) do={ :set frame ($frame . "|" . $aramHealthBuffer) }',
    ':local keep ""; :local entries 0',
    ':while (([:len $frame] > 0) && ($entries < 12)) do={',
    '  :local sep [:find $frame "|"]; :if ([:typeof $sep] != "num") do={ :set sep [:len $frame] }',
    '  :if ($entries > 0) do={ :set keep ($keep . "|") }',
    '  :set keep ($keep . [:pick $frame 0 $sep]); :set entries ($entries + 1)',
    '  :if ($sep < [:len $frame]) do={ :set frame [:pick $frame ($sep+1) [:len $frame]] } else={ :set frame "" }',
    '}',
    ':set aramHealthBuffer $keep',
    ':local payload ("{\\"batch\\":\\"" . $keep . "\\"}")',
    `/tool fetch url="${url}/routers/${id}/health/sample" http-method=post http-header-field="Authorization: Bearer ${key},Content-Type: application/json" http-data=$payload output=none check-certificate=yes`,
    ':set aramHealthBuffer ""'
  ].join('\n');
}

export function history(db,id,now=Date.now()) {
  const slot=Math.floor(now/minute);
  const key=db.prepare('SELECT digest IS NOT NULL AS enabled, target, deadline FROM probe_keys WHERE router=?').get(id);
  const samples=db.prepare('SELECT slot,target,sample FROM probes WHERE router=? AND slot>? ORDER BY slot DESC').all(id,slot-day);
  const daily=db.prepare('SELECT * FROM probe_daily WHERE router=? AND date>? ORDER BY date DESC,destination').all(id,Math.floor(slot/day)-30);
  const rows=samples.map(r=>({at:r.slot*minute,target:r.target,values:JSON.parse(r.sample).map(([n,got,total])=>
    n ? {loss:Math.round(100*(n-got)/n),ms:got?Math.round(total/got/100)/10:null} : null)}));
  return {enabled:!!key?.enabled,pending:key?.deadline>now,target:key?.target??'',count:rows.length,
    stale:!rows.length || now-rows[0].at>180000, rows, daily:daily.map(r=>({
      at:r.date*day*minute,destination:r.destination,label:r.label,sent:r.sent,
      loss:Math.round((r.sent-r.received)*100/r.sent),ms:r.received?Math.round(r.total/r.received/100)/10:null
    }))};
}

export function healthRequest(db,cfg,id,action,body,auth,account,audit,now=Date.now()) {
  const fail=(status,error)=>[status,{error}];
  const router=db.prepare('SELECT r.account_id,r.serial,a.disabled FROM routers r JOIN accounts a ON r.account_id=a.id WHERE r.id=?').get(id);
  if(!router || (action!=='sample' && account?.id!==router.account_id)) return fail(404,'not found');
  if(action==='stop') {
    db.prepare('DELETE FROM probe_keys WHERE router=?').run(id);
    audit(router.account_id,'app','health.stop',router.serial);
    return [200,{stopped:true}];
  }
  if(router.disabled || !policy(db,router.account_id).allowed.includes('health')) return fail(403,'feature disabled');
  if(action==='history') return [200,history(db,id,now)];
  if(action==='start') {
    if(!validHost(body?.target) || body.serial!==router.serial) return fail(400,'invalid target or serial');
    if(!/^https:\/\/[a-z0-9.-]+$/i.test(cfg.publicUrl) || cfg.publicUrl.includes('example.com')) return fail(503,'configure HTTPS first');
    const raw=token(32), source=probeScript(cfg.publicUrl,id,raw,body.target);
    db.prepare(`INSERT INTO probe_keys(router,pending,deadline,next_target) VALUES(?,?,?,?)
      ON CONFLICT(router) DO UPDATE SET pending=excluded.pending,deadline=excluded.deadline,next_target=excluded.next_target`)
      .run(id,sha256(raw),now+10*minute,body.target);
    audit(router.account_id,'app','health.prepare',router.serial);
    return [200,{source}];
  }
  if(action!=='sample') return fail(404,'not found');
  const key=db.prepare('SELECT * FROM probe_keys WHERE router=?').get(id);
  const hash=sha256(auth.startsWith('Bearer ')?auth.slice(7):'');
  const pending=key && key.deadline>now && key.pending===hash;
  if(!pending && key?.digest!==hash) return fail(401,'invalid monitor token');
  const target=pending?key.next_target:key.target;
  const frames=typeof body?.batch==='string' ? body.batch.split('|') : ['0:'+body?.sample];
  if(frames.length>12) return fail(400,'too many samples');
  const readings=[];
  let latest,previous;
  for(const frame of frames) {
    const match=/^([0-9]{1,10}):((?:[0-4],[0-4],[0-9]{1,8};){3}[0-4],[0-4],[0-9]{1,8})$/.exec(frame);
    if(!match) return fail(400,'invalid measurements');
    const uptime=Number(match[1]);
    latest ??= uptime;
    if(previous !== undefined && uptime>=previous) return fail(400,'invalid order');
    previous=uptime;
    const values=match[2].split(';').map(v=>v.split(',').map(Number));
    if(values.some(([n,got,total])=>got>n || total>got*10000000) || (!target && values[3][0])) return fail(400,'invalid counters');
    const age=Math.round((latest-uptime)/60);
    if(age<day) readings.push({slot:Math.floor(now/minute)-age,values});
  }
  db.exec('BEGIN IMMEDIATE');
  try {
    if(pending) {
      db.prepare('UPDATE probe_keys SET digest=pending,target=next_target,pending=NULL,deadline=NULL,next_target=NULL WHERE router=?').run(id);
      audit(router.account_id,'router','health.started',router.serial);
    }
    let stored=0;
    for(const {slot,values} of readings) {
      const inserted=db.prepare('INSERT OR IGNORE INTO probes VALUES(?,?,?,?)').run(id,slot,target,JSON.stringify(values));
      if(inserted.changes) values.forEach(([n,got,total],i)=>{
        if(n) db.prepare(`INSERT INTO probe_daily VALUES(?,?,?,?,?,?,?) ON CONFLICT(router,date,destination,label)
          DO UPDATE SET sent=sent+excluded.sent,received=received+excluded.received,total=total+excluded.total`)
          .run(id,Math.floor(slot/day),i,i===3?target:'',n,got,total);
      });
      stored+=inserted.changes;
    }
    db.exec('COMMIT');
    return [200,{stored:stored>0,accepted:stored}];
  } catch(e) {db.exec('ROLLBACK');throw e;}
}
