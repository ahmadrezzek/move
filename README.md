# ISP Manager (phase 1)

Android app (Kotlin + Jetpack Compose) that manages MikroTik RouterOS v7 PPPoE subscribers over the REST API.

## Open and build
1. Install Android Studio (latest stable). Open this folder with File > Open.
2. Wait for Gradle sync (it downloads everything it needs).
3. Build > Build Bundle(s) / APK(s) > Build APK(s). The file is app/build/outputs/apk/debug/app-debug.apk
4. Copy it to the phone and install (allow "install unknown apps").

## Router setup (run in the RouterOS terminal)
    /certificate add name=api-cert common-name=router days-valid=3650 key-usage=digital-signature,key-encipherment,tls-server
    /certificate sign api-cert
    /ip service set www-ssl certificate=api-cert disabled=no port=8443
    /user group add name=app-api policy=read,write,api,rest-api,test,policy,sensitive
    /user add name=appuser group=app-api password=CHANGE-ME

Then in the app: Router tab > address, port 8443, user, password > Test connection > Save.

## Comment format (kept in each PPP secret)
    Name | Phone | day:15 | fee:15 | sec:2 | ap:10.10.1.5 | 2026: paid1 paid2 unpaid3

## Platform owner and Android distribution

Run the server with Node.js 22.13+ and Python 3 on Ubuntu. From the server directory run `npm test` and `npm start`. The owner signs in at /login with a password and authenticator code. Network operators register and sign in through Android.

The releases tab accepts raw APK uploads up to 100 MiB. Set APK_DIR to a persistent, writable directory outside the web root (default ./data/releases). Back it up alongside the database. ZIP integrity and AndroidManifest.xml presence are checked by Python. Verify signing and version metadata before uploading. The public route /download/app.apk serves the active release. APK_URL is the external fallback on the landing page before first publication.

Configure OWNER_WHATSAPP with international digits. Set PLANS_AR, PRIVACY_AR, TERMS_AR and REFUNDS_AR to approved Arabic text and use the corresponding _EN variables for English. The site escapes these values as plain text and supports line breaks.

## Linux WireGuard gateway

Use a dedicated WireGuard interface for this service. With WG_ADAPTER=linux the default router and phone networks are 10.8.0.0/24 and 10.9.0.0/24. Configure the public endpoint, port, interface name and server public key. Keep the server private key in the WireGuard service. Existing deployments must use their original tunnel ranges or migrate peers before switching adapters.

The host must have IPv4 forwarding, the hub address 10.8.0.1/24, routes to the phone subnet and each assigned LAN on this interface. Configure a dedicated ISP_FORWARD chain with established return traffic permitted and a final DROP. Jump to it first from FORWARD for packets entering the dedicated interface. Restrict local INPUT on this interface to required services. Source NAT forwarded phone traffic leaving the interface to 10.8.0.1 so replies return through the hub. The adapter checks the forward jump and drop before registering phones. It calls wg and iptables directly and requires the relevant network administration permissions. Run on a test host before deployment.

Set ROUTER_LANS to a JSON object mapping registered serial numbers to distinct private /24 networks, for example `{"SERIAL1":"192.168.88.0/24"}`. Restart after changing mappings. Without a mapping the phone receives only its router address. Reconnect the phone after changes. Repeated or overlapping ranges require separate network planning.

The app archives readable RSC exports, up to 4 MiB, via the server API. Its four-hour schedule requires background monitoring, automatic backups and router connectivity. The router keeps its binary backup. Save the router's SSH login in the backup screen to upload .backup files over SFTP on port 22. UBNT configuration capture is manual and requires SFTP access to /tmp/system.cfg. Binary and UBNT transfers support files up to 18 MiB. Downloads from the app verify SHA-256 before writing to the selected destination. Keep enough disk and memory available for the encrypted SQLite database and its full backup.

## Notifications and enrollment

The Android alerts screen reads the signed-in account’s inbox directly from the server when opened or resumed and every 30 seconds while visible. Messages remain on the server until the next refresh. Background router monitoring uses local Android notifications.

Automatic enrollment requires an existing saved HTTPS connection with a trusted certificate fingerprint, RouterOS REST permissions, the matching hardware serial, an active licence and a configured hub reachable from the router. The app shows a preflight report before taking a backup and asking RouterOS to create the tunnel and scheduler. If the tunnel check fails after the hub accepts the peer, review the hub registration before retrying. For a new connection, open HTTPS certificate setup. Supply the phone LAN IP, a free HTTPS port above 1023, the router SSH login and the trusted OpenSSH host public key. The app can use SSH port 22 to back up the router, generate a self-signed certificate, restrict HTTPS to the phone and hub addresses and disable HTTP. A terminal copy option is available. Check the fingerprint and test the connection before saving. Existing HTTPS services are preserved.

Automatic enrollment creates a read-only sysmon_rest account restricted to the configured hub IP. The server checks the pinned TLS certificate and device serial over the tunnel before saving encrypted credentials. The hub must reach the router from that source address. PPPoE and Hotspot are opt-in on separate unused subscriber interfaces with private /24 subnets. PPPoE uses 5M/5M and the Hotspot profile assumes client addressing and upstream internet routing are provided separately. Provisioning attempts to remove entries created by this operation in reverse order if verification fails. The initial backup, certificate and tunnel are separate stages. Test on a spare router first.
