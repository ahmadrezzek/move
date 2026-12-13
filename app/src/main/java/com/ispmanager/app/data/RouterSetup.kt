package com.ispmanager.app.data

import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

data class SetupPreview(val serial: String, val board: String, val version: String, val pin: String?,
                        val existingId: Int?, val enrolled: Boolean)

private fun secret(bytes: Int) = ByteArray(bytes).also { SecureRandom().nextBytes(it) }
    .joinToString("") { "%02x".format(it) }

private fun json(vararg fields: Pair<String, Any>) = JSONObject().apply { fields.forEach { put(it.first, it.second) } }

internal suspend fun RouterApi.rows(path: String): List<JSONObject> {
    val data = JSONArray(call("GET", path))
    return (0 until data.length()).map { data.getJSONObject(it) }
}

suspend fun RouterApi.identity(): Triple<String, String, String> {
    val info = JSONObject(call("GET", "/system/resource"))
    val board = info.getString("board-name")
    val version = info.getString("version")
    fun value(raw: String, key: String): String {
        val obj = if (raw.trimStart().startsWith("[")) JSONArray(raw).getJSONObject(0) else JSONObject(raw)
        return obj.optString(key)
    }
    val serial = if (board.equals("CHR", true))
        SetupRules.identity(board, "", value(call("GET", "/system/license"), "system-id"))
    else SetupRules.identity(board, value(call("GET", "/system/routerboard"), "serial-number"), "")
    return Triple(serial, board, version)
}

class RouterSetup(private val session: Session) {
    suspend fun resume(): RouterConn {
        val d = JSONObject(requireNotNull(session.pendingSetup))
        val app = RouterConn(d.getString("local"), d.getString("board"), d.getString("host"), d.getInt("port"),
            d.getString("user"), d.getString("password"), true, d.getString("pin"))
        val api = RouterApi(app)
        val serial = d.getString("serial")
        check(api.identity().first == serial) { "Router identity unavailable" }
        val tasks = api.rows("/system/scheduler?.proplist=name,comment,disabled")
            .filter { AppStamp.original(it.optString("comment")) == app.id && it.optString("disabled") == "false" }
            .map { it.optString("name") }
        check(tasks.containsAll(listOf("aramtek-heartbeat","aramtek-backup","aramtek-daily"))) {
            "Review router and server before retrying"
        }
        val id = d.getInt("router")
        val auth = requireNotNull(session.token)
        val attempt = d.getString("attempt")
        withContext(Dispatchers.IO) {
            val state = ServerApi.setup(auth, id, "status", attempt)
            if (!state.optBoolean("confirmed")) {
                check(state.optBoolean("pending")) { "Review router and server before retrying" }
                check(state.optBoolean("heartbeat")) { "No heartbeat received" }
                check(ServerApi.setup(auth, id, "finish", attempt).getBoolean("confirmed"))
            }
        }
        session.binding = json("serial" to serial, "router" to id, "local" to app.id).toString()
        return app
    }

    internal suspend fun bootstrap(admin: RouterConn, contact: FirstContact): RouterConn {
        require(SetupRules.localIp(admin.host) && admin.host==contact.host && contact.mode==EntryMode.SSH)
        check(session.pendingSetup==null)
        val token=requireNotNull(session.token)
        val secure=withContext(Dispatchers.IO) {
            check(ServerApi.licenceTokens(token).length()>0) { "No active licence" }
            val bound=ServerApi.routers(token).optJSONObject(0)?.getString("serial")
            check(session.token==token)
            val (port,pin)=try {
                CertificateBootstrap.install(admin.host,admin.username,admin.password,contact.key,
                    bootstrapCommands(secret(5),bound),contact.port)
            } catch (_:com.jcraft.jsch.JSchException) { error("SSH failed. Check key and credentials.") }
            val ready=withTimeoutOrNull(18000L) {
                while(true) {
                    try {
                        check(FirstSetup.tlsPin(admin.host,port).equals(pin,true)) { "Saved router certificate mismatch" }
                        break
                    } catch (_:java.io.IOException) { delay(600) }
                }
                true
            }
            check(ready==true) { "Could not verify automatic HTTPS setup" }
            admin.copy(port=port,useHttps=true,certFingerprint=pin)
        }
        return secure
    }

