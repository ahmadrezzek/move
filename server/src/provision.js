import { randomBytes } from 'node:crypto';
import { isIPv4 } from 'node:net';
import { connect } from 'node:tls';
import { encrypt } from './util.js';

export function servicePlan(options, hub) {
  if (!isIPv4(hub)) throw new Error('Invalid hub');
  const password = randomBytes(32).toString('base64url');
  const steps = [
    { path: '/user/group', values: { name: 'sysmon_read', policy: 'read,rest-api' } },
    { path: '/user', values: { name: 'sysmon_rest', group: 'sysmon_read', address: hub + '/32', password } },
  ];
  const networks = new Set();
  const interfaces = new Set();
  for (const kind of ['pppoe', 'hotspot']) {
    const input = options[kind];
    if (!input) continue;
    const { iface, network } = input;
    if (typeof iface !== 'string' || !/^[a-zA-Z0-9_.-]{1,48}$/.test(iface) ||
        ['wg-isp', 'all', 'none', 'lo'].includes(iface) || interfaces.has(iface)) throw new Error('Invalid interface');
    if (typeof network !== 'string' || !isIPv4(network) || !network.endsWith('.0') ||
        !/^(10\.|172\.(1[6-9]|2[0-9]|3[01])\.|192\.168\.)/.test(network) || networks.has(network)) {
      throw new Error('Invalid network');
    }
    const prefix = network.slice(0, -1);
    if (hub.startsWith(prefix)) throw new Error('Tunnel conflict');
    interfaces.add(iface);
    networks.add(network);
    const name = 'sysmon-' + kind;
    const pool = name + '-pool';
    const gateway = prefix + '1';
    steps.push({ path: '/ip/pool', values: { name: pool, ranges: prefix + '10-' + prefix + '250' } });
    if (kind === 'pppoe') {
      steps.push({ path: '/ppp/profile', values: { name, 'local-address': gateway, 'remote-address': pool, 'rate-limit': '5M/5M' } },
        { path: '/interface/pppoe-server/server', values: { interface: iface, 'service-name': name, 'default-profile': name, disabled: 'false' } });
    } else {
      steps.push({ path: '/ip/address', values: { address: gateway + '/24', interface: iface } },
        { path: '/ip/hotspot/profile', values: { name, 'hotspot-address': gateway } },
        { path: '/ip/hotspot', values: { name, interface: iface, profile: name, 'address-pool': pool, disabled: 'false' } });
    }
  }
  return steps;
}

// The TLS peer must match the certificate trusted locally before sending any credentials.
export function verifyRouter(host, port, fingerprint, password, serial) {
  return new Promise((resolve, reject) => {
    const socket = connect({ host, port, rejectUnauthorized: false });
    const timeout = setTimeout(() => socket.destroy(new Error('timeout')), 10000);
    socket.on('close', () => clearTimeout(timeout));
    socket.on('error', reject);
    let response = '';
    socket.once('secureConnect', () => {
      const actual = socket.getPeerCertificate().fingerprint256?.replaceAll(':', '').toLowerCase();
      if (actual !== fingerprint) return socket.destroy(new Error('certificate mismatch'));
      const auth = Buffer.from('sysmon_rest:' + password).toString('base64');
      socket.write(['GET /rest/system/routerboard HTTP/1.0', 'Host: ' + host,
        'Authorization: Basic ' + auth, 'Connection: close', '', ''].join('\r\n'));
    });
    socket.on('data', chunk => {
      response += chunk.toString();
      if (response.length > 65536) socket.destroy(new Error('oversize response'));
    });
    socket.on('end', () => {
      try {
        const [headers, body] = response.split('\r\n\r\n');
        if (!/^HTTP\/1\.[01] 200 /.test(headers) || JSON.parse(body)['serial-number'] !== serial) throw new Error('router mismatch');
        resolve();
      } catch (error) { reject(error); }
    });
  });
}

export async function confirmRouter(db, cfg, router, body, verify = verifyRouter) {
  const fingerprint = String(body.fingerprint ?? '').replaceAll(':', '').toLowerCase();
  const { port, password } = body;
  if (!/^[a-f0-9]{64}$/.test(fingerprint) || !Number.isInteger(port) || port < 1 || port > 65535 ||
      typeof password !== 'string' || !/^[a-zA-Z0-9_-]{43}$/.test(password)) throw new Error('invalid settings');
  await verify(router.tunnel_ip, port, fingerprint, password, router.serial);
  const result = db.prepare(`UPDATE routers SET api_user='sysmon_rest',api_password_enc=?,api_port=?,api_fingerprint=?
    WHERE id=? AND account_id=? AND public_key=? AND api_user IS NULL`)
    .run(encrypt(cfg.masterKey, password), port, fingerprint, router.id, router.account_id, router.public_key);
  if (!result.changes) throw new Error('router changed');
}

// Run from a trusted local console before the first HTTPS session.
export function certificateScript(managementIp, hub, port) {
  if (![managementIp, hub].every(ip => typeof ip === 'string' && isIPv4(ip) &&
      /^(10\.|192\.168\.|172\.(1[6-9]|2[0-9]|3[01])\.)/.test(ip)) ||
      !Number.isInteger(port) || port < 1024 || port > 65535) throw new Error('Invalid management address or port');
  const tag = randomBytes(5).toString('hex');
  const name = 'sysmon-' + tag;
  return [
    '{',
    ':local ssl [/ip service find where name="www-ssl"]',
    ':if ([:len $ssl] != 1) do={:error "Missing www-ssl service"}',
    ':if ([/ip service get $ssl disabled] = false) do={:error "HTTPS already enabled. Test the existing certificate."}',
    `:if ([:len [/ip service find where port=${port} and name!="www-ssl"]] > 0) do={:error "Selected port is busy"}`,
    `/system backup save name="${name}-before"`,
    `/export file="${name}-before"`,
    `/certificate add name="${name}" common-name="${name}" key-size=2048 days-valid=365 key-usage=digital-signature,key-encipherment,tls-server`,
    `/certificate sign [find where name="${name}"]`,
    `:local cert [/certificate find where name="${name}"]`,
    ':local attempts 0',
    ':while (([:len [/certificate get $cert fingerprint]] = 0) && ($attempts < 30)) do={:delay 1s; :set attempts ($attempts + 1)}',
    ':if ([:len [/certificate get $cert fingerprint]] = 0) do={:error "Certificate signing timed out"}',
    `/ip service set $ssl certificate="${name}" port=${port} address=${managementIp}/32,${hub}/32 disabled=no`,
    '/ip service set [find where name="www"] disabled=yes',
    ':put [/certificate get $cert fingerprint]',
    '}',
  ].join('\n');
}
