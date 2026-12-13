import { policy } from './plans.js';
/**
 * Who may use the phone VPN, and keeping the hub in step with that.
 *
 * A phone may be on the hub only while its account is entitled: not disabled, and holding an active licence that has
 * not expired. When the account stops being entitled the phone's WireGuard peer is removed from the hub; when it is
 * entitled again the peer is put back with the same address, so the app does not have to do anything.
 *
 * With WG_FIREWALL=1 the server also writes, in the hub's "aramtek-vpn" chain, one accept rule for each phone and
 * each router of the SAME account, and no others. Together with the hub's own rule that drops traffic going from the
 * VPN interface back out of it (deploy/hub-firewall.rsc), a phone can reach its owner's routers and nothing else.
 *
 * The database is the truth. `sync(accountId)` makes the hub match it and is safe to repeat; `sweep()` finds
 * accounts whose state has changed (an expired licence, a changed router list) and syncs only those, so a quiet
 * system makes no calls to the hub. `reconcile()` runs once at start-up and rewrites everything.
 */
import {generateKeyPairSync} from 'node:crypto';
import {encrypt, decrypt, nowIso, tunnelIpFor } from './util.js';

const FIRST_INDEX = 2; // index 1 would be the hub's own address
const LAST_INDEX = 251;

export function createVpnAccess(db, cfg, wg, log = console) {
  const queues = new Map(); // accountId -> promise: one change at a time per account
  const pending = new Set();
  let timer = null;
  let sweeping = false;

  const audit = (accountId, action, detail) =>
    db.prepare('INSERT INTO audit (at, account_id, actor, action, detail) VALUES (?, ?, ?, ?, ?)').run(nowIso(), accountId, 'system', action, detail ?? null);

  /** Not disabled, activated, and holding an active licence that has not run out. */
  function entitled(accountId) {
    const a = db.prepare('SELECT disabled, activated_at FROM accounts WHERE id = ?').get(accountId);
    if (!a || a.disabled || !a.activated_at) return false;
    return policy(db,accountId).allowed.includes('vpn');
  }

  const routerAddresses = (accountId) =>
    db.prepare('SELECT tunnel_ip FROM routers WHERE account_id = ? ORDER BY id').all(accountId).map((r) => r.tunnel_ip);

  /** The lowest free phone address, or null when the range is full. Never reuses an address that is in use. */
  function allocate() {
    const used = new Set(db.prepare('SELECT tunnel_ip FROM vpn_peers').all().map((r) => r.tunnel_ip));
    for (let i = FIRST_INDEX; i <= LAST_INDEX; i++) {
      const ip = tunnelIpFor(cfg.vpnBase, i);
      if (!used.has(ip)) return ip;
    }
    return null;
  }

  const comment = (accountId, email) => `phone ${email ?? accountId}`;

  /** Runs `fn` after any earlier change for the same account has finished. */
  function queued(accountId, fn) {
    const run = (queues.get(accountId) ?? Promise.resolve()).catch(() => {}).then(fn);
    queues.set(accountId, run);
    run.finally(() => { if (queues.get(accountId) === run) queues.delete(accountId); }).catch(() => {});
    return run;
  }

  const orphaned = peer => peer.device_id != null &&
    !db.prepare('SELECT 1 FROM devices WHERE id=? AND account_id=?').get(peer.device_id,peer.account_id);

  async function dropPhone(peer) {
    if (cfg.wgFirewall) await wg.setAccess({from:peer.tunnel_ip,to:[]});
    await wg.removePeer({publicKey:peer.public_key});
    db.prepare('DELETE FROM vpn_peers WHERE id=?').run(peer.id);
    audit(peer.account_id,'vpn.disconnect',peer.tunnel_ip);
  }

  async function syncNow(accountId, { force = false } = {}) {
    const ok = entitled(accountId);
    const email = db.prepare('SELECT email FROM accounts WHERE id = ?').get(accountId)?.email;
    const routers = ok ? routerAddresses(accountId) : [];
    const sig = routers.join(',');
    const peers = db.prepare('SELECT * FROM vpn_peers WHERE account_id = ? ORDER BY id').all(accountId);
    let failures = 0;
    for (const p of peers) {
      try {
        if (orphaned(p)) { await dropPhone(p); continue; }
        if (ok) {
          if (force || !p.on_hub) {
            await wg.addPeer({ phone: true, publicKey: p.public_key, tunnelIp: p.tunnel_ip, comment: comment(accountId, email) });
            db.prepare('UPDATE vpn_peers SET on_hub = 1, access_sig = NULL WHERE id = ?').run(p.id);
            if (!p.on_hub) audit(accountId, 'vpn.grant', p.tunnel_ip);
          }
          if (cfg.wgFirewall && (force || !p.on_hub || p.access_sig !== sig)) {
            await wg.setAccess({ from: p.tunnel_ip, to: routers });
            db.prepare('UPDATE vpn_peers SET access_sig = ? WHERE id = ?').run(sig, p.id);
          }
        } else {
          // Take the firewall rules away first, so that if removing the peer fails the phone still reaches nothing.
          if (cfg.wgFirewall && (force || p.access_sig !== '')) {
            await wg.setAccess({ from: p.tunnel_ip, to: [] });
            db.prepare("UPDATE vpn_peers SET access_sig = '' WHERE id = ?").run(p.id);
          }
          if (force || p.on_hub) {
            await wg.removePeer({ publicKey: p.public_key });
            db.prepare('UPDATE vpn_peers SET on_hub = 0 WHERE id = ?').run(p.id);
            if (p.on_hub) audit(accountId, 'vpn.revoke', p.tunnel_ip);
          }
        }
      } catch (e) {
        failures++;
        // Leave the state as it was, so the next sweep tries again. A failed removal is retried every sweep.
        if (ok && force) db.prepare('UPDATE vpn_peers SET on_hub = 0, access_sig = NULL WHERE id = ?').run(p.id);
        if (!ok && force) db.prepare('UPDATE vpn_peers SET on_hub = 1, access_sig = NULL WHERE id = ?').run(p.id);
        log.error?.(`vpn: could not update the hub for phone ${p.tunnel_ip} (account ${accountId}): ${e.message}`);
      }
    }
    return { entitled: ok, phones: peers.length, failures };
  }

  const sync = (accountId, opts) => queued(accountId, () => syncNow(accountId, opts));

  /** Start a sync in the background (for request handlers). Use idle() to wait for them in tests. */
  function syncSoon(accountId) {
    const p = sync(accountId).catch((e) => log.error?.(`vpn: sync failed for account ${accountId}: ${e.message}`));
    pending.add(p);
    p.finally(() => pending.delete(p));
    return p;
  }
  const idle = async () => { while (pending.size) await Promise.all([...pending]); };

  /** Registers a phone's public key, or returns the address it already has. */
  function register(account, publicKey, deviceId=null, managed=false) {
    return queued(account.id, async () => {
      if (deviceId && !db.prepare('SELECT 1 FROM devices WHERE id=? AND account_id=?').get(deviceId,account.id))
        return {status:401,error:'device revoked'};
      let secret;
      if (managed) {
        const saved=db.prepare('SELECT public_key,secret_enc FROM vpn_peers WHERE account_id=? AND device_id=? AND secret_enc IS NOT NULL').get(account.id,deviceId);
        if (saved) {
          publicKey=saved.public_key;
          secret=decrypt(cfg.masterKey,saved.secret_enc);
        } else {
          const pair=generateKeyPairSync('x25519');
          secret=Buffer.from(pair.privateKey.export({format:'jwk'}).d,'base64url').toString('base64');
          publicKey=Buffer.from(pair.publicKey.export({format:'jwk'}).x,'base64url').toString('base64');
        }
      }
      const result=await registerNow(account,publicKey,deviceId,secret);
      if (!result.error && secret) result.private_key=secret;
      return result;
    });
  }

  function disconnect(accountId, deviceId) {
    return queued(accountId, async () => {
      for (const peer of db.prepare('SELECT * FROM vpn_peers WHERE account_id=? AND device_id=?').all(accountId,deviceId)) {
        await dropPhone(peer);
      }
    });
  }
  async function registerNow(account, publicKey, deviceId, secret) {
    if (db.prepare("SELECT 1 FROM routers WHERE public_key=? UNION SELECT 1 FROM setup_pending WHERE public_key=?").get(publicKey, publicKey)) return { status: 409, error: "key already registered" };
    const existing = db.prepare('SELECT * FROM vpn_peers WHERE public_key = ?').get(publicKey);
    if (existing && (existing.account_id !== account.id || (existing.device_id && existing.device_id !== deviceId))) return { status: 409, error: 'key already registered' };
    if (!entitled(account.id)) return { status: 403, error: 'no active licence for this account' };

    if (!existing) {
      const tunnelIp = allocate();
      if (!tunnelIp) return { status: 503, error: 'no VPN addresses left' };
      db.prepare('INSERT INTO vpn_peers (account_id, public_key, tunnel_ip, created_at, on_hub, access_sig, device_id, secret_enc) VALUES (?, ?, ?, ?, 0, NULL, ?, ?)')
        .run(account.id, publicKey, tunnelIp, nowIso(), deviceId, secret ? encrypt(cfg.masterKey,secret) : null);
      try {
        await wg.addPeer({ phone: true, publicKey, tunnelIp, comment: comment(account.id, account.email) });
      } catch (e) {
        db.prepare('DELETE FROM vpn_peers WHERE public_key = ?').run(publicKey);
        return { status: 502, error: 'could not register the phone with the hub, try again' };
      }
      db.prepare('UPDATE vpn_peers SET on_hub = 1 WHERE public_key = ?').run(publicKey);
      audit(account.id, 'vpn.register', tunnelIp);
      // Routers may already exist: write this phone's rules now. A failure here is retried by the next sweep.
      await syncNow(account.id).catch((e) => log.error?.(`vpn: ${e.message}`));
      return { status: 200, tunnelIp };
    }

    // Known phone: bring the hub back in step (it may have been revoked), but never fail an existing phone over it.
    const r = await syncNow(account.id).catch((e) => ({ failures: 1, error: e.message }));
    if (!existing.on_hub && r.failures) return { status: 502, error: 'could not register the phone with the hub, try again' };
    return { status: 200, tunnelIp: existing.tunnel_ip };
  }

  /** Looks for accounts whose phones are not in the state they should be, and syncs only those. */
  async function sweep() {
    if (sweeping) return { synced: 0 };
    sweeping = true;
    try {
      const accounts = db.prepare('SELECT DISTINCT account_id FROM vpn_peers').all().map((r) => r.account_id);
      let synced = 0;
      for (const accountId of accounts) {
        const ok = entitled(accountId);
        const sig = ok ? routerAddresses(accountId).join(',') : '';
        const peers = db.prepare('SELECT account_id, device_id, on_hub, access_sig FROM vpn_peers WHERE account_id = ?').all(accountId);
        const stale = peers.some((p) => orphaned(p) || (ok !== !!p.on_hub) || (cfg.wgFirewall && p.access_sig !== sig));
        if (!stale) continue;
        synced++;
        await sync(accountId).catch((e) => log.error?.(`vpn: sync failed for account ${accountId}: ${e.message}`));
      }
      return { synced };
    } finally { sweeping = false; }
  }

  /** Rewrites the hub from the database, for every account with a phone. Run once when the server starts. */
  async function reconcile() {
    const accounts = db.prepare('SELECT DISTINCT account_id FROM vpn_peers').all().map((r) => r.account_id);
    let failures = 0;
    for (const accountId of accounts) failures += (await sync(accountId, { force: true })).failures;
    return { accounts: accounts.length, failures };
  }

  function start() {
    if (timer) return;
    reconcile().catch((e) => log.error?.(`vpn: start-up reconcile failed: ${e.message}`));
    timer = setInterval(() => { sweep().catch((e) => log.error?.(`vpn: sweep failed: ${e.message}`)); }, cfg.vpnSweepSeconds * 1000);
    timer.unref();
  }
  function stop() { if (timer) clearInterval(timer); timer = null; }

  return { entitled, allocate, register, disconnect, sync, syncSoon, sweep, reconcile, start, stop, idle };
}
