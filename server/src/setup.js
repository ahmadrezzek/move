import { encrypt, nowIso, sha256, token } from './util.js';
import { setupTasks } from './routeros-script.js';

export function setupRoutes(db, cfg, hub, audit) {
  const busy = new Set();
  return async function setup(account, id, action, body, reply) {
    const fail = (status, error) => reply(status, { error });
    const r = db.prepare('SELECT * FROM routers WHERE id=? AND account_id=?').get(id, account.id);
    if (!r) return fail(404, 'router not found');
    if (busy.has(id)) return fail(409, 'setup in progress');
    const licensed = db.prepare("SELECT id FROM licences WHERE account_id=? AND status='active' AND expires_at>?").get(account.id, nowIso());
    if (!licensed && action !== 'abort') return fail(403, 'licence expired');
    if (!/^[a-f0-9]{32}$/.test(body?.attempt ?? '') || typeof body.attempt !== 'string') return fail(400, 'invalid attempt');
    const attempt = sha256(body.attempt);
    const pending = db.prepare('SELECT * FROM setup_pending WHERE router_id=?').get(id);
    if (action === 'status') return reply(200, { confirmed: !!r.enrolled_at && !pending,
      pending: pending?.attempt === attempt, heartbeat: !!r.last_seen });
    if (action !== 'start' && pending?.attempt !== attempt) return fail(409, 'no matching setup');
    busy.add(id);
    try {
      if (action === 'abort') {
        await hub.removePeer({ publicKey: pending.public_key });
        db.prepare('UPDATE routers SET router_token_hash=NULL, last_seen=NULL WHERE id=?').run(id);
        db.prepare('DELETE FROM setup_pending WHERE router_id=?').run(id);
        audit(account.id, 'app', 'setup.abort', r.serial);
        return reply(200, { aborted: true });
      }
      if (action === 'finish') {
        if (!r.last_seen) return fail(409, 'waiting for router heartbeat');
        db.exec('BEGIN IMMEDIATE');
        try {
          db.prepare("UPDATE routers SET public_key=?,enrolled_at=?,api_user=?,api_password_enc=?,api_scheme='https',api_port=? WHERE id=?")
            .run(pending.public_key, nowIso(), pending.api_user, pending.api_password_enc, pending.port, id);
          db.prepare('DELETE FROM setup_pending WHERE router_id=?').run(id);
          audit(account.id, 'app', 'setup.finish', r.serial);
          db.exec('COMMIT');
        } catch (e) { db.exec('ROLLBACK'); throw e; }
        return reply(200, { confirmed: true });
      }
      if (action !== 'start') return fail(404, 'not found');
      if (pending || r.public_key || r.enrolled_at || r.router_token_hash) return fail(409, 'router already configured');
      const { public_key: key, api_user: user, api_password: pass, port } = body;
      if (typeof key !== 'string' || !/^[A-Za-z0-9+/]{43}=$/.test(key) ||
          user !== 'aram-srv-' + body.attempt.slice(0, 10) ||
          typeof pass !== 'string' || !/^[a-f0-9]{48}$/.test(pass) ||
          !Number.isInteger(port) || port < 1 || port > 65535) return fail(400, 'invalid setup fields');
      if (db.prepare('SELECT 1 FROM routers WHERE public_key=? UNION SELECT 1 FROM vpn_peers WHERE public_key=? UNION SELECT 1 FROM setup_pending WHERE public_key=?').get(key,key,key)
          || key === cfg.wgServerPublicKey) return fail(409, 'key already registered');
      if (!cfg.wgServerPublicKey || !cfg.publicUrl.startsWith('https://') || cfg.publicUrl.includes('example.com')) return fail(503, 'enrollment unavailable');
      const bearer = token(32);
      const tasks = setupTasks(cfg.publicUrl, id, bearer);
      db.prepare('INSERT INTO setup_pending(router_id,attempt,public_key,api_user,api_password_enc,port) VALUES (?,?,?,?,?,?)')
        .run(id, attempt, key, user, encrypt(cfg.masterKey, pass), port);
      db.prepare('UPDATE routers SET enroll_hash=NULL,enroll_expires=NULL,last_seen=NULL WHERE id=?').run(id);
      await hub.addPeer({ publicKey: key, tunnelIp: r.tunnel_ip, comment: 'router #' + id });
      db.prepare('UPDATE routers SET router_token_hash=? WHERE id=?').run(sha256(bearer), id);
      audit(account.id, 'app', 'setup.start', r.serial);
      return reply(200, { tasks, server_public_key: cfg.wgServerPublicKey, endpoint: cfg.wgEndpoint,
        endpoint_port: cfg.wgPort, address: r.tunnel_ip, allowed_ips: cfg.tunnelBase + '/16' });
    } catch {
      return fail(503, 'setup could not complete');
    } finally { busy.delete(id); }
  };
}
