import test from 'node:test';
import assert from 'node:assert/strict';
import { createApp } from '../src/app.js';
import { loadConfig } from '../src/config.js';
import { openDb } from '../src/db.js';
import { NoneAdapter } from '../src/wg.js';
import { nowIso, sha256 } from '../src/util.js';

async function setup(t) {
  const db = openDb(':memory:');
  const wg = new NoneAdapter();
  const cfg = loadConfig({}, { licenceKeyPath: ':memory:' });
  const server = createApp(db, cfg, wg);
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(async () => {
    await new Promise(resolve => server.close(resolve));
    db.close();
  });
  for (const id of [1, 2]) {
    db.prepare("INSERT INTO accounts(email,phone,password_hash,created_at,activated_at) VALUES(?,?,'x',?,?)")
      .run(id + '@example.org', String(id), nowIso(), nowIso());
    db.prepare("INSERT INTO devices(account_id,client_id,name,token_hash,created_at,last_seen) VALUES(?,'phone','phone',?,?,?)")
      .run(id, sha256('token' + id), nowIso(), nowIso());
    db.prepare("INSERT INTO routers(account_id,name,serial,tunnel_ip,tunnel_index,public_key,created_at) VALUES(?,'r',?,?,?,?,?)")
      .run(id, 'SERIAL' + id, '10.99.0.' + (id + 1), id + 1, 'router' + id, nowIso());
    db.prepare("INSERT INTO licences(account_id,plan,starts_at,expires_at,created_at) VALUES(?,'trial',?,?,?)")
      .run(id, nowIso(), new Date(Date.now() + 86400000).toISOString(), nowIso());
  }
  db.prepare("INSERT INTO owners(email,password_hash,totp_secret_enc,created_at) VALUES('o@example.org','x','x',?)").run(nowIso());
  db.prepare('INSERT INTO owner_sessions(owner_id,token_hash,created_at,expires_at) VALUES(1,?,?,?)')
    .run(sha256('owner'), nowIso(), new Date(Date.now() + 86400000).toISOString());
  function call(id, path, method = 'GET', data) {
    return fetch('http://127.0.0.1:' + server.address().port + path, {
      method, headers: id ? { Authorization: 'Bearer token' + id } : { Cookie: 'owner_sid=owner' },
      body: JSON.stringify(data),
    });
  }
  return { db, wg, call, cfg, vpnAccess: server.vpnAccess };
}

const record = { serial: 'SERIAL1', name: 'backup1', reason: 'manual', rsc: '/ip pool\nadd name=private-test' };
const vpn = { public_key: Buffer.alloc(32, 3).toString('base64') };

test('snapshots are encrypted, repeatable and isolated by account', async t => {
  const { db, call } = await setup(t);
  const path = '/account/snapshots';
  assert.equal((await call(2, path, 'POST', record)).status, 400);
  for (let i = 0; i < 2; i++) {
    assert.equal((await call(1, path, 'POST', record)).status, 201);
  }
  assert.equal((await (await call(1, path)).json()).items.length, 1);
  assert.doesNotMatch(db.prepare('SELECT payload FROM snapshots').get().payload, /private-test/);
  assert.equal((await call(2, path + '/1')).status, 404);
  assert.equal((await (await call(1, path + '/1')).json()).rsc, record.rsc);
  assert.equal(await (await call(0, '/owner/api/accounts/1/snapshots/1')).text(), record.rsc);
  assert.equal((await call(0, '/owner/api/accounts/2/snapshots/1')).status, 404);
});

test('phone routes use one router and expiry removes the peer', async t => {
  const { db, wg, call, vpnAccess } = await setup(t);
  const register = id => call(id, '/account/vpn', 'POST', vpn);
  assert.equal((await (await register(1)).json()).allowed_ips, '10.99.0.2/32');
  assert.equal((await register(2)).status, 409);
  assert.equal(wg.peers.size, 1);
  db.exec("UPDATE licences SET status='expired' WHERE account_id=1");
  await vpnAccess.sweep();
  assert.equal(wg.peers.size, 0);
  assert.equal((await register(1)).status, 403);
});

test('monitor events are idempotent and visible only to their account', async t => {
  const { call } = await setup(t);
  const events = [{ time: Date.now(), kind: 'router_down' }];
  for (let i = 0; i < 2; i++) assert.equal((await call(1, '/account/events', 'POST', { events })).status, 200);
  assert.equal((await (await call(1, '/account/activity')).json()).length, 1);
  assert.equal((await (await call(2, '/account/activity')).json()).length, 0);
});

