/**
 * Router enrollment script and heartbeat: generation, one-time enroll token, long-term router token, metrics.
 * Run: node --test test/router-script.test.js
 */
import { test, describe, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { loadConfig } from '../src/config.js';
import { openDb } from '../src/db.js';
import { NoneAdapter } from '../src/wg.js';
import { createApp } from '../src/app.js';
import { buildEnrollScript, rsEscape } from '../src/routeros-script.js';
import { hashPassword, nowIso } from '../src/util.js';

const SERVER_KEY = 'aP3syXaeKgXOJnduePREpXCVG3eRKLxoETXgYctSOiA=';
let server, base, db, clientToken, routerId, wg;

async function call(method, path, body, headers = {}) {
  const opts = { method, headers: { ...headers } };
  if (body !== undefined) { opts.headers['Content-Type'] = 'application/json'; opts.body = JSON.stringify(body); }
  const res = await fetch(base + path, opts);
  const text = await res.text();
  let json = {};
  try { json = JSON.parse(text); } catch { /* script */ }
  return { status: res.status, body: json, text };
}

describe('script generation', () => {
  test('rsEscape protects quotes, backslashes and dollar signs', () => {
    assert.equal(rsEscape('a"b$c\\d'), 'a\\"b\\$c\\\\d');
  });

  test('the script carries the router id, the enroll token and the server key, and nothing unsafe', () => {
    const s = buildEnrollScript({
      routerId: 7, enrollToken: 'abc_DEF-123', serverPublicKey: SERVER_KEY, endpoint: '149.50.231.168',
      endpointPort: 51820, serverTunnelIp: '10.99.0.1', tunnelIp: '10.99.0.9', baseUrl: 'https://aramtek.tech',
    });
    assert.match(s, /:local rid 7/);
    assert.match(s, /:local enrollToken "abc_DEF-123"/);
    assert.match(s, new RegExp(`public-key="${SERVER_KEY.replace(/[+/=]/g, '\\$&')}"`));
    assert.match(s, /allowed-address=10\.99\.0\.0\/16/);
    assert.match(s, /address=10\.99\.0\.9\/32/);
    assert.match(s, /check-certificate=yes/);
    assert.match(s, /heartbeat/);
  });

  const ARGS = {
    routerId: 7, enrollToken: 'abc_DEF-123', serverPublicKey: SERVER_KEY, endpoint: '149.50.231.168',
    endpointPort: 51820, serverTunnelIp: '10.99.0.1', tunnelIp: '10.99.0.9', baseUrl: 'https://aramtek.tech',
  };
  const TOKEN = 'FAKE-ROUTER-TOKEN-VALUE-0001';

  /**
   * What the router stores for a scheduler once it has its token: the literal pieces with RouterOS's own
   * string escaping undone, and the token between them.
   */
  function storedScript(script, name, token = TOKEN) {
    const m = script.match(new RegExp(`:local ${name} \\("([\\s\\S]*?)" \\. \\$rtoken \\. "([\\s\\S]*?)"\\)\\n`));
    assert.ok(m, `the expression that builds ${name} is present`);
    const unescape = (t) => t.replace(/\\(.)/g, '$1');
    return unescape(m[1]) + token + unescape(m[2]);
  }

  /** Quotes must pair up and brackets must balance outside quotes, or RouterOS reads a bare word later. */
  function assertWellFormed(text, label) {
    let inQuote = false;
    let depth = 0;
    for (let i = 0; i < text.length; i++) {
      const c = text[i];
      if (c === '\\') { i++; continue; }
      if (c === '"') inQuote = !inQuote;
      else if (!inQuote && c === '(') depth++;
      else if (!inQuote && c === ')') depth--;
      assert.ok(depth >= 0, `${label}: a closing bracket without an opening one`);
    }
    assert.equal(inQuote, false, `${label}: an unclosed string literal`);
    assert.equal(depth, 0, `${label}: unbalanced brackets`);
  }

  test('the heartbeat token is embedded as a quoted literal, not a bare word RouterOS would try to parse', () => {
    const stored = storedScript(buildEnrollScript(ARGS), 'ev');
    assert.match(stored, new RegExp(`"${TOKEN}"`), 'the token must sit inside its own quoted literal');
    assert.doesNotMatch(stored, new RegExp(`[^"]${TOKEN}[^"]`), 'the token must not appear as a bare, unquoted word');
    // $c/$f/$t must stay as real variable references in the stored script, not be spliced in early.
    assert.match(stored, /\$c|\$f|\$t/);
    assertWellFormed(stored, 'heartbeat');
  });

  test('the backup scheduler exports with passwords, then uploads the file with the same quoted token', () => {
    const stored = storedScript(buildEnrollScript(ARGS), 'evb');
    assert.match(stored, new RegExp(`"${TOKEN}"`));
    assert.doesNotMatch(stored, new RegExp(`[^"]${TOKEN}[^"]`));
    assertWellFormed(stored, 'backup');
    const lines = stored.split('\n');
    assert.equal(lines[0], '/export show-sensitive file="aramtek-auto"');
    assert.match(lines[1], /^:delay \d+s$/, 'time for the file to be written before it is read');
    const fetch = lines[3];
    assert.match(fetch, /^\/tool fetch url="https:\/\/aramtek\.tech\/routers\/7\/backups\?kind=rsc&trigger=auto" /);
    assert.match(fetch, / http-method=put /);
    assert.match(fetch, / upload=yes /);
    assert.match(fetch, / src-path="aramtek-auto\.rsc" /, 'uploads the file the export just wrote');
    assert.match(fetch, / check-certificate=yes/);
    assert.doesNotMatch(fetch, /output=user/);
    assert.match(lines[5], /file remove/);
  });

  test('the three schedulers are created under their own names and intervals', () => {
    const s = buildEnrollScript(ARGS);
    assert.match(s, /name="aramtek-daily" start-time=03:17:00 interval=1d/);
    const daily = storedScript(s, "evd");
    assertWellFormed(daily, "daily");
    assert.match(daily, /system backup save name="aramtek-daily"/);
    assert.match(daily, /kind=backup.*src-path="aramtek-daily.backup"/);
    assert.match(s, /^add name="aramtek-heartbeat" interval=1m on-event=\$ev$/m);
    assert.match(s, /^add name="aramtek-backup" interval=30m on-event=\$evb$/m);
    // each one is built from its own expression, so the greedy-match trap cannot mix them
    assert.equal((s.match(/\. \$rtoken \. /g) ?? []).length, 3);
  });

  test('a re-run removes the old backup scheduler too, before building anything', () => {
    const s = buildEnrollScript(ARGS);
    const cleanup = s.indexOf(':if ([:len [find name="aramtek-backup"]] > 0) do={remove [find name="aramtek-backup"]}');
    assert.ok(cleanup > 0, 'cleanup line present');
    assert.ok(cleanup < s.indexOf('# --- fresh setup'), 'cleanup comes first');
  });

  test('the script removes any previous ARAM-TEK setup before recreating it', () => {
    const s = buildEnrollScript({
      routerId: 7, enrollToken: 'abc_DEF-123', serverPublicKey: SERVER_KEY, endpoint: '149.50.231.168',
      endpointPort: 51820, serverTunnelIp: '10.99.0.1', tunnelIp: '10.99.0.9', baseUrl: 'https://aramtek.tech',
    });
    // The scheduler, tunnel address, peer and wg-isp interface are each removed before being added again.
    assert.match(s, /find name="aramtek-heartbeat"\]\] > 0\) do=\{remove/);
    assert.match(s, /find interface="wg-isp"\]\] > 0\) do=\{remove/);
    assert.match(s, /find name="wg-isp"\]\] > 0\) do=\{remove/);
    // The cleanup must run before the fresh `add` lines, not after.
    const cleanupEnd = s.indexOf('# --- fresh setup');
    const firstAdd = s.indexOf('add name="wg-isp"');
    assert.ok(cleanupEnd > 0 && cleanupEnd < firstAdd, 'cleanup happens before the interface is recreated');
  });

  test('unsafe input is refused rather than written into the script', () => {
    assert.throws(() => buildEnrollScript({
      routerId: 1, enrollToken: 'x"; /system reset-configuration; "', serverPublicKey: SERVER_KEY,
      endpoint: '149.50.231.168', endpointPort: 51820, serverTunnelIp: '10.99.0.1', tunnelIp: '10.99.0.2', baseUrl: 'https://aramtek.tech',
    }));
    assert.throws(() => buildEnrollScript({
      routerId: 1, enrollToken: 'abc', serverPublicKey: SERVER_KEY, endpoint: '149.50.231.168; evil',
      endpointPort: 51820, serverTunnelIp: '10.99.0.1', tunnelIp: '10.99.0.2', baseUrl: 'https://aramtek.tech',
    }));
  });
});

