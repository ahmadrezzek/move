import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { isIPv4 } from 'node:net';

const command = promisify(execFile);

// A dedicated Linux interface. The forward chain denies unlisted phone destinations.
export class LinuxAdapter {
  constructor(cfg, run = command) {
    if (!/^[A-Za-z0-9_-]{1,15}$/.test(cfg.wgInterface)) throw new Error('invalid interface');
    this.iface = cfg.wgInterface;
    this.run = run;
    this.lans = new Map();
    const used = new Set([cfg.tunnelBase, cfg.vpnBase].map(ip => ip.split('.').slice(0, 3).join('.')));
    for (const [serial, lan] of Object.entries(cfg.routerLans ?? {})) {
      const network = String(lan).split('/')[0];
      const prefix = network.split('.').slice(0, 3).join('.');
      if (!isIPv4(network) || !/^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/.test(network) ||
          lan !== prefix + '.0/24' || used.has(prefix)) throw new Error('invalid or overlapping router LAN');
      used.add(prefix);
      this.lans.set(serial, lan);
    }
  }

  routes(router) {
    return [router.tunnel_ip + '/32', this.lans.get(router.serial)].filter(Boolean);
  }

  async addPeer({ publicKey, tunnelIp, serial, router, phone = false }) {
    if (!isIPv4(tunnelIp) || !/^[A-Za-z0-9+/]{43}=$/.test(publicKey)) throw new Error('invalid peer');
    const routes = this.routes({ tunnel_ip: tunnelIp, serial });
    const run = (bin, args) => this.run(bin, args, { timeout: 8000 });
    if (router || phone) {
      // Reset stale access before reusing an address. The main server later supplies
      // only its account's router /32 addresses through setAccess.
      if (router && !isIPv4(router.tunnel_ip)) throw new Error('invalid destination');
      await this.applyTargets(tunnelIp, router ? this.routes(router) : []);
    }
    await run('wg', ['set', this.iface, 'peer', publicKey, 'allowed-ips', routes.join(',')]);
  }

  async setAccess({from, to}) {
    if (!Array.isArray(to) || !to.every(ip=>isIPv4(ip))) throw new Error('invalid destination');
    await this.applyTargets(from, to.map(ip=>ip+'/32'));
  }

  async applyTargets(tunnelIp, targets) {
    if (!isIPv4(tunnelIp)) throw new Error('invalid source');
    const run = (bin, args) => this.run(bin, args, { timeout: 8000 });
    const chain = 'ISP_' + tunnelIp.replaceAll('.', '_');
    await run('iptables', ['-w', '-C', 'FORWARD', '-i', this.iface, '-j', 'ISP_FORWARD']);
    await run('iptables', ['-w', '-C', 'ISP_FORWARD', '-j', 'DROP']);
    try { await run('iptables', ['-w', '-N', chain]); }
    catch { await run('iptables', ['-w', '-F', chain]); }
    for (const target of targets) {
      await run('iptables', ['-w', '-A', chain, '-o', this.iface, '-d', target, '-j', 'ACCEPT']);
    }
    await run('iptables', ['-w', '-A', chain, '-j', 'DROP']);
    const jump = ['ISP_FORWARD', '-s', tunnelIp + '/32', '-j', chain];
    try { await run('iptables', ['-w', '-C', ...jump]); }
    catch { await run('iptables', ['-w', '-I', ...jump]); }
  }

  async removePeer({ publicKey }) {
    if (!/^[A-Za-z0-9+/]{43}=$/.test(publicKey)) throw new Error('invalid peer');
    await this.run('wg', ['set', this.iface, 'peer', publicKey, 'remove'], { timeout: 8000 });
  }
}