test('deletion verifies email and confirmation, blocks tokens on hub failure and permits retry', async t => {
  const { db, wg, call } = await setup(t);
  await call(1, '/account/snapshots', 'POST', record);
  await call(1, '/account/vpn', 'POST', vpn);
  const erase = (confirm, email = '1@example.org') => call(0, '/owner/api/accounts/1', 'DELETE', { confirm, email });
  assert.equal((await erase('no')).status, 400);
  assert.equal((await erase('DELETE', '2@example.org')).status, 400);
  const remove = wg.removePeer.bind(wg);
  wg.removePeer = async () => { throw new Error('offline'); };
  assert.equal((await erase('DELETE')).status, 503);
  assert.equal((await call(1, '/account')).status, 401);
  assert.equal((await (await call(1, '/account/deletion')).json()).deleted, true);
  assert.equal((await (await call(2, '/account/deletion')).json()).deleted, false);
  wg.removePeer = remove;
  assert.equal((await erase('DELETE')).status, 200);
  assert.equal(wg.peers.size, 0);
  assert.equal(db.prepare('SELECT COUNT(*) n FROM snapshots').get().n, 0);
  assert.equal(db.prepare("SELECT COUNT(*) n FROM audit WHERE action='account.deleted'").get().n, 1);
  assert.equal((await call(2, '/account')).status, 200);
});

test('managed VPN keys are encrypted, device-specific and rotated on disconnect', async t => {
  const { db, call, wg } = await setup(t);
  const connect = async () => (await call(1, '/account/vpn', 'POST', { managed: true })).json();
  const first = await connect();
  assert.equal(Buffer.from(first.private_key, 'base64').length, 32);
  assert.equal((await connect()).private_key, first.private_key);
  assert.ok(!db.prepare('SELECT secret_enc FROM vpn_peers').get().secret_enc.includes(first.private_key));
  assert.equal((await call(1, '/account/vpn', 'DELETE')).status, 200);
  assert.equal(wg.peers.size, 0);
  assert.notEqual((await connect()).private_key, first.private_key);
  await call(1, '/auth/device', 'DELETE');
  assert.equal(wg.peers.size, 0);
});

test('owner notifications are private, incremental and deleted with their account', async t => {
  const { call } = await setup(t);
  const path = '/owner/api/accounts/1/notifications';
  assert.equal((await call(2, path, 'POST', { message: 'no' })).status, 401);
  assert.equal((await call(0, path, 'POST', { message: 'hello' })).status, 201);
  const inbox = async (id, cursor) => (await (await call(id, '/account/notifications?after=' + cursor)).json()).items;
  const rows = await inbox(1, 0);
  assert.equal(rows[0].detail, 'hello');
  assert.equal((await inbox(1, rows[0].id)).length, 0);
  assert.equal((await inbox(2, 0)).length, 0);
});

test('Linux gateway limits each phone to its router and configured LAN', async () => {
  const { LinuxAdapter } = await import('../src/linux-wg.js');
  const commands = [];
  const cfg = loadConfig({ WG_ADAPTER: 'linux', VPN_BASE: '10.9.0.0', TUNNEL_BASE: '10.8.0.0', ROUTER_LANS: '{"SERIAL1":"192.168.88.0/24"}' });
  const adapter = new LinuxAdapter(cfg, async (bin, args) => {
    commands.push([bin, ...args].join(' '));
    if (args.includes('-C') && args.includes('-s')) throw new Error('not yet registered');
  });
  const router = { serial: 'SERIAL1', tunnel_ip: '10.8.0.2' };
  await adapter.addPeer({ publicKey: vpn.public_key, tunnelIp: '10.9.0.2', router });
  assert.deepEqual(adapter.routes(router), ['10.8.0.2/32', '192.168.88.0/24']);
  assert.deepEqual(adapter.routes({ serial: 'SERIAL2', tunnel_ip: '10.8.0.3' }), ['10.8.0.3/32']);
  assert.ok(commands.some(line => line.includes('-d 192.168.88.0/24 -j ACCEPT')));
  assert.ok(commands.some(line => line.includes('-A ISP_10_9_0_2 -j DROP')));
  assert.match(commands.at(-1), /allowed-ips 10.9.0.2\/32$/);
  assert.throws(() => new LinuxAdapter({ ...cfg, routerLans: { A: '10.9.0.0/24' } }));
});

