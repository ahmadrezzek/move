package com.ispmanager.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.util.UUID

/** The signed-in account on this phone. Encrypted at rest. The subscriber data never lives here. */
class Session(context: Context) {
    private val prefs: SharedPreferences = EncryptedSharedPreferences.create(
        context,
        "account_prefs",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    val token: String?
        get() = prefs.getString("token", null)

    fun signIn(auth: String, id: Long) {
        prefs.edit().putLong("account_id", id).putString("token", auth).apply()
    }

    val activityScope: String
        get() = prefs.getLong("account_id", 0L).takeIf { it > 0 }?.toString() ?: token.orEmpty()

    // Encrypted outbox. Bind each batch to its original session, even across sign-outs.
    private fun keyFor(auth: String): String? {
        val scope = activityScope
        if (auth != token) return null
        return "events_" + UUID.nameUUIDFromBytes(scope.toByteArray())
    }

    @Synchronized
    fun enqueue(action: String, subscriber: String) {
        val auth = token ?: return
        val key = keyFor(auth) ?: return
        val queue = org.json.JSONArray(prefs.getString(key, "[]") ?: "[]")
        queue.put(org.json.JSONObject().put("id", UUID.randomUUID().toString())
            .put("time", System.currentTimeMillis()).put("action", action)
            .put("subscriber", subscriber.filterNot { it.isISOControl() }.take(100)))
        prefs.edit().putString(key, queue.toString()).apply()
    }

    @Synchronized
    private fun batch(key: String): org.json.JSONArray {
        val queue = org.json.JSONArray(prefs.getString(key, "[]") ?: "[]")
        val result = org.json.JSONArray()
        repeat(minOf(queue.length(), 50)) { result.put(queue.getJSONObject(it)) }
        return result
    }

    @Synchronized
    private fun acknowledge(key: String, sent: org.json.JSONArray) {
        val queue = org.json.JSONArray(prefs.getString(key, "[]") ?: "[]")
        val pending = org.json.JSONArray()
        for (i in sent.length() until queue.length()) pending.put(queue.getJSONObject(i))
        prefs.edit().putString(key, pending.toString()).apply()
    }

    fun syncEvents(auth: String, refresh: Boolean): List<ActivityEntry>? {
        val key = keyFor(auth) ?: return null
        var changed = refresh
        while (token == auth) {
            val sent = batch(key)
            if (sent.length() == 0) break
            ServerApi.sendEvents(auth, sent)
            acknowledge(key, sent)
            changed = true
        }
        return if (changed && token == auth) ServerApi.events(auth) else null
    }

    /** Last licence list received from the server, used while offline within the grace period. */
    var licenceTokens: String?
        get() = prefs.getString("licences", null)
        set(v) { prefs.edit().putString("licences", v).apply() }

    /** The licence server's public key (PEM). Public, so it is cached for offline checks. */
    var publicKeyPem: String?
        get() = prefs.getString("pubkey", null)
        set(v) { prefs.edit().putString("pubkey", v).apply() }

    /** Stable id for this phone, sent at login so the server can count devices. */
    val clientId: String
        get() = prefs.getString("client_id", null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString("client_id", it).apply()
        }

    fun clearSession() {
        prefs.edit().remove("token").remove("account_id").remove("licences").apply()
    }

    private fun scoped(key: String) = key + "_" + UUID.nameUUIDFromBytes(activityScope.toByteArray())
    var binding: String?
        get() = prefs.getString(scoped("binding"), null)
        set(value) { prefs.edit().putString(scoped("binding"), value).commit() }

    var pendingSetup: String?
        get() = prefs.getString(scoped("setup"), null)
        set(value) { prefs.edit().putString(scoped("setup"), value).commit() }

    /** The phone's WireGuard private key. Generated on this phone and never sent anywhere. */
    var vpnPrivateKey: String?
        get() = prefs.getString(scoped("vpn_private"), null)
        set(v) { prefs.edit().putString(scoped("vpn_private"), v).apply() }

    /** Hub settings and tunnel address returned by the server, as JSON. */
    var vpnInfo: String?
        get() = prefs.getString(scoped("vpn_info"), null)
        set(v) { prefs.edit().putString(scoped("vpn_info"), v).apply() }
}