describe('enrollment and heartbeat over HTTP', () => {
  before(async () => {
    const cfg = loadConfig({}, {
      masterKey: 'd'.repeat(64), dbPath: ':memory:', minPassword: 8, licenceKeyPath: ':memory:',
      loginPerMinute: 1000, publicUrl: 'https://aramtek.tech', wgServerPublicKey: SERVER_KEY,
      wgEndpoint: '149.50.231.168', wgPort: 51820,
    });
    db = openDb(':memory:');
    const acc = Number(db.prepare(
      'INSERT INTO accounts (email, phone, password_hash, full_name, network_name, created_at, activated_at) VALUES (?, ?, ?, ?, ?, ?, ?)',
    ).run('rs@example.com', '963933900001', hashPassword('router-pass-1'), 'RS', 'RS Net', nowIso(), nowIso()).lastInsertRowid);
    db.prepare("INSERT INTO licences (account_id, serial, plan, status, starts_at, expires_at, created_at) VALUES (?, 'SCRIPTSN01', 'trial', 'active', ?, ?, ?)")
      .run(acc, nowIso(), new Date(Date.now() + 86_400_000).toISOString(), nowIso());
    wg = new NoneAdapter();
    server = createApp(db, cfg, wg);
    await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
    base = `http://127.0.0.1:${server.address().port}`;
    const login = await call('POST', '/auth/login', { email: 'rs@example.com', password: 'router-pass-1', client_id: 'rs', device_name: 'rs' });
    clientToken = login.body.token;
    const add = await call('POST', '/routers', { serial: 'SCRIPTSN01', name: 'Mast' }, { Authorization: `Bearer ${clientToken}` });
    routerId = add.body.id;
  });
  after(() => new Promise((resolve) => server.close(resolve)));

  let enrollToken;
  test('the client gets a script with a fresh enroll token', async () => {
    const r = await call('GET', `/routers/${routerId}/script`, undefined, { Authorization: `Bearer ${clientToken}` });
    assert.equal(r.status, 200, r.text);
    const m = r.text.match(/:local enrollToken "([^"]+)"/);
    assert.ok(m, 'token present');
    enrollToken = m[1];
    assert.ok(!r.text.includes('PRIVATE'), 'no private key material');
  });

  test('the script is refused without a session', async () => {
    const r = await call('GET', `/routers/${routerId}/script`);
    assert.equal(r.status, 401);
  });

  test('the router enrolls with its public key and receives a long-term token', async () => {
    const r = await call('POST', `/routers/${routerId}/ping`, { public_key: 'PUBKEYROUTER0000000000000000000000000001=' }, { Authorization: `Bearer ${enrollToken}` });
    assert.equal(r.status, 200, r.text);
    assert.ok(typeof r.body.router_token === 'string' && r.body.router_token.length > 20);
    globalThis.routerToken = r.body.router_token;
  });

  test('the enroll token cannot be used a second time', async () => {
    const r = await call('POST', `/routers/${routerId}/ping`, { public_key: 'PUBKEYROUTER0000000000000000000000000001=' }, { Authorization: `Bearer ${enrollToken}` });
    assert.equal(r.status, 401);
  });

  test('heartbeats with the long-term token store CPU and memory', async () => {
    const r = await call('POST', `/routers/${routerId}/heartbeat`, { cpu: 12, mem_free: 500000, mem_total: 1000000 }, { Authorization: `Bearer ${globalThis.routerToken}` });
    assert.equal(r.status, 200, r.text);
    const row = db.prepare('SELECT cpu, mem_free_kb, mem_total_kb FROM metrics WHERE router_id = ? ORDER BY id DESC LIMIT 1').get(routerId);
    // 500000 bytes and 1000000 bytes, stored as kilobytes
    assert.deepEqual({ ...row }, { cpu: 12, mem_free_kb: 488, mem_total_kb: 977 });
  });

  test('a heartbeat with a wrong token is refused', async () => {
    const r = await call('POST', `/routers/${routerId}/heartbeat`, { cpu: 1 }, { Authorization: 'Bearer nope' });
    assert.equal(r.status, 401);
  });

  test('the upload exactly as the stored backup script would send it is accepted by the server', async () => {
    const script = buildEnrollScript({
      routerId, enrollToken: 'unused-enroll-token', serverPublicKey: SERVER_KEY, endpoint: '149.50.231.168',
      endpointPort: 51820, serverTunnelIp: '10.99.0.1', tunnelIp: '10.99.0.9', baseUrl: 'https://aramtek.tech',
    });
    const m = script.match(/:local evb \("([\s\S]*?)" \. \$rtoken \. "([\s\S]*?)"\)\n/);
    const unescape = (t) => t.replace(/\\(.)/g, '$1');
    const stored = unescape(m[1]) + globalThis.routerToken + unescape(m[2]);
    const fetchLine = stored.split('\n').find(line => line.startsWith('/tool fetch '));

    // Read the url and the header field the way RouterOS would evaluate them.
    const url = fetchLine.match(/url="([^"]+)"/)[1];
    const header = fetchLine.match(/http-header-field=\("([^"]*)" \. "([^"]*)" \. "([^"]*)"\)/).slice(1).join('');
    const headers = Object.fromEntries(header.split(',').map((h) => { const k = h.indexOf(':'); return [h.slice(0, k).trim(), h.slice(k + 1).trim()]; }));
    const method = fetchLine.match(/http-method=(\w+)/)[1].toUpperCase();

    const path = new URL(url).pathname + new URL(url).search;
    const body = '# 2026-12-10 10:00:00 by RouterOS 7.16.1\n/interface bridge\nadd name=bridge1\n/ip firewall filter\nadd action=accept chain=input protocol=icmp\n';
    const r = await fetch(base + path, { method, headers, body });
    assert.equal(r.status, 201, await r.text());
    const row = db.prepare('SELECT kind, reason FROM router_backups WHERE router_id = ?').get(routerId);
    assert.deepEqual({ ...row }, { kind: 'rsc', reason: 'first' });
  });

  test('a heartbeat with out-of-range values is clamped, not trusted', async () => {
    await call('POST', `/routers/${routerId}/heartbeat`, { cpu: 9999, mem_free: -5 }, { Authorization: `Bearer ${globalThis.routerToken}` });
    const row = db.prepare('SELECT cpu, mem_free_kb FROM metrics WHERE router_id = ? ORDER BY id DESC LIMIT 1').get(routerId);
    assert.equal(row.cpu, 100);
    assert.equal(row.mem_free_kb, null);
  });

  test('the router is marked online after a heartbeat', async () => {
    const r = await call('GET', '/routers', undefined, { Authorization: `Bearer ${clientToken}` });
    const row = r.body.find((x) => x.id === routerId);
    assert.ok(row.last_seen);
    // The client sees its router's latest CPU/memory too, not just the owner panel.
    assert.equal(row.cpu, 100);
    assert.equal(row.mem_free_kb, null);
  });

  test('health setup, upload, expiry and access isolation',async()=>{
    const path='/routers/'+routerId+'/health/';
    const client={Authorization:'Bearer '+clientToken};
    const read=()=>call('GET',path+'history',undefined,client);
    const start=target=>call('POST',path+'start',{serial:'SCRIPTSN01',target},client);
    assert.equal((await start('bad"; :error "x')).status,400);
    const config=await start('test.example.org');
    assert.equal(config.status,200,config.text);
    const source=config.body.source;
    assert.match(source,/check-certificate=yes/);
    assert.ok(!source.includes(globalThis.routerToken));
    const probe={Authorization:'Bearer '+source.match(/Bearer ([A-Za-z0-9_-]+),/)[1]};
    const post=(sample,headers=probe)=>call('POST',path+'sample',{sample},headers);
    const good='4,3,60000;4,0,0;0,0,0;4,4,40000';
    assert.equal((await call('GET',path+'history',undefined,probe)).status,401);
    assert.equal((await call('GET','/owner/api/routers/'+routerId+'/health',undefined,client)).status,401);
    assert.equal((await post(good,client)).status,401);
    assert.equal((await post('4,2,0;1,2,1;4,1,1;4,1,1')).status,400);
    assert.ok((await read()).body.pending);
    assert.equal((await post(good)).body.stored,true);
    const h=(await read()).body;
    assert.ok(h.enabled && !h.pending);
    assert.deepEqual(h.rows[0].values,[{ms:20,loss:25},{ms:null,loss:100},null,{ms:10,loss:0}]);
    assert.equal(h.daily.length,3);
    assert.equal((await call('POST',path+'stop',{},client)).status,200);
    assert.equal((await post(good)).status,401);
    assert.equal((await read()).body.count,1);
  });
  test('a fresh script run (new key pair) replaces the old hub peer instead of being rejected', async () => {
    assert.ok(wg.peers.has('PUBKEYROUTER0000000000000000000000000001='), 'old peer present before re-enroll');

    const s = await call('GET', `/routers/${routerId}/script`, undefined, { Authorization: `Bearer ${clientToken}` });
    const token2 = s.text.match(/:local enrollToken "([^"]+)"/)[1];

    const r = await call('POST', `/routers/${routerId}/ping`, { public_key: 'PUBKEYROUTER0000000000000000000000000002=' }, { Authorization: `Bearer ${token2}` });
    assert.equal(r.status, 200, r.text);

    assert.ok(!wg.peers.has('PUBKEYROUTER0000000000000000000000000001='), 'stale hub peer removed');
    assert.ok(wg.peers.has('PUBKEYROUTER0000000000000000000000000002='), 'new hub peer added');

    const row = db.prepare('SELECT public_key FROM routers WHERE id = ?').get(routerId);
    assert.equal(row.public_key, 'PUBKEYROUTER0000000000000000000000000002=');
  });
});

