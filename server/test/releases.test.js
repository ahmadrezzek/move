import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, rmSync, readdirSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createHash } from 'node:crypto';
import { createApp } from '../src/app.js';
import { openDb } from '../src/db.js';
import { loadConfig } from '../src/config.js';
import { createOwner } from '../src/owner.js';
import { totpAt } from '../src/totp.js';
import { NoneAdapter } from '../src/wg.js';

test('only owners can publish, roll back and delete archived APKs', async t => {
  const apkDir = mkdtempSync(join(tmpdir(), 'isp-apk-'));
  const db = openDb(':memory:');
  const cfg = loadConfig({}, { apkDir, licenceKeyPath: ':memory:' });
  const email = 'owner@example.com';
  const password = 'owner-password-123';
  const { secret } = createOwner(db, cfg, email, password);
  const server = createApp(db, cfg, new NoneAdapter());
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(async () => {
    await new Promise(resolve => server.close(resolve));
    db.close();
    rmSync(apkDir, { recursive: true });
  });
  const call = (path, opts) => fetch('http://127.0.0.1:' + server.address().port + path, opts);
  const login = await call('/owner/api/login', {
    method: 'POST', body: JSON.stringify({ email, password, code: totpAt(secret, Date.now()) }),
  });
  const headers = { Cookie: login.headers.get('set-cookie').split(';')[0] };
  const route = '/owner/api/releases';
  const download = '/download/app.apk';
  const zip = name => execFileSync('python3', ['-c',
    'import zipfile,sys\nwith zipfile.ZipFile(sys.stdout.buffer,"w") as z: z.writestr(sys.argv[1], "fixture")', name]);
  const apk = zip('AndroidManifest.xml');
  const upload = (code, body, auth = headers) => call(route, {
    method: 'POST', body, headers: { ...auth, 'X-APK-Metadata': encodeURIComponent(JSON.stringify({
      filename: 'test.apk', code, name: 'v' + code, notes: 'إصدار',
    })) },
  });
  assert.equal((await upload(1, apk, {})).status, 401);
  assert.equal((await upload(1, zip('other'))).status, 400);
  assert.equal((await upload(1, apk)).status, 201);
  assert.equal((await upload(1, apk)).status, 409);
  assert.equal((await upload(2, Buffer.from('PK'))).status, 400);
  assert.equal(readdirSync(apkDir).length, 1);
  const response = await call(download);
  assert.equal(response.headers.get('x-sha256'), createHash('sha256').update(apk).digest('hex'));
  assert.deepEqual(Buffer.from(await response.arrayBuffer()), apk);
  assert.equal((await upload(2, apk)).status, 201);
  const rows = await (await call(route, { headers })).json();
  assert.equal(rows[1].downloads, 1);
  assert.equal(rows[0].active, 1);
  const remove = () => call(route + '/2', { method: 'DELETE', headers });
  assert.equal((await remove()).status, 409);
  assert.equal((await call(route + '/1/activate', { method: 'POST', headers })).status, 200);
  assert.match(await (await call('/')).text(), /download\/app.apk">تحميل التطبيق · v1/);
  assert.equal((await remove()).status, 200);
  assert.equal(readdirSync(apkDir).length, 1);
  assert.equal(db.prepare("SELECT COUNT(*) AS n FROM audit WHERE action LIKE 'apk.%'").get().n, 4);
});
