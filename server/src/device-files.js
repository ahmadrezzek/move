// App imports share one encrypted store. Router-scheduled exports keep their existing
// disk-based history and diff policy. Separate legacy URLs only select the format.
import { encrypt, decrypt, nowIso, sha256 } from './util.js';

export function saveImport(db, cfg, account, body, binary) {
  const { serial, name } = body ?? {};
  if (typeof serial !== 'string' || typeof name !== 'string' ||
      !/^[a-z0-9_-][a-z0-9_.-]{0,99}$/i.test(name)) return null;
  const router = db.prepare('SELECT id FROM routers WHERE account_id=? AND serial=?').get(account,serial);
  if (!router) return null;
  const kind = binary ? body.kind : 'rsc';
  const source = binary ? body.source : 'router';
  let bytes;
  if (binary) {
    if (!['backup','ubnt'].includes(kind) || typeof source !== 'string' ||
        !/^[a-z0-9._:-]{1,128}$/i.test(source) || typeof body.data !== 'string' ||
        !body.data.length || body.data.length > 24 * 1024 * 1024) return null;
    bytes = Buffer.from(body.data,'base64');
    if (bytes.toString('base64') !== body.data || bytes.length > cfg.binBackupMaxBytes) return null;
  } else {
    if (typeof body.rsc !== 'string' || !body.rsc.trim() ||
        Buffer.byteLength(body.rsc) > Math.min(cfg.rscMaxBytes,4194304)) return null;
    bytes = Buffer.from(body.rsc);
  }
  const digest = sha256(bytes);
  const existing = db.prepare('SELECT id,digest FROM device_files WHERE router_id=? AND kind=? AND source=? AND digest=?')
    .get(router.id,kind,source,digest);
  if (existing) return existing;
  const reason = typeof body.reason === 'string' ? body.reason.slice(0,160) : 'manual';
  const keep = Math.max(1, Math.trunc(binary ? cfg.routerBackupKeepBinary : cfg.routerBackupKeep));
  db.exec('BEGIN IMMEDIATE');
  try {
    const {lastInsertRowid:id} = db.prepare(`INSERT INTO device_files
      (router_id,serial,name,kind,source,created,reason,digest,size,payload) VALUES(?,?,?,?,?,?,?,?,?,?)`)
      .run(router.id,serial,name,kind,source,nowIso(),reason,digest,bytes.length,encrypt(cfg.masterKey,bytes.toString('base64')));
    db.prepare(`DELETE FROM device_files WHERE id IN (SELECT id FROM device_files
      WHERE router_id=? AND kind=? ORDER BY id DESC LIMIT -1 OFFSET ?)`).run(router.id,kind,keep);
    db.exec('COMMIT');
    return {id,digest};
  } catch (e) { db.exec('ROLLBACK'); throw e; }
}

export function imports(db, account, binary) {
  return db.prepare(`SELECT f.id,f.serial,f.name,f.kind,f.source,f.created,f.reason,f.digest,f.size FROM device_files f
    JOIN routers r ON r.id=f.router_id WHERE r.account_id=? AND (f.kind!='rsc')=? ORDER BY f.id DESC`)
    .all(account,Number(binary));
}

export function readImport(db,cfg,account,id,binary) {
  const row=db.prepare(`SELECT f.* FROM device_files f JOIN routers r ON r.id=f.router_id
    WHERE r.account_id=? AND f.id=? AND (f.kind!='rsc')=?`).get(account,id,Number(binary));
  if (!row) return null;
  const bytes=Buffer.from(decrypt(cfg.masterKey,row.payload),'base64');
  if (sha256(bytes)!==row.digest) throw new Error('backup integrity failure');
  const suffix = binary ? (row.kind==='backup' ? '.backup' : '.cfg') : '';
  return {bytes,name:row.name+suffix,digest:row.digest};
}