test('binary and UBNT backups round-trip, stay private and cascade on deletion', async t => {
  const { db, call } = await setup(t);
  const bytes = Buffer.from([0, 255, 128, 10, 13, 0, 5]);
  const path = '/account/files';
  for (const kind of ['backup', 'ubnt']) {
    const data = { kind, serial: 'SERIAL1', name: 'test-1', source: '192.168.1.1', data: bytes.toString('base64') };
    assert.equal((await call(2, path, 'POST', data)).status, 400);
    assert.equal((await call(1, path, 'POST', { ...data, name: '../foo' })).status, 400);
    assert.equal((await call(1, path, 'POST', { ...data, data: '%%' })).status, 400);
    const saved = await (await call(1, path, 'POST', data)).json();
    assert.equal(saved.digest, sha256(bytes));
    assert.equal((await (await call(1, path, 'POST', data)).json()).id, saved.id);
    const download = path + '/' + saved.id;
    assert.equal((await call(2, download)).status, 404);
    assert.equal((await (await call(1, download)).json()).data, data.data);
    const owner = await call(0, '/owner/api/accounts/1/files/' + saved.id);
    assert.deepEqual(Buffer.from(await owner.arrayBuffer()), bytes);
    assert.equal(owner.headers.get('x-sha256'), saved.digest);
    assert.ok(db.prepare('SELECT payload FROM device_files WHERE id=?').get(saved.id).payload.startsWith('v1.'));
  }
  assert.equal((await (await call(1, path)).json()).items.length, 2);
  assert.equal((await (await call(2, path)).json()).items.length, 0);
  await call(0, '/owner/api/accounts/1', 'DELETE', { confirm: 'DELETE', email: '1@example.org' });
  assert.equal(db.prepare('SELECT COUNT(*) n FROM device_files').get().n, 0);
});

test('the inbox remains available without device registration', async t => {
  const { call, db } = await setup(t);
  assert.equal((await call(1, '/account/push', 'POST', {})).status, 404);
  assert.equal(db.prepare("SELECT name FROM sqlite_master WHERE name='push_devices'").get(), undefined);
  await call(0, '/owner/api/accounts/1/notifications', 'POST', { message: 'تجربة' });
  const result = await call(1, '/account/notifications');
  assert.equal((await result.json()).items[0].detail, 'تجربة');
});

test('service plan isolates accounts, scopes REST and separates optional services', async t => {
  const { call, db } = await setup(t);
  const path = '/routers/1/service-plan';
  const pppoe = { iface: 'ether3', network: '192.168.70.0' };
  const hotspot = { iface: 'ether4', network: '192.168.80.0' };
  assert.equal((await call(2, path, 'POST', {})).status, 404);
  const result = await call(1, path, 'POST', { pppoe, hotspot });
  assert.equal(result.headers.get('cache-control'), 'no-store');
  const { steps } = await result.json();
  assert.equal(steps[1].values.address, '10.99.0.1/32');
  assert.equal(steps[0].values.policy, 'read,rest-api');
  assert.equal(steps[1].values.password.length, 43);
  assert.ok(steps.some(step => step.path === '/ip/hotspot' && step.values.interface === 'ether4'));
  assert.ok(steps.some(step => step.path === '/interface/pppoe-server/server' && step.values.interface === 'ether3'));
  assert.equal((await (await call(1, path, 'POST', {})).json()).steps.length, 2);
  assert.equal((await call(1, path, 'POST', { hotspot: pppoe, pppoe })).status, 400);
  assert.equal((await call(1, path, 'POST', { pppoe: { ...pppoe, network: '10.99.200.0' } })).status, 409);
  assert.equal((await call(1, path, 'POST', { pppoe: { ...pppoe, iface: 'ether1; bad' } })).status, 400);
  assert.ok(!JSON.stringify(db.prepare('SELECT * FROM audit').all()).includes(steps[1].values.password));
});

test('certificate setup checks the port and makes the backup before enabling restricted HTTPS', async t => {
  const { call } = await setup(t);
  const url = '/account/certificate-script';
  const params = { ip: '192.168.88.2', port: 8443 };
  const { script } = await (await call(1, url, 'POST', params)).json();
  assert.ok(script.indexOf('backup save') < script.indexOf('/certificate add'));
  assert.match(script, /address=192\.168\.88\.2\/32,10\.99\.0\.1\/32/);
  assert.match(script, /name="www"\] disabled=yes/);
  for (const bad of [{ port: 80 }, { ip: '0.0.0.0' }, { ip: '10.0.0.1; bad' }]) {
    assert.equal((await call(1, url, 'POST', { ...params, ...bad })).status, 400);
  }
});

