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

/** Calls to the aram-tek licensing server. Blocking: run on Dispatchers.IO. */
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

    fun uploadFile(token: String, serial: String, name: String, kind: String, source: String, bytes: ByteArray) {
        val body = JSONObject().put("serial", serial).put("name", name).put("kind", kind)
            .put("source", source).put("data", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
        val result = call("POST", "/account/files", body, token)
        check(result.getString("digest") == digest(bytes)) { "Backup checksum mismatch" }
    }

    fun files(token: String): JSONArray = call("GET", "/account/files", token = token).getJSONArray("items")

    fun downloadFile(token: String, id: Long): ByteArray {
        val result = call("GET", "/account/files/$id", token = token)
        val bytes = android.util.Base64.decode(result.getString("data"), android.util.Base64.DEFAULT)
        check(result.getString("digest") == digest(bytes)) { "Backup checksum mismatch" }
        return bytes
    }

    private fun digest(bytes: ByteArray) = java.security.MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    fun uploadSnapshot(token: String, body: JSONObject): Long =
        call("POST", "/account/snapshots", body, token).getLong("id")

    fun history(token: String): JSONArray =
        call("GET", "/account/snapshots", token = token).getJSONArray("items")

    fun rsc(token: String, id: Long): String =
        call("GET", "/account/snapshots/$id", token = token).getString("rsc")

    fun deleted(token: String): Boolean =
        call("GET", "/account/deletion", token = token).getBoolean("deleted")

    fun notifications(token: String, after: Long = 0): JSONArray =
        call("GET", "/account/notifications?after=$after", token = token).getJSONArray("items")

    fun sendEvents(token: String, events: JSONArray) {
        call("POST", "/account/events", JSONObject().put("events", events), token)
    }

    fun certificateScript(token: String, ip: String, port: Int): String =
        call("POST", "/account/certificate-script", JSONObject().put("ip", ip).put("port", port), token).getString("script")

    fun servicePlan(token: String, id: Int, options: JSONObject): JSONObject =
        call("POST", "/routers/$id/service-plan", options, token)

    fun verifyManagement(token: String, id: Int, port: Int, fingerprint: String, password: String) {
        val body = JSONObject().put("port", port).put("fingerprint", fingerprint).put("password", password)
        check(call("POST", "/routers/$id/verify-rest", body, token).getBoolean("verified"))
    }

    fun publicKey(): String = call("GET", "/licence/public-key").getString("public_key")

    /** Returns the session token. Throws ServerException (403 "account pending activation" while waiting). */
    fun login(email: String, password: String, clientId: String, deviceName: String): String =
        call("POST", "/auth/login", JSONObject()
            .put("email", email).put("password", password)
            .put("client_id", clientId).put("device_name", deviceName)).getString("token")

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
    fun routerScript(token: String, routerId: Int, automatic: Boolean = false): String {
        val endpoint = if (automatic) "automatic-script" else "script"
        val req = Request.Builder().url(BuildConfig.SERVER_URL + "/routers/$routerId/$endpoint")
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

    fun registerVpn(token: String): JSONObject =
        call("POST", "/account/vpn", JSONObject().put("managed", true), token = token)

    fun disconnectVpn(token: String) {
        call("DELETE", "/account/vpn", token = token)
    }
}