    suspend fun preview(admin: RouterConn): SetupPreview {
        check(session.pendingSetup == null) { "Previous setup needs review before retrying." }
        require(SetupRules.localIp(admin.host)) { "Use a private IPv4 address" }
        val api = RouterApi(admin)
        val (serial, board, version) = api.identity()
        check(SetupRules.supported(version, admin.useHttps)) { "Unsupported RouterOS version" }
        val current = withContext(Dispatchers.IO) {
            val token = requireNotNull(session.token)
            val licences = ServerApi.licenceTokens(token)
            check(licences.length() > 0) { "No active licence" }
            ServerApi.routers(token).optJSONObject(0)
        }
        check(current == null || current.optString("serial") == serial) { "Another router is linked to this account" }
        val enrolled = current != null && !current.isNull("enrolled_at")
        api.rows("/user/group?.proplist=name")
        if (!enrolled) {
            check(api.rows("/interface/wireguard?.proplist=name").none { it.optString("name") == "wg-isp" } &&
                api.rows("/system/scheduler?.proplist=name").none { it.optString("name") in
                    listOf("aramtek-heartbeat", "aramtek-backup", "aramtek-daily", "aramtek-backup-bin") }) { "Existing setup detected" }
        }
        if (!admin.useHttps) {
            val svc = api.rows("/ip/service?name=www-ssl").single()
            check(svc.optString("disabled") == "true" && svc.optString("certificate") in listOf("", "none")) {
                "Use the existing HTTPS service"
            }
        }
        return SetupPreview(serial, board, version, api.seenFingerprint, current?.getInt("id"), enrolled)
    }

