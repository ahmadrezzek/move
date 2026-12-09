import { encrypt, decrypt, nowIso, sha256 } from './util.js';

export function saveSnapshot(db, cfg, account, body) {
  const router = db.prepare('SELECT id FROM routers WHERE account_id=? AND serial=?').get(account, body.serial);
  if (!router) return null;
  if (typeof body.rsc !== 'string' || !body.rsc.trim() || Buffer.byteLength(body.rsc) > 4194304 ||
      !/^[\w.-]{1,100}$/.test(body.name) || typeof body.name !== 'string') return null;
  const digest = sha256(body.rsc);
  const reason = String(body.reason || 'manual').slice(0, 160);
  db.prepare('INSERT OR IGNORE INTO snapshots(router_id,name,created,reason,digest,payload) VALUES(?,?,?,?,?,?)')
    .run(router.id, body.name, nowIso(), reason, digest, encrypt(cfg.masterKey, body.rsc));
  return db.prepare('SELECT id FROM snapshots WHERE router_id=? AND name=? AND digest=?').get(router.id, body.name, digest);
}

export function history(db, account) {
  return db.prepare(`SELECT s.id,s.created,s.reason,s.name,s.digest,r.serial FROM snapshots s
    JOIN routers r ON r.id=s.router_id WHERE r.account_id=? ORDER BY s.id DESC`).all(account);
}

export function snapshot(db, cfg, account, id) {
  const row = db.prepare(`SELECT s.* FROM snapshots s JOIN routers r ON r.id=s.router_id
    WHERE r.account_id=? AND s.id=?`).get(account, id);
  if (!row) return null;
  return { name: row.name, rsc: decrypt(cfg.masterKey, row.payload) };
}

export async function revokePhones(db, wg, account) {
  const peers = db.prepare('SELECT public_key FROM vpn_peers WHERE account_id=?').all(account);
  for (const peer of peers) {
    await wg.removePeer({ publicKey: peer.public_key });
    db.prepare('DELETE FROM vpn_peers WHERE account_id=? AND public_key=?').run(account, peer.public_key);
  }
}

export async function expirePhones(db, wg) {
  const orphaned = db.prepare(`SELECT p.public_key FROM vpn_peers p LEFT JOIN devices d ON d.id=p.device_id
    WHERE p.device_id IS NOT NULL AND d.id IS NULL`).all();
  for (const row of orphaned) {
    try {
      await wg.removePeer({ publicKey: row.public_key });
      db.prepare('DELETE FROM vpn_peers WHERE public_key=?').run(row.public_key);
    } catch { console.error('VPN device removal pending'); }
  }
  const accounts = db.prepare(`SELECT DISTINCT p.account_id FROM vpn_peers p JOIN accounts a ON a.id=p.account_id
    WHERE a.disabled=1 OR NOT EXISTS (SELECT 1 FROM licences l WHERE l.account_id=a.id AND l.status='active' AND l.expires_at>?)
    OR NOT EXISTS (SELECT 1 FROM routers r WHERE r.account_id=a.id)`).all(nowIso());
  for (const row of accounts) {
    try { await revokePhones(db, wg, row.account_id); }
    catch { console.error('VPN revocation pending for account', row.account_id); }
  }
}

export async function eraseAccount(db, wg, account, actor) {
  // Disable before touching the hub. A failed remote removal leaves a retryable record.
  db.prepare('UPDATE accounts SET disabled=1 WHERE id=?').run(account);
  db.prepare(`INSERT OR IGNORE INTO deleted_devices(token_hash, deleted_at)
    SELECT token_hash, ? FROM devices WHERE account_id=?`).run(nowIso(), account);
  db.prepare('DELETE FROM devices WHERE account_id=?').run(account);
  await revokePhones(db, wg, account);
  const routers = db.prepare('SELECT public_key FROM routers WHERE account_id=?').all(account);
  for (const router of routers) {
    if (router.public_key) await wg.removePeer({ publicKey: router.public_key });
  }
  db.exec('BEGIN IMMEDIATE');
  try {
    db.prepare('DELETE FROM audit WHERE account_id=?').run(account);
    const result = db.prepare('DELETE FROM accounts WHERE id=?').run(account);
    if (result.changes) {
      db.prepare('INSERT INTO audit(at,actor,action,detail) VALUES(?,?,?,?)')
        .run(nowIso(), actor, 'account.delete', JSON.stringify({ account, routers: routers.length }));
    }
    db.exec('COMMIT');
  } catch (error) {
    db.exec('ROLLBACK');
    throw error;
  }
}
