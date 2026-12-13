import {initLedger} from './ledger.js';
import {initHealth} from './health.js';
import { initPlans } from './plans.js';
import { DatabaseSync } from 'node:sqlite';
import { mkdirSync } from 'node:fs';
import { dirname } from 'node:path';

const SCHEMA = `
CREATE TABLE IF NOT EXISTS device_files (
 id INTEGER PRIMARY KEY AUTOINCREMENT, router_id INTEGER NOT NULL REFERENCES routers(id) ON DELETE CASCADE,
 serial TEXT NOT NULL, name TEXT NOT NULL, kind TEXT NOT NULL, source TEXT NOT NULL, created TEXT NOT NULL,
 digest TEXT NOT NULL, size INTEGER NOT NULL, payload TEXT NOT NULL, reason TEXT NOT NULL, UNIQUE(router_id,digest,source,kind)
);
CREATE VIEW IF NOT EXISTS snapshots AS SELECT id,router_id,name,created,reason,digest,payload FROM device_files WHERE kind='rsc';
CREATE TABLE IF NOT EXISTS deleted_devices(token_hash TEXT PRIMARY KEY, deleted_at TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS accounts (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  email TEXT NOT NULL UNIQUE,
  phone TEXT NOT NULL UNIQUE,
  password_hash TEXT NOT NULL,
  full_name TEXT,
  network_name TEXT,
  created_at TEXT NOT NULL,
  disabled INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS devices (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  account_id INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  client_id TEXT NOT NULL,
  name TEXT NOT NULL,
  token_hash TEXT NOT NULL UNIQUE,
  created_at TEXT NOT NULL,
  last_seen TEXT NOT NULL,
  UNIQUE (account_id, client_id)
);
-- A licence authorises one router on the account; it carries no serial up front. Its "serial" column
-- mirrors whichever router currently uses it (set when the client adds or replaces their router),
-- purely so the owner panel and the client can see which physical router a licence covers.
CREATE TABLE IF NOT EXISTS licences (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  account_id INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  serial TEXT UNIQUE,
  plan TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'active',
  starts_at TEXT NOT NULL,
  expires_at TEXT NOT NULL,
  created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS licences_account ON licences(account_id);
CREATE TABLE IF NOT EXISTS vpn_peers (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  account_id INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  public_key TEXT NOT NULL UNIQUE,
  tunnel_ip TEXT NOT NULL UNIQUE,
  created_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS routers (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  account_id INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  name TEXT NOT NULL,
  tunnel_index INTEGER NOT NULL UNIQUE,
  tunnel_ip TEXT NOT NULL UNIQUE,
  public_key TEXT,
  enroll_hash TEXT,
  enroll_expires TEXT,
  enrolled_at TEXT,
  api_user TEXT,
  api_password_enc TEXT,
  api_port INTEGER NOT NULL DEFAULT 443,
  api_scheme TEXT NOT NULL DEFAULT 'https',
  last_seen TEXT,
  latency_ms INTEGER,
  created_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS setup_pending (
  router_id INTEGER PRIMARY KEY REFERENCES routers(id) ON DELETE CASCADE,
  attempt TEXT NOT NULL, public_key TEXT NOT NULL UNIQUE,
  api_user TEXT NOT NULL, api_password_enc TEXT NOT NULL, port INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS owners (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  email TEXT NOT NULL UNIQUE,
  password_hash TEXT NOT NULL,
  totp_secret_enc TEXT NOT NULL,
  created_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS owner_sessions (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  owner_id INTEGER NOT NULL REFERENCES owners(id) ON DELETE CASCADE,
  token_hash TEXT NOT NULL UNIQUE,
  created_at TEXT NOT NULL,
  expires_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS web_sessions (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  account_id INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  token_hash TEXT NOT NULL UNIQUE,
  created_at TEXT NOT NULL,
  expires_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS metrics (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  router_id INTEGER NOT NULL REFERENCES routers(id) ON DELETE CASCADE,
  at TEXT NOT NULL,
  online INTEGER NOT NULL,
  latency_ms INTEGER,
  clients INTEGER,
  error TEXT
);
CREATE INDEX IF NOT EXISTS metrics_router_at ON metrics(router_id, at);
-- A one-way receipt for the final heartbeat. No account, router ID or credential is retained.
CREATE TABLE IF NOT EXISTS cleanup_receipts (
  digest TEXT PRIMARY KEY,
  expires_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS backup_requests (
  router_id INTEGER PRIMARY KEY REFERENCES routers(id) ON DELETE CASCADE,
  action TEXT NOT NULL,
  requested_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS app_events (
  account_id INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  event_id TEXT NOT NULL,
  PRIMARY KEY(account_id,event_id)
);
CREATE TABLE IF NOT EXISTS audit (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  at TEXT NOT NULL,
  account_id INTEGER,
  actor TEXT NOT NULL,
  action TEXT NOT NULL,
  detail TEXT
);
-- Router backups uploaded by the routers. The content lives in <ROUTER_BACKUP_DIR>/<router_id>/<id>.enc
-- (gzip, then AES-256-GCM). kind: 'rsc' (text export) or 'backup' (binary). reason: why it was stored:
-- first | config_change | scheduled | manual. summary: JSON counts of what changed against the previous export.
CREATE TABLE IF NOT EXISTS router_backups (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  router_id INTEGER NOT NULL REFERENCES routers(id) ON DELETE CASCADE,
  kind TEXT NOT NULL,
  reason TEXT NOT NULL,
  note TEXT NOT NULL DEFAULT '',
  summary TEXT,
  full_hash TEXT NOT NULL,
  config_hash TEXT,
  size INTEGER NOT NULL,
  stored_size INTEGER NOT NULL,
  created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS router_backups_router ON router_backups(router_id, kind, id);
-- Android app builds uploaded by the owner. The file is stored as <sha256>.apk in the APK directory.
-- At most one row is 'active' (the one /download/app.apk serves); older ones stay 'archived' for rollback.
CREATE TABLE IF NOT EXISTS app_releases (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  version_name TEXT NOT NULL,
  version_code INTEGER NOT NULL UNIQUE,
  notes TEXT NOT NULL DEFAULT '',
  sha256 TEXT NOT NULL UNIQUE,
  size INTEGER NOT NULL,
  signature TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'archived',
  downloads INTEGER NOT NULL DEFAULT 0,
  uploaded_by TEXT NOT NULL,
  created_at TEXT NOT NULL,
  activated_at TEXT
);
`;

