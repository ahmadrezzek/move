package com.ispmanager.app.data

import com.ispmanager.app.BuildConfig
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** code 0 means the server could not be reached (no network). */
class ServerException(message: String, val code: Int = 0) : Exception(message)

/** Calls to the ARAM-TEK licensing server. Blocking: run on Dispatchers.IO. */
object ServerApi {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private fun call(method: String, path: String, body: JSONObject? = null, token: String? = null): JSONObject {
        val req = Request.Builder().url(BuildConfig.SERVER_URL + path)
        if (token != null) req.header("Authorization", "Bearer $token")
        if (method == "GET") req.get()
        else req.method(method, (body ?: JSONObject()).toString().toRequestBody(jsonType))
        val res = try {
            http.newCall(req.build()).execute()
        } catch (e: IOException) {
            throw ServerException("could not reach the server")
        }
        val text = try {
            res.use { it.body?.string().orEmpty() }
        } catch (e: IOException) {
            throw ServerException("could not reach the server")
        }
        val data = try { JSONObject(text) } catch (_: Exception) { JSONObject() }
        if (!res.isSuccessful) throw ServerException(data.optString("error", "HTTP ${res.code}"), res.code)
        return data
    }

    fun sendEvents(token: String, events: JSONArray) {
        val response = call("POST", "/account/events", JSONObject().put("events", events), token)
        if (!response.has("stored")) throw ServerException("Missing event acknowledgement")
    }

    fun events(token: String): List<ActivityEntry> {
        val rows = call("GET", "/account/events", token = token).getJSONArray("events")
        return (0 until rows.length()).map { i ->
            val e = rows.getJSONObject(i)
            ActivityEntry(java.time.Instant.parse(e.getString("at")).toEpochMilli(), e.getString("detail"))
        }
    }

    fun setup(auth: String, id: Int, action: String, attempt: String, body: JSONObject = JSONObject()): JSONObject =
        call("POST", "/routers/$id/setup/$action", body.put("attempt", attempt), auth)

    fun account(token: String) = call("GET", "/account", token = token)

    fun updateAccount(token: String, password: Boolean, body: JSONObject) {
        val route = if (password) "/account/password" else "/account/profile"
        if (!call("POST", route, body, token).optBoolean("updated")) throw ServerException("Update failed")
    }

    fun publicKey(): String = call("GET", "/licence/public-key").getString("public_key")

    /** Returns the session token. Throws ServerException (403 "account pending activation" while waiting). */
    fun login(email: String, password: String, clientId: String, deviceName: String): JSONObject =
        call("POST", "/auth/login", JSONObject()
            .put("email", email).put("password", password)
            .put("client_id", clientId).put("device_name", deviceName))

    fun signup(email: String, phone: String, fullName: String, networkName: String, password: String) {
        call("POST", "/auth/signup", JSONObject()
            .put("email", email).put("phone", phone).put("full_name", fullName)
            .put("network_name", networkName).put("password", password))
    }

    /** One signed licence token per active licence of the account. */
    fun licenceTokens(token: String): JSONArray = call("GET", "/licence/tokens", token = token).getJSONArray("licences")

    fun logout(token: String) {
        call("DELETE", "/auth/device", token = token)
    }

    /** Routers of this account: id, name, serial, tunnel_ip, last_seen (ISO time or null), latency_ms. */
    fun ledger(token: String, router: Int, body: JSONObject) =
        call("POST", "/routers/$router/ledger", body, token)

    fun health(token: String, router: Int, action: String, body: JSONObject = JSONObject()): JSONObject =
        call(if (action=="history") "GET" else "POST", "/routers/$router/health/$action", body, token)

    fun backups(token: String, router: Int): JSONArray =
        call("GET", "/routers/$router/backups", token = token).getJSONArray("backups")

    fun routers(token: String): JSONArray {
        val req = Request.Builder().url(BuildConfig.SERVER_URL + "/routers")
            .header("Authorization", "Bearer $token").get().build()
        val res = try { http.newCall(req).execute() } catch (e: IOException) {
            throw ServerException("could not reach the server")
        }
        val text = try { res.use { it.body?.string().orEmpty() } } catch (e: IOException) {
            throw ServerException("could not reach the server")
        }
        if (!res.isSuccessful) throw ServerException("HTTP ${res.code}", res.code)
        return JSONArray(text)
    }

    /** Adds a router by serial. The serial must have a licence of this account. Returns the router id. */
    fun addRouter(token: String, serial: String, name: String): Int =
        call("POST", "/routers", JSONObject().put("serial", serial).put("name", name), token = token).getInt("id")

    /** Enrollment script for one router. Paste it into the router's terminal. Valid for a limited time. */
    fun routerScript(token: String, routerId: Int): String {
        val req = Request.Builder().url(BuildConfig.SERVER_URL + "/routers/$routerId/script")
            .header("Authorization", "Bearer $token").get().build()
        val res = try { http.newCall(req).execute() } catch (e: IOException) {
            throw ServerException("could not reach the server")
        }
        val text = try { res.use { it.body?.string().orEmpty() } } catch (e: IOException) {
            throw ServerException("could not reach the server")
        }
        if (!res.isSuccessful) {
            val msg = try { JSONObject(text).optString("error", "HTTP ${res.code}") } catch (_: Exception) { "HTTP ${res.code}" }
            throw ServerException(msg, res.code)
        }
        return text
    }

    /** Registers this phone's public key. The server returns the tunnel address and hub settings. */
    fun registerVpn(token: String, publicKey: String): JSONObject =
        call("POST", "/account/vpn", JSONObject().put("public_key", publicKey), token = token)
}