    suspend fun install(admin: RouterConn, plan: SetupPreview, step: (Int) -> Unit): RouterConn {
        val auth = requireNotNull(session.token)
        val attempt = secret(16)
        val tag = attempt.take(10)
        val user = "aram-app-$tag"
        val service = "aram-srv-$tag"
        val backup = "pre-aram-$tag"
        val rollback = mutableListOf<suspend () -> Unit>()
        val initial = admin.copy(certFingerprint = plan.pin)
        val first = RouterApi(initial)
        var api = first
        var address = initial
        var pendingId: Int? = null
        var finishing = false
        suspend fun add(path: String, body: JSONObject): String {
            val owner = api
            val id = JSONObject(owner.call("PUT", path, body)).getString(".id")
            rollback.add { owner.call("DELETE", "$path/$id") }
            return id
        }
        try {
            step(0)
            check(preview(initial) == plan) { "Configuration changed. Preview again." }
            step(1)
            first.createBackup(backup)
            check(withTimeoutOrNull(15000L) {
                while (true) {
                    val names=first.listBackupFiles().filter { it.sizeBytes>0 }.map { it.name }
                    if ("$backup.backup" in names && "$backup.rsc" in names) break
                    delay(500)
                }
                true
            }==true) { "Backup not verified" }
            step(2)
            if (!initial.useHttps) {
                val svc = first.rows("/ip/service?name=www-ssl").single()
                val cert = "aram-tls-$tag"
                add("/certificate", json("name" to cert, "common-name" to initial.host, "key-size" to "2048",
                    "key-usage" to "digital-signature,key-encipherment,tls-server,key-cert-sign,crl-sign"))
                first.call("POST", "/certificate/sign", json("numbers" to cert, "name" to cert))
                val path = "/ip/service/" + svc.getString(".id")
                val pin=withTimeoutOrNull(30000L) {
                    var raw=""
                    while (!raw.matches(Regex("[a-fA-F0-9]{64}"))) {
                        delay(500)
                        raw=first.rows("/certificate?name=$cert").single().optString("fingerprint").replace(":","")
                    }
                    raw.chunked(2).joinToString(":")
                } ?: error("Could not verify automatic HTTPS setup")
                val previous=svc.optString("address")
                val allowed=previous.ifBlank { "10.0.0.0/8,172.16.0.0/12,192.168.0.0/16" }
                rollback.add { first.call("PATCH", path, json("disabled" to "true", "certificate" to "none", "address" to previous)) }
                first.call("PATCH", path, json("certificate" to cert, "disabled" to "false", "address" to allowed))
                address = initial.copy(useHttps = true, port = svc.getInt("port"),certFingerprint=pin)
                api = RouterApi(address)
            }
            check(api.identity().first == plan.serial)
            address = address.copy(certFingerprint = requireNotNull(api.seenFingerprint))
            step(3)
            val app = address.copy(id = "aram-$tag", name = plan.board, username = user, password = secret(24))
            add("/user/group", json("name" to user, "policy" to "read,write,test,api,rest-api,sensitive,ftp"))
            add("/user", json("name" to user, "group" to user, "password" to app.password))
            check(RouterApi(app).identity().first == plan.serial)
            val id = plan.existingId ?: withContext(Dispatchers.IO) { ServerApi.addRouter(auth, plan.serial, plan.board) }
            val binding = json("serial" to plan.serial, "router" to id, "local" to app.id)
            if (!plan.enrolled) {
                step(4)
                val password = secret(24)
                add("/user/group", json("name" to service, "policy" to "read,rest-api"))
                add("/user", json("name" to service, "group" to service, "password" to password))
                step(5)
                val wg = add("/interface/wireguard", json("name" to "wg-isp", "comment" to "ARAM-TEK"))
                val key = api.rows("/interface/wireguard?.proplist=.id,public-key").single { it.getString(".id") == wg }.getString("public-key")
                check(wg.isNotBlank())
                pendingId = id
                session.pendingSetup = JSONObject(binding.toString()).put("attempt", attempt).put("backup", backup)
                    .put("board", app.name).put("host", app.host).put("port", app.port).put("pin", app.certFingerprint)
                    .put("user", app.username).put("password", app.password).toString()
                val cfg = withContext(Dispatchers.IO) {
                    ServerApi.setup(auth, id, "start", attempt, json("public_key" to key, "api_user" to service,
                        "api_password" to password, "port" to app.port))
                }
                add("/interface/wireguard/peers", json("interface" to "wg-isp", "public-key" to cfg.getString("server_public_key"),
                    "endpoint-address" to cfg.getString("endpoint"), "endpoint-port" to cfg.getInt("endpoint_port").toString(),
                    "allowed-address" to cfg.getString("allowed_ips"), "persistent-keepalive" to "25s", "comment" to "aramtek-server"))
                add("/ip/address", json("interface" to "wg-isp", "address" to cfg.getString("address") + "/32", "comment" to "aramtek"))
                step(6)
                val tasks = cfg.getJSONArray("tasks")
                check(tasks.length() == 3)
                for (i in 0 until tasks.length()) {
                    val t = tasks.getJSONObject(i)
                    val name = t.getString("name")
                    val fields = json("name" to name, "interval" to t.getString("interval"),
                        "on-event" to t.getString("source"), "comment" to AppStamp.mark("aram-$tag", "Scheduled Task"))
                    if (name == "aramtek-daily") fields.put("start-time", "03:17:00")
                    add("/system/scheduler", fields)
                }
                step(7)
                val ready = withTimeoutOrNull(95000L) {
                    var seen = false
                    while (!seen) {
                        delay(3500)
                        seen = withContext(Dispatchers.IO) { ServerApi.setup(auth, id, "status", attempt).optBoolean("heartbeat") }
                    }
                    true
                }
                check(ready == true) { "No heartbeat received" }
                finishing = true
                withContext(Dispatchers.IO) { check(ServerApi.setup(auth, id, "finish", attempt).getBoolean("confirmed")) }
            }
            session.binding = binding.toString()
            step(8)
            return app
        } catch (e: Exception) {
            var incomplete = false
            withContext(NonCancellable + Dispatchers.IO) {
                val id = pendingId
                if (id != null) {
                    try {
                        val state = ServerApi.setup(auth, id, "status", attempt)
                        if (state.optBoolean("pending")) ServerApi.setup(auth, id, "abort", attempt)
                        else if (finishing || state.optBoolean("confirmed")) incomplete = true
                        if (!incomplete) session.pendingSetup = null
                    } catch (_: Exception) { incomplete = true }
                }
                if (!incomplete) for (undo in rollback.asReversed()) {
                    try { undo() } catch (_: Exception) { incomplete = true }
                }
            }
            if (e is CancellationException) throw e
            val reason = if (e is IllegalStateException || e is IllegalArgumentException || e is RouterException) tr(e.message.orEmpty()) else tr("Setup failed")
            val result = if (incomplete) "Review router and server before retrying" else "Changes reverted"
            throw RouterException(reason + " · " + tr(result) + " · " + backup)
        }
    }
}
