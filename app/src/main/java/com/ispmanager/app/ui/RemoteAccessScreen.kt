package com.ispmanager.app.ui

import com.ispmanager.app.data.ServerApi
import com.ispmanager.app.data.ServerException
import com.ispmanager.app.data.Session
import com.ispmanager.app.data.tr
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import com.wireguard.config.InetNetwork
import com.wireguard.config.Interface
import com.wireguard.config.Peer
import com.wireguard.crypto.KeyPair
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import com.ispmanager.app.data.RouterApi
import com.ispmanager.app.data.RouterConn
import com.ispmanager.app.data.identity
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Connects this phone to the hub, so the app reaches routers from outside the local network. */
private object PhoneTunnel : Tunnel {
    override fun getName(): String = "aramtek"
    override fun onStateChange(newState: Tunnel.State) { /* state is read on demand */ }
}

/** Builds the WireGuard config from the server's registration answer. Split tunnel: only the tunnel network. */
private fun buildConfig(privateKey: String, info: JSONObject): Config {
    val iface = Interface.Builder()
        .parsePrivateKey(privateKey)
        .addAddress(InetNetwork.parse("${info.getString("tunnel_ip")}/32"))
        .build()
    val peer = Peer.Builder()
        .parsePublicKey(info.getString("server_public_key"))
        .parseEndpoint("${info.getString("endpoint")}:${info.getInt("endpoint_port")}")
        .addAllowedIp(InetNetwork.parse(info.getString("allowed_ips")))
        .setPersistentKeepalive(25)
        .build()
    return Config.Builder().setInterface(iface).addPeer(peer).build()
}

internal object PhoneAccess {
    @Volatile var phoneIp: String? = null
        private set
    private var backend: GoBackend? = null
    private fun backend(context: android.content.Context) = backend ?: GoBackend(context.applicationContext).also { backend = it }

    suspend fun stop(context: android.content.Context) = withContext(Dispatchers.IO) {
        phoneIp = null
        val engine = backend(context)
        if (engine.getState(PhoneTunnel) != Tunnel.State.DOWN) engine.setState(PhoneTunnel, Tunnel.State.DOWN, null)
    }

    suspend fun enter(context: android.content.Context, session: Session, local: RouterConn, outside: Boolean): RouterConn {
        val binding = session.binding?.let { JSONObject(it) }
        val serial = binding?.optString("serial")
        val pinned = local.useHttps && !local.certFingerprint.isNullOrEmpty()
        stop(context)
        if (!outside) {
            val api = RouterApi(local)
            if (binding?.optString("local") == local.id) check(api.identity().first == serial) { "Router identity mismatch" }
            else api.systemSummary()
            return local
        }
        check(pinned) { "Set up pinned HTTPS first" }
        try {
            return withContext(Dispatchers.IO) {
                val token = session.token ?: throw ServerException("Sign in again")
                val row = ServerApi.routers(token).optJSONObject(0) ?: throw ServerException("Run setup first")
                check(!row.isNull("enrolled_at") && binding?.optString("local") == local.id &&
                    row.getString("serial") == serial && row.getInt("id") == binding.optInt("router")) { "Run setup first" }
                val ip = row.getString("tunnel_ip")
                val pair = session.vpnPrivateKey?.let { KeyPair(com.wireguard.crypto.Key.fromBase64(it)) } ?: KeyPair()
                val info = ServerApi.registerVpn(token, pair.publicKey.toBase64())
                session.vpnPrivateKey = pair.privateKey.toBase64()
                // Keep a single destination even with earlier servers returning a broader network.
                info.put("allowed_ips", "$ip/32")
                val config = buildConfig(pair.privateKey.toBase64(), info)
                backend(context).setState(PhoneTunnel, Tunnel.State.UP, config)
                val remote = local.copy(host = ip)
                check(RouterApi(remote).identity().first == serial) { "Router identity mismatch" }
                phoneIp = info.getString("tunnel_ip")
                remote
            }
        } catch (e: Exception) {
            withContext(NonCancellable) { runCatching { stop(context) } }
            throw e
        }
    }
}
