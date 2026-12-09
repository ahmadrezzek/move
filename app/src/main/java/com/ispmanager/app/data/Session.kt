package com.ispmanager.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.util.UUID

/** The signed-in account on this phone. Encrypted at rest. The subscriber data never lives here. */
class Session(private val context: Context) {
    private val prefs: SharedPreferences = EncryptedSharedPreferences.create(
        context,
        "account_prefs",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    var token: String?
        get() = prefs.getString("token", null)
        set(v) { prefs.edit().putString("token", v).apply() }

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

    fun wipeDeletedAccount(expectedToken: String) {
        if (token != expectedToken) return
        context.stopService(android.content.Intent(context, com.ispmanager.app.service.MonitorService::class.java))
        ConnectionStore(context).apply {
            saveAll(emptyList())
            saveActiveId(null)
        }
        SectorSecrets(context).clear()
        for (name in listOf("event_log_v2", "activity_log", "sales_v1", "quality_log", "widget_state",
            "hotspot_template", "card_template", "monitor_prefs")) {
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
        for (name in listOf("usage.json", "card-template.jpg")) context.deleteFile(name)
        clearSession()
    }

    fun clearSession() {
        val id = clientId
        prefs.edit().clear().putString("client_id", id).commit()
    }

    fun queueSnapshot(name: String, data: String) {
        check(prefs.edit().putString("pending:$name", data).commit())
    }

    fun pendingSnapshots(): Map<String, String> = prefs.all.entries
        .filter { it.key.startsWith("pending:") }
        .associate { it.key.removePrefix("pending:") to it.value.toString() }

    fun markSynced(name: String, id: Long) {
        val value = prefs.getString("pending:$name", null) ?: return
        val edit = prefs.edit().remove("pending:$name").putString("snapshot:$id", value)
        prefs.all.keys.filter { it.startsWith("snapshot:") }
            .sortedByDescending { it.substringAfter(':').toLong() }.drop(41).forEach { edit.remove(it) }
        edit.apply()
    }

    fun cachedRsc(id: Long): String? = prefs.getString("snapshot:$id", null)?.let {
        org.json.JSONObject(it).getString("rsc")
    }

    /** The phone's WireGuard private key. Delivered over HTTPS and stored in encrypted preferences. */
    var vpnPrivateKey: String?
        get() = prefs.getString("vpn_private", null)
        set(v) { prefs.edit().putString("vpn_private", v).apply() }

    /** Hub settings and tunnel address returned by the server, as JSON. */
    var vpnInfo: String?
        get() = prefs.getString("vpn_info", null)
        set(v) { prefs.edit().putString("vpn_info", v).apply() }
}