describe('Android automatic setup', () => {
  const attempt = 'abcd'.repeat(8);
  const key = Buffer.alloc(32, 39).toString('base64');
  const pass = '23'.repeat(24);
  const body = { attempt, public_key: key, api_user: 'aram-srv-' + attempt.slice(0,10), api_password: pass, port: 443 };
  let auth, id, customer;
  const setup = (action, data = { attempt }) => call('POST', '/routers/' + id + '/setup/' + action, data, auth);
  before(async () => {
    const cfg = loadConfig({}, {
      masterKey: 'b'.repeat(64), dbPath: ':memory:', minPassword: 8, licenceKeyPath: ':memory:',
      publicUrl: 'https://aramtek.tech', wgServerPublicKey: SERVER_KEY, wgEndpoint: '192.0.2.1', wgPort: 51820,
    });
    db = openDb(':memory:');
    wg = new NoneAdapter();
    server = createApp(db, cfg, wg);
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
    base = 'http://127.0.0.1:' + server.address().port;
    for (const i of [1,2]) {
      const email = 'setup' + i + '@example.com';
      const acc = db.prepare('INSERT INTO accounts(email,phone,password_hash,created_at,activated_at) VALUES (?,?,?,?,?)')
        .run(email,'96393391000'+i,hashPassword('test-password'),nowIso(),nowIso()).lastInsertRowid;
      db.prepare("INSERT INTO licences(account_id,plan,status,starts_at,expires_at,created_at) VALUES (?,'trial','active',?,?,?)")
        .run(acc, nowIso(), new Date(Date.now()+600000).toISOString(), nowIso());
      const login = await call('POST','/auth/login',{ email,password:'test-password',client_id:'dev' });
      const header = { Authorization: 'Bearer ' + login.body.token };
      if (i===1) auth=header;
      else customer=header;
    }
    id = (await call('POST','/routers',{serial:'CHR0123456789',name:'lab'},auth)).body.id;
    assert.ok(id);
  });
  after(async () => { await new Promise(resolve => server.close(resolve)); db.close(); });
  test('account isolation, licence and strict server user identity', async () => {
    assert.equal((await call('POST','/routers/'+id+'/setup/start',body,customer)).status,404);
    assert.equal((await setup('start',{ ...body,api_user:'admin' })).status,400);
    db.exec("UPDATE licences SET status='expired'");
    assert.equal((await setup('start',body)).status,403);
    db.exec("UPDATE licences SET status='active'");
    assert.equal(wg.peers.size,0);
  });
  test('only matching attempt may undo and no existing licence is lost', async () => {
    assert.equal((await setup('start',body)).status,200);
    assert.ok(wg.peers.has(key));
    assert.equal((await setup('finish')).status,409);
    assert.equal((await setup('abort',{attempt:'0'.repeat(32)})).status,409);
    assert.equal((await call('GET','/routers/'+id+'/script',undefined,auth)).status,409);
    assert.equal((await setup('abort')).status,200);
    assert.equal(wg.peers.size,0);
    assert.equal(db.prepare('SELECT count(*) n FROM licences').get().n,2);
    assert.equal(db.prepare('SELECT count(*) n FROM setup_pending').get().n,0);
  });
  test('a heartbeat confirms setup, credentials encrypted and retries non-destructive', async () => {
    const r=await setup('start',body);
    assert.equal(r.status,200);
    assert.equal(r.body.tasks.length,3);
    const heartbeat=r.body.tasks.find(t=>t.name==='aramtek-heartbeat');
    const bearer=heartbeat.source.match(/Bearer " \. "([^"]+)"/)[1];
    assert.equal((await call('POST','/routers/'+id+'/heartbeat',{cpu:1},{Authorization:'Bearer '+bearer})).status,200);
    assert.equal((await setup('status')).body.heartbeat,true);
    assert.equal((await setup('finish')).status,200);
    assert.equal((await setup('start',body)).status,409);
    assert.equal((await setup('abort')).status,409);
    const row=db.prepare('SELECT * FROM routers WHERE id=?').get(id);
    assert.equal(row.api_user,body.api_user);
    assert.match(row.api_password_enc,/^v1\./);
    assert.ok(row.enrolled_at);
    assert.equal(r.text.includes(pass),false);
    assert.equal((await call('GET','/routers',undefined,auth)).text.includes(pass),false);
    assert.equal(JSON.stringify(db.prepare('SELECT * FROM audit').all()).includes(pass),false);
  });
});
