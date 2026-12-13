package com.ispmanager.app.data

import java.security.SecureRandom
object TempOpen {
    const val MIN_PORT = 20000
    const val MAX_PORT = 29999

    private val random = SecureRandom()

    fun newToken(): String {
        val chars = "abcdefghijkmnpqrstuvwxyz23456789"
        return buildString { repeat(6) { append(chars[random.nextInt(chars.length)]) } }
    }

    /** A random port in the range that is free according to [used], or null when every try was taken. */
    fun pickPort(used: Set<Int>): Int? {
        repeat(40) {
            val p = MIN_PORT + random.nextInt(MAX_PORT - MIN_PORT + 1)
            if (p !in used) return p
        }
        return null
    }

    fun valid(phone: String, router: String, target: String) =
        listOf(phone, router, target).all(SetupRules::localIp) &&
        target != phone && target != router && phone != router &&
        target.substringBeforeLast('.') != router.substringBeforeLast('.') &&
        target.substringBeforeLast('.') != phone.substringBeforeLast('.')
}

// One slot per phone. A fresh list name prevents old rules from reactivating.
// Activate last so an interrupted installation cannot grant partial access.
internal suspend fun RouterApi.openDevice(phone: String, router: String, target: String, tls: Boolean): String {
    require(TempOpen.valid(phone, router, target))
    val nat = "/ip/firewall/nat"
    val filter = "/ip/firewall/filter"
    val lists = "/ip/firewall/address-list"
    val tag = "ARAM-TEK temporary web access for $phone"
    val group = "aram-web-" + TempOpen.newToken()
    val used = (rows("$nat?.proplist=dst-port").map { it.optString("dst-port") } +
        rows("/ip/service?.proplist=port").map { it.optString("port") })
        .flatMap { it.split(',') }.mapNotNull { it.toIntOrNull() }.toSet()
    val listen = requireNotNull(TempOpen.pickPort(used))
    val port = if (tls) "443" else "80"
    closeDevice(phone)
    suspend fun rule(path: String, chain: String, action: String, dest: String, dstPort: String) {
        val body = org.json.JSONObject().put("chain", chain).put("action", action)
            .put("protocol","tcp").put("src-address",phone).put("src-address-list",group)
            .put("dst-address",dest).put("dst-port",dstPort).put("comment",tag)
        if (chain != "srcnat") body.put("in-interface","wg-isp")
        if (chain == "dstnat") body.put("to-addresses",target).put("to-ports",port)
        if (chain == "forward") body.put("connection-nat-state","dstnat")
        call("PUT", path, body)
    }
    rule(nat, "dstnat", "dst-nat", router, listen.toString())
    rule(nat, "srcnat", "masquerade", target, port)
    rule(filter, "forward", "accept", target, port)
    call("PUT", lists, org.json.JSONObject().put("list",group).put("address",phone)
        .put("timeout","30m").put("comment",tag))
    return (if (tls) "https" else "http") + "://$router:$listen"
}

internal suspend fun RouterApi.closeDevice(phone: String) {
    require(SetupRules.localIp(phone))
    val tag = "ARAM-TEK temporary web access for $phone"
    for (path in listOf("/ip/firewall/address-list","/ip/firewall/nat","/ip/firewall/filter")) {
        rows("$path?.proplist=.id,comment").filter { it.optString("comment") == tag }.forEach {
            call("DELETE", path + "/" + it.getString(".id"))
        }
    }
}
