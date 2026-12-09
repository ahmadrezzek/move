/**
 * Public website: landing links and owner-only web access.
 * Run: node --test test/web.test.js
 */
import { test, describe, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { loadConfig } from '../src/config.js';
import { openDb } from '../src/db.js';
import { NoneAdapter } from '../src/wg.js';
import { createApp } from '../src/app.js';
import { createOwner } from '../src/owner.js';
import { totpAt } from '../src/totp.js';
import { hashPassword, nowIso } from '../src/util.js';

let server, base, db, cfg, ownerSecret;

async function call(method, path, body, headers = {}) {
  const opts = { method, headers: { ...headers }, redirect: 'manual' };
  if (body !== undefined) { opts.headers['Content-Type'] = 'application/json'; opts.body = JSON.stringify(body); }
  const res = await fetch(base + path, opts);
  const text = await res.text();
  let json = {};
  try { json = JSON.parse(text); } catch { /* html */ }
  return { status: res.status, body: json, text, headers: res.headers };
}
const cookieOf = (r) => r.headers.get('set-cookie')?.split(';')[0];

before(async () => {
  cfg = loadConfig({}, {
    masterKey: 'f'.repeat(64), dbPath: ':memory:', minPassword: 8, licenceKeyPath: ':memory:',
    loginPerMinute: 1000, apkUrl: 'https://downloads.example.com/aramtek.apk', ownerWhatsapp: '963933111222',
  });
  db = openDb(':memory:');
  ownerSecret = createOwner(db, cfg, 'owner@example.com', 'owner-password-123').secret;
  db.prepare(
    'INSERT INTO accounts (email, phone, password_hash, full_name, network_name, created_at, activated_at) VALUES (?, ?, ?, ?, ?, ?, ?)',
  ).run('me@example.com', '963933800001', hashPassword('my-password-1'), 'Test Client', 'Test Net', nowIso(), nowIso());
  server = createApp(db, cfg, new NoneAdapter());
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  base = `http://127.0.0.1:${server.address().port}`;
});

after(() => new Promise((resolve) => server.close(resolve)));

describe('landing page', () => {
  test('serves the page with the app download and the owner WhatsApp link', async () => {
    const r = await call('GET', '/');
    assert.equal(r.status, 200);
    assert.match(r.headers.get('content-security-policy'), /script-src 'self'/);
    assert.match(r.text, /href="https:\/\/downloads\.example\.com\/aramtek\.apk"/);
    assert.match(r.text, /href="https:\/\/wa\.me\/963933111222"/);
    assert.match(r.text, /ميزات التطبيق/);
    assert.match(r.text, /href="\/login">دخول مالك المنصة/);
    assert.doesNotMatch(r.text, /href="\/signup"/);
    assert.doesNotMatch(r.text, /\{\{/, 'no unfilled placeholders');
  });

  test('a non-https download link is not shown', async () => {
    const other = createApp(openDb(':memory:'), loadConfig({}, { masterKey: 'a'.repeat(64), apkUrl: 'javascript:alert(1)', ownerWhatsapp: 'abc' }), new NoneAdapter());
    await new Promise((resolve) => other.listen(0, '127.0.0.1', resolve));
    const r = await fetch(`http://127.0.0.1:${other.address().port}/`).then((x) => x.text());
    other.close();
    assert.doesNotMatch(r, /javascript:/);
    assert.doesNotMatch(r, /wa\.me/);
    assert.match(r, /قريباً/);
  });

  test('serves the owner login page and its assets', async () => {
    const r = await call('GET', '/login');
    assert.equal(r.status, 200);
    assert.match(r.text, /دخول مالك المنصة/);
    assert.equal((await call('GET', '/web/login.js')).status, 200);
    assert.equal((await call('GET', '/web/site.css')).status, 200);
  });

  test('client web pages and assets are retired', async () => {
    for (const path of ['/signup', '/dashboard', '/web/signup.js', '/web/dashboard.js']) {
      assert.equal((await call('GET', path)).status, 404, path);
    }
  });
});

describe('owner-only web access', () => {
  test('valid client credentials cannot create a web session', async () => {
    for (const path of ['/owner/api/login', '/web/api/login']) {
      const r = await call('POST', path, { email: 'me@example.com', password: 'my-password-1' });
      assert.equal(r.status, 401, path);
      assert.equal(r.headers.get('set-cookie'), null);
    }
  });

  test('a legacy client cookie cannot access either panel', async () => {
    const headers = { Cookie: 'web_sid=legacy-client-session' };
    const owner = await call('GET', '/owner', undefined, headers);
    assert.equal(owner.status, 302);
    assert.equal(owner.headers.get('location'), '/login');
    assert.equal((await call('GET', '/web/api/dashboard', undefined, headers)).status, 404);
  });

  test('the Android API accepts a client token and the owner panel rejects it', async () => {
    const login = await call('POST', '/auth/login', {
      email: 'me@example.com', password: 'my-password-1', client_id: 'android-test',
    });
    assert.equal(login.status, 200, login.text);
    assert.ok(login.body.token);
    const headers = { Authorization: `Bearer ${login.body.token}` };
    const account = await call('GET', '/account', undefined, headers);
    assert.equal(account.status, 200);
    assert.equal(account.body.network_name, 'Test Net');
    assert.equal((await call('GET', '/owner/api/accounts', undefined, headers)).status, 401);
  });

  test('the owner can still sign in from a cached web login page', async () => {
    const r = await call('POST', '/web/api/login', {
      email: 'owner@example.com', password: 'owner-password-123', code: totpAt(ownerSecret, Date.now()),
    });
    assert.equal(r.status, 200, r.text);
    assert.equal(r.body.role, 'owner');
    assert.match(r.headers.get('set-cookie'), /owner_sid=.*Path=\/owner/);
    const me = await call('GET', '/owner/api/me', undefined, { Cookie: cookieOf(r) });
    assert.equal(me.status, 200);
  });
});

test('English landing and login pages switch direction and escape configured content', async () => {
  cfg.siteCopy.en.plans = 'Annual <plan>';
  const page = await call('GET', '/?lang=en');
  assert.match(page.text, /lang="en" dir="ltr"/);
  assert.match(page.text, /Annual &lt;plan&gt;/);
  assert.doesNotMatch(page.text, /\{\{/);
  assert.match((await call('GET', '/login?lang=en')).text, /Authenticator code/);
});
