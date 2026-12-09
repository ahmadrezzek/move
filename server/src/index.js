/**
 * Entry point: load config, open database, wire up WireGuard adapter, start the HTTP server.
 * Run with: node src/index.js
 */
import { loadConfig } from './config.js';
import { openDb } from './db.js';
import { createAdapter } from './wg.js';
import { createApp } from './app.js';

import { expirePhones } from './network.js';

const cfg = loadConfig();
const db = openDb(cfg.dbPath);
const wg = createAdapter(cfg);
const server = createApp(db, cfg, wg);

async function checkExpiry() {
  try { await expirePhones(db, wg); }
  finally { setTimeout(checkExpiry, 15000).unref(); }
}
await checkExpiry();
if (cfg.wgAdapter === 'linux') {
  const routers = db.prepare('SELECT * FROM routers WHERE public_key IS NOT NULL').all();
  for (const router of routers) {
    await wg.addPeer({ publicKey: router.public_key, tunnelIp: router.tunnel_ip, serial: router.serial });
  }
  const phones = db.prepare(`SELECT p.* FROM vpn_peers p JOIN accounts a ON a.id=p.account_id
    JOIN devices d ON d.id=p.device_id WHERE a.disabled=0 AND EXISTS
    (SELECT 1 FROM licences l WHERE l.account_id=a.id AND l.status='active' AND l.expires_at>?)`).all(new Date().toISOString());
  for (const phone of phones) {
    const router = routers.find(row => row.account_id === phone.account_id);
    if (router) await wg.addPeer({ publicKey: phone.public_key, tunnelIp: phone.tunnel_ip, router });
  }
}

server.listen(cfg.port, cfg.host, () => {
  console.log(`ISP manager server listening on http://${cfg.host}:${cfg.port}`);
  if (process.env.NODE_ENV !== 'production') {
    console.log('⚠  Running in development mode. Set NODE_ENV=production for a real deployment.');
  }
});

process.on('SIGTERM', () => { server.close(() => process.exit(0)); });
process.on('SIGINT',  () => { server.close(() => process.exit(0)); });
