/**
 * Self sign-up: the account is pending until the owner activates it.
 * Run: node --test test/signup.test.js
 */
import { test, describe, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { loadConfig } from '../src/config.js';
import { openDb } from '../src/db.js';
import { NoneAdapter } from '../src/wg.js';
import { createApp } from '../src/app.js';
import { createOwner } from '../src/owner.js';
import { totpAt } from '../src/totp.js';

let server, base, db, cfg, ownerSecret, ownerCookie, accountId;

async function call(method, path, body, headers = {}) {
  const opts = { method, headers: { ...headers }, redirect: 'manual' };
  if (body !== undefined) { opts.headers['Content-Type'] = 'application/json'; opts.body = JSON.stringify(body); }
  const res = await fetch(base + path, opts);
  const text = await res.text();
  let json = {};
  try { json = JSON.parse(text); } catch { /* html */ }
  return { status: res.status, body: json, text, headers: res.headers };
}

const SIGNUP = { full_name: 'Samer Test', email: 'samer@example.com', phone: '963933555001', network_name: 'Samer Net', password: 'samer-pass-1' };

before(async () => {
  cfg = loadConfig({}, {
    masterKey: '9'.repeat(64), dbPath: ':memory:', minPassword: 8, licenceKeyPath: ':memory:',
    loginPerMinute: 1000, ownerWhatsapp: '963933111222',
  });
  db = openDb(':memory:');
  ownerSecret = createOwner(db, cfg, 'owner@example.com', 'owner-password-123').secret;
  server = createApp(db, cfg, new NoneAdapter());
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  base = `http://127.0.0.1:${server.address().port}`;
});
after(() => new Promise((resolve) => server.close(resolve)));

describe('self sign-up', () => {
  test('the sign-up page is served with the owner WhatsApp number', async () => {
    const r = await call('GET', '/signup');
    assert.equal(r.status, 200);
    assert.match(r.text, /data-wa="963933111222"/);
  });

  test('sign-up creates a pending account', async () => {
    const r = await call('POST', '/auth/signup', SIGNUP);
    assert.equal(r.status, 201, r.text);
    assert.equal(r.body.pending, true);
    accountId = r.body.id;
  });

  test('a pending account cannot sign in', async () => {
    const r = await call('POST', '/auth/login', { email: SIGNUP.email, password: SIGNUP.password, client_id: 'x', device_name: 'x' });
    assert.equal(r.status, 403);
    assert.equal(r.body.error, 'account pending activation');
  });

  test('a pending account cannot sign in on the website either', async () => {
    const r = await call('POST', '/web/api/login', { email: SIGNUP.email, password: SIGNUP.password });
    assert.equal(r.status, 403);
  });

  test('the same email cannot sign up twice', async () => {
    const r = await call('POST', '/auth/signup', { ...SIGNUP, phone: '963933555002' });
    assert.equal(r.status, 409);
  });

  test('a weak or incomplete sign-up is refused', async () => {
    assert.equal((await call('POST', '/auth/signup', { ...SIGNUP, email: 'b@example.com', phone: '963933555003', password: 'short' })).status, 400);
    assert.equal((await call('POST', '/auth/signup', { ...SIGNUP, email: 'c@example.com', phone: '963933555004', full_name: '' })).status, 400);
    assert.equal((await call('POST', '/auth/signup', { ...SIGNUP, email: 'd@example.com', phone: '0933555005' })).status, 400);
  });

  test('the owner sees the pending account and activates it', async () => {
    const login = await call('POST', '/owner/api/login', { email: 'owner@example.com', password: 'owner-password-123', code: totpAt(ownerSecret, Date.now()) });
    assert.equal(login.status, 200);
    ownerCookie = login.headers.get('set-cookie').split(';')[0];
    const list = await call('GET', '/owner/api/accounts', undefined, { Cookie: ownerCookie });
    const acc = list.body.find((a) => a.id === accountId);
    assert.ok(acc && !acc.activated_at, 'listed as pending');
    const act = await call('POST', `/owner/api/accounts/${accountId}/activate`, {}, { Cookie: ownerCookie });
    assert.equal(act.status, 200, act.text);
    await call('POST', `/owner/api/accounts/${accountId}/activate`, {}, { Cookie: ownerCookie });
    const updated = (await call('GET', '/owner/api/accounts', undefined, { Cookie: ownerCookie })).body.find(a => a.id === accountId);
    assert.equal(updated.licences.length, 1);
    assert.equal(updated.licences[0].plan, 'trial');
    assert.equal(Date.parse(updated.licences[0].expires_at) - Date.parse(updated.activated_at), 432000000);
  });

  test('after activation the account signs in', async () => {
    const r = await call('POST', '/auth/login', { email: SIGNUP.email, password: SIGNUP.password, client_id: 'x', device_name: 'x' });
    assert.equal(r.status, 200, r.text);
    assert.ok(r.body.token);
  });

  test('the activation is recorded in the audit trail', async () => {
    const r = await call('GET', '/owner/api/audit', undefined, { Cookie: ownerCookie });
    const actions = r.body.map((x) => x.action);
    assert.ok(actions.includes('account.activate'));
    assert.ok(actions.includes('account.signup'));
  });
});

describe('feature plans', () => {
  const path='/owner/api/plans';
  const get=async()=> (await call('GET',path,undefined,{Cookie:ownerCookie})).body;
  const save=body=>call('POST',path,body,{Cookie:ownerCookie});
  let plan,patch;
  test('management is owner-only',async()=>{
    assert.equal((await call('GET',path)).status,401);
    assert.equal((await call('POST',path,{})).status,401);
  });
  test('trial defaults preserve access and custom plan validates keys',async()=>{
    const state=await get();
    const a=state.accounts.find(a=>a.id===accountId);
    assert.equal(a.plan,'trial');
    assert.deepEqual(a.allowed,Object.keys(state.features));
    const input={kind:'plan',id:'',name:'Test Basic',revision:0,cents:1250,days:30,flags:['free']};
    assert.equal((await save({...input,flags:['unknown']})).status,400);
    const result=await save(input);
    assert.equal(result.status,200,result.text);
    plan=result.body.id;
    patch={kind:'account',account:accountId,revision:0,expires:a.expires,licence:a.licence,plan,planRevision:1,renew:true,
      rules:{free:{allow:false,until:null},vpn:{allow:true,until:null},billing:{allow:true,until:'2020-01-01T00:00:00.000Z'}}};
  });
  test('renew once, reject stale edits and ignore expired exceptions',async()=>{
    assert.equal((await save(patch)).status,200);
    assert.equal((await save(patch)).status,400);
    const a=(await get()).accounts.find(a=>a.id===accountId);
    assert.equal(Date.parse(a.expires)-Date.parse(patch.expires),30*86400000);
    assert.deepEqual(a.allowed,['vpn']);
  });
  test('global shutdown wins over individual grant, reflected in signed payload',async()=>{
    const global=(await get()).plans.find(p=>p.id==='global');
    assert.equal((await save({...global,kind:'plan',flags:global.flags.filter(k=>k!=='vpn')})).status,200);
    const login=await call('POST','/auth/login',{email:SIGNUP.email,password:SIGNUP.password,client_id:'x',device_name:'x'});
    const result=await call('GET','/licence/tokens',undefined,{Authorization:'Bearer '+login.body.token});
    const payload=JSON.parse(Buffer.from(result.body.licences[0].token.split('.')[0],'base64url').toString());
    assert.deepEqual(payload.features,[]);
    assert.equal(payload.plan_name,'Test Basic');
    assert.equal((await save({...global,kind:'plan'})).status,400);
  });
});
