import { encrypt, decrypt, nowIso, sha256 } from './util.js';

export function saveFile(db, cfg, account, body) {
  const { serial, name, kind, data, source } = body ?? {};
  if (!['backup', 'ubnt'].includes(kind) || typeof name !== 'string' ||
      !/^[a-z0-9_-]{1,100}$/i.test(name) || typeof source !== 'string' ||
      !/^[a-z0-9._:-]{1,128}$/i.test(source) || typeof data !== 'string' ||
      !data.length || data.length > 24 * 1024 * 1024 || typeof serial !== 'string') return null;
  const router = db.prepare('SELECT id FROM routers WHERE account_id=? AND serial=?').get(account, serial);
  if (!router) return null;
  const bytes = Buffer.from(data, 'base64');
  if (bytes.toString('base64') !== data) return null;
  const digest = sha256(bytes);
  db.prepare(`INSERT OR IGNORE INTO device_files(router_id,serial,name,kind,source,created,digest,size,payload)
    VALUES(?,?,?,?,?,?,?,?,?)`).run(router.id, serial, name, kind, source, nowIso(), digest, bytes.length, encrypt(cfg.masterKey, data));
  return db.prepare('SELECT id,digest FROM device_files WHERE router_id=? AND digest=? AND name=? AND source=? AND kind=?')
    .get(router.id, digest, name, source, kind);
}

export function files(db, account) {
  return db.prepare(`SELECT f.id,f.serial,f.name,f.kind,f.source,f.created,f.digest,f.size FROM device_files f
    JOIN routers r ON r.id=f.router_id WHERE r.account_id=? ORDER BY f.id DESC`).all(account);
}

export function getFile(db, cfg, account, id) {
  const row = db.prepare(`SELECT f.* FROM device_files f JOIN routers r ON r.id=f.router_id
    WHERE r.account_id=? AND f.id=?`).get(account, id);
  if (!row) return null;
  const bytes = Buffer.from(decrypt(cfg.masterKey, row.payload), 'base64');
  if (sha256(bytes) !== row.digest) throw new Error('backup integrity failure');
  return { bytes, name: row.name + (row.kind === 'backup' ? '.backup' : '.cfg'), digest: row.digest };
}