test('renamed imports reuse encrypted content, enforce retention and separate formats', async t => {
  const {db,call,cfg}=await setup(t);
  cfg.routerBackupKeep=1;
  const submit=async data=>(await call(1,'/account/snapshots','POST',data)).json();
  const initial=await submit(record);
  assert.equal((await submit({...record,name:'copy'})).id,initial.id);
  assert.equal((await call(1,'/account/files/'+initial.id)).status,404);
  assert.equal((await call(0,'/owner/api/accounts/1/files/'+initial.id)).status,404);
  const next=await submit({...record,rsc:record.rsc+'2'});
  assert.notEqual(next.id,initial.id);
  assert.equal((await call(1,'/account/snapshots/'+initial.id)).status,404);
  assert.equal(db.prepare('SELECT count(*) n FROM device_files').get().n,1);
  const result=await call(1,'/account/snapshots/'+next.id);
  assert.equal(result.headers.get('cache-control'),'no-store');
  assert.equal((await result.json()).rsc,record.rsc+'2');
});

test('managed phones serialize concurrent registrations and revoke only a removed device', async t => {
  const {db,call,wg,vpnAccess}=await setup(t);
  const connect=async ()=>(await call(1,'/account/vpn','POST',{managed:true})).json();
  const [one,two]=await Promise.all([connect(),connect()]);
  assert.ok(one.private_key);
  assert.equal(one.private_key,two.private_key);
  assert.equal(wg.peers.size,1);
  db.prepare("INSERT INTO devices(account_id,client_id,name,token_hash,created_at,last_seen) VALUES(1,'second','second',?,?,?)")
    .run(sha256('token3'),nowIso(),nowIso());
  const other=await (await call(3,'/account/vpn','POST',{managed:true})).json();
  assert.ok(other.private_key);
  assert.notEqual(other.private_key,one.private_key);
  assert.equal(wg.peers.size,2);
  db.prepare("DELETE FROM devices WHERE client_id='second'").run();
  await vpnAccess.sweep();
  assert.equal(wg.peers.size,1);
  assert.equal((await connect()).private_key,one.private_key);
  assert.equal((await call(3,'/account/vpn','POST',{managed:true})).status,401);
});

test('deletion emits a single anonymous audit event and private inbox is cleared', async t => {
  const {db,call}=await setup(t);
  assert.equal((await call(0,'/owner/api/accounts/1/notifications','POST',{message:'private sample'})).status,201);
  assert.equal((await call(0,'/owner/api/accounts/1','DELETE',{confirm:true,email:'1@example.org'})).status,200);
  assert.equal(db.prepare('SELECT count(*) n FROM audit WHERE account_id=1').get().n,0);
  const rows=db.prepare("SELECT account_id,detail FROM audit WHERE action IN ('account.delete','account.deleted')").all();
  assert.equal(rows.length,1);
  assert.equal(rows[0].account_id,null);
  assert.equal(rows[0].detail,'#1');
});

test('invalid monitor events are rejected without blocking later legitimate activity', async t=>{
  const {call}=await setup(t);
  const time=Date.now();
  for (const item of [{kind:'router_up',time,password:'hidden'},{kind:'arbitrary',time},{kind:'router_down',time:-1}])
    assert.equal((await call(1,'/account/events','POST',{events:[item]})).status,400);
  const events=[{time,kind:'router_down'},{time,kind:'router_up'}];
  assert.equal((await call(1,'/account/events','POST',{events})).status,200);
  assert.equal((await (await call(1,'/account/activity')).json()).length,2);
});

test('Linux adapter selection starts phone access closed and limits grants to router IPs',async()=>{
  const {createAdapter}=await import('../src/wg.js');
  const cfg=loadConfig({WG_ADAPTER:'linux',ROUTER_LANS:'{"SERIAL1":"192.168.88.0/24"}'});
  assert.equal(cfg.wgFirewall,true);
  const hub=createAdapter(cfg);
  const commands=[];
  hub.run=async (bin,args)=>commands.push([bin,...args].join(' '));
  await hub.addPeer({phone:true,publicKey:vpn.public_key,tunnelIp:'10.99.200.2'});
  assert.ok(commands.some(c=>c.endsWith('-j DROP')));
  assert.ok(!commands.some(c=>c.endsWith('ACCEPT')));
  await hub.setAccess({from:'10.99.200.2',to:['10.99.0.2']});
  assert.ok(commands.some(c=>c.includes('-d 10.99.0.2/32 -j ACCEPT')));
  assert.ok(!commands.some(c=>c.includes('192.168.88.0')));
  await assert.rejects(hub.setAccess({from:'10.99.200.2',to:['10.99.0.0/16']}));
});
