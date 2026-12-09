import test from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:tls';
import { X509Certificate } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { confirmRouter, verifyRouter } from '../src/provision.js';
import { openDb } from '../src/db.js';
import { decrypt } from '../src/util.js';

test('TLS pin is checked before Basic auth, then serial is checked before committing the password', async t => {
  const dir = mkdtempSync(join(tmpdir(), 'isp-tls-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  execFileSync('openssl', ['req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-days', '1',
    '-subj', '/CN=test-router', '-keyout', 'key.pem', '-out', 'cert.pem'], { cwd: dir, stdio: 'ignore' });
  const cert = readFileSync(join(dir, 'cert.pem'));
  const fingerprint = new X509Certificate(cert).fingerprint256.replaceAll(':', '').toLowerCase();
  const requests = [];
  const server = createServer({ key: readFileSync(join(dir, 'key.pem')), cert }, socket => {
    socket.on('error', () => {});
    socket.once('data', bytes => {
      requests.push(bytes.toString());
      socket.end('HTTP/1.0 200 OK\r\nConnection: close\r\n\r\n{"serial-number":"TEST123"}');
    });
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(() => server.close());
  const port = server.address().port;
  const password = 'q'.repeat(43);
  await assert.rejects(verifyRouter('127.0.0.1', port, '0'.repeat(64), password, 'TEST123'));
  assert.equal(requests.length, 0);
  const db = openDb(':memory:');
  t.after(() => db.close());
  db.exec(`INSERT INTO accounts(email,phone,password_hash,created_at) VALUES('a','1','hash','now');
    INSERT INTO routers(account_id,name,tunnel_index,tunnel_ip,public_key,created_at,serial)
    VALUES(1,'router',2,'127.0.0.1','pub','now','TEST123')`);
  const router = db.prepare('SELECT * FROM routers').get();
  const cfg = { masterKey: 'a'.repeat(64) };
  const body = { port, password, fingerprint };
  await assert.rejects(confirmRouter(db, cfg, { ...router, serial: 'OTHER' }, body));
  assert.equal(db.prepare('SELECT api_user FROM routers').get().api_user, null);
  await confirmRouter(db, cfg, router, body);
  assert.match(requests[1], /Authorization: Basic /);
  const row = db.prepare('SELECT * FROM routers').get();
  assert.equal(row.api_user, 'sysmon_rest');
  assert.equal(row.api_fingerprint, fingerprint);
  assert.equal(decrypt(cfg.masterKey, row.api_password_enc), password);
});