export function openDb(path) {
  if (path !== ':memory:') mkdirSync(dirname(path), { recursive: true });
  const db = new DatabaseSync(path);
  db.exec('PRAGMA journal_mode = WAL; PRAGMA foreign_keys = ON;');
  db.exec(SCHEMA);
  db.exec("CREATE INDEX IF NOT EXISTS audit_account_page ON audit(account_id,id)");
  importClientHistory(db);
  initPlans(db);
  initLedger(db);
  initHealth(db);
  // Databases created before these columns existed get them added in place.
  const cols = db.prepare('PRAGMA table_info(accounts)').all().map((c) => c.name);
  if (!cols.includes('full_name')) db.exec('ALTER TABLE accounts ADD COLUMN full_name TEXT');
  if (!cols.includes('network_name')) db.exec('ALTER TABLE accounts ADD COLUMN network_name TEXT');
  // Accounts created by the owner are active at once. Self sign-ups stay pending until the owner activates them.
  const acc2 = db.prepare('PRAGMA table_info(accounts)').all().map((c) => c.name);
  if (!acc2.includes('activated_at')) {
    db.exec('ALTER TABLE accounts ADD COLUMN activated_at TEXT');
    db.exec('UPDATE accounts SET activated_at = created_at');
  }
  // The old account-keyed licences table is dropped: the server has no production data yet.
  db.exec('DROP TABLE IF EXISTS licenses');
  // Licences created before this stopped requiring a serial up front: rebuild the table so `serial`
  // is nullable (SQLite cannot drop a NOT NULL constraint in place).
  const licCol = db.prepare('PRAGMA table_info(licences)').all().find((c) => c.name === 'serial');
  if (licCol && licCol.notnull) {
    db.exec(`
      CREATE TABLE licences_new (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        account_id INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
        serial TEXT UNIQUE,
        plan TEXT NOT NULL,
        status TEXT NOT NULL DEFAULT 'active',
        starts_at TEXT NOT NULL,
        expires_at TEXT NOT NULL,
        created_at TEXT NOT NULL
      );
      INSERT INTO licences_new (id, account_id, serial, plan, status, starts_at, expires_at, created_at)
        SELECT id, account_id, serial, plan, status, starts_at, expires_at, created_at FROM licences;
      DROP TABLE licences;
      ALTER TABLE licences_new RENAME TO licences;
      CREATE INDEX IF NOT EXISTS licences_account ON licences(account_id);
    `);
  }
  const rcols = db.prepare('PRAGMA table_info(routers)').all().map((c) => c.name);
  if (!rcols.includes("api_fingerprint")) db.exec("ALTER TABLE routers ADD COLUMN api_fingerprint TEXT");
  if (!rcols.includes('backup_checked_at')) db.exec('ALTER TABLE routers ADD COLUMN backup_checked_at TEXT');
  if (!rcols.includes('serial')) db.exec('ALTER TABLE routers ADD COLUMN serial TEXT');
  db.exec('CREATE UNIQUE INDEX IF NOT EXISTS routers_serial ON routers(serial)');
  // Long-term router token (hashed), issued at enrollment; the router uses it for heartbeats after the enroll token expires.
  if (!rcols.includes('router_token_hash') && !db.prepare('PRAGMA table_info(routers)').all().some((c) => c.name === 'router_token_hash')) {
    db.exec('ALTER TABLE routers ADD COLUMN router_token_hash TEXT');
  }
  // Phone VPN peers: on_hub = the phone's peer is on the hub now; access_sig = the router addresses its
  // firewall rules were last written for. Rows from before these columns existed are on the hub.
  const vcols = db.prepare('PRAGMA table_info(vpn_peers)').all().map((c) => c.name);
  if (!vcols.includes("secret_enc")) db.exec("ALTER TABLE vpn_peers ADD COLUMN secret_enc TEXT");
  if (!vcols.includes("device_id")) db.exec("ALTER TABLE vpn_peers ADD COLUMN device_id INTEGER");
  db.exec("CREATE UNIQUE INDEX IF NOT EXISTS managed_device ON vpn_peers(device_id) WHERE secret_enc IS NOT NULL");
  if (!vcols.includes('on_hub')) db.exec('ALTER TABLE vpn_peers ADD COLUMN on_hub INTEGER NOT NULL DEFAULT 1');
  if (!vcols.includes('access_sig')) db.exec('ALTER TABLE vpn_peers ADD COLUMN access_sig TEXT');
  const mcols = db.prepare('PRAGMA table_info(metrics)').all().map((c) => c.name);
  if (!mcols.includes('cpu')) db.exec('ALTER TABLE metrics ADD COLUMN cpu INTEGER');
  if (!mcols.includes('mem_free_kb')) db.exec('ALTER TABLE metrics ADD COLUMN mem_free_kb INTEGER');
  if (!mcols.includes('mem_total_kb')) db.exec('ALTER TABLE metrics ADD COLUMN mem_total_kb INTEGER');
  db.exec('CREATE INDEX IF NOT EXISTS metrics_router_latest ON metrics(router_id, id)');
  return db;
}

// Keep the donor table intact for rollback. Do not publish free-form legacy labels.
export function importClientHistory(db) {
  if (!db.prepare("SELECT 1 FROM sqlite_master WHERE type='table' AND name='client_actions'").get()) return;
  db.exec('BEGIN IMMEDIATE');
  try {
    db.exec(`CREATE TABLE IF NOT EXISTS history_imports (source TEXT PRIMARY KEY)`);
    if (db.prepare("INSERT OR IGNORE INTO history_imports VALUES('client_actions')").run().changes) {
      const remember = db.prepare('INSERT OR IGNORE INTO app_events(account_id,event_id) VALUES (?,?)');
      const insert = db.prepare("INSERT INTO audit(account_id,at,actor,action,detail) VALUES (?,?,'app',?,?)");
      for (const row of db.prepare('SELECT account_id,event_id,at,action FROM client_actions ORDER BY id').iterate()) {
        if (!remember.run(row.account_id,row.event_id).changes) continue;
        const action = /^[a-z0-9._-]{1,60}$/.test(row.action) ? row.action : 'legacy';
        insert.run(row.account_id,row.at,'app.'+action,action);
      }
    }
    db.exec('COMMIT');
  } catch (e) { db.exec('ROLLBACK'); throw e; }
}
