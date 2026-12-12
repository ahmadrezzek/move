package com.ispmanager.app.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.sp
import com.ispmanager.app.data.ServerApi
import com.ispmanager.app.data.Session
import com.ispmanager.app.data.tr
import kotlinx.coroutines.*
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId

private fun offlineLicences(session: Session): List<String> = runCatching {
    val pem = session.publicKeyPem ?: return emptyList()
    val tokens = org.json.JSONArray(session.licenceTokens ?: "[]")
    (0 until tokens.length()).mapNotNull { i ->
        val token = tokens.getJSONObject(i).getString("token")
        val payload = com.ispmanager.app.data.LicenceCheck.verify(token, pem) ?: return@mapNotNull null
        val end = Instant.parse(payload.getString("licence_expires_at"))
        payload.optString("plan") + "  ·  " + tr("Expires on %s", end.atZone(ZoneId.systemDefault()).toLocalDate())
    }
}.getOrDefault(emptyList())

@Composable
private fun SecretField(label: String, value: String, enabled: Boolean, change: (String) -> Unit) {
    OutlinedTextField(value, change, label = { Text(label) }, singleLine = true, enabled = enabled,
        modifier = Modifier.fillMaxWidth(), visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
}

@Composable
internal fun AccountPanel() {
    val context = LocalContext.current
    val session = remember { Session(context) }
    val scope = rememberCoroutineScope()
    var account by remember { mutableStateOf<JSONObject?>(null) }
    var cached by remember { mutableStateOf<List<String>>(emptyList()) }
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var network by remember { mutableStateOf("") }
    var current by remember { mutableStateOf("") }
    var next by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var tab by remember { mutableStateOf(0) }

    fun request(update: Boolean) {
        if (busy) return
        val auth = session.token ?: run { error = "Sign in again"; return }
        val changing = tab == 1
        val body = JSONObject().put("current_password", current)
        if (changing) body.put("new_password", next)
        else body.put("full_name", name.trim()).put("network_name", network.trim()).put("phone", phone)
        busy = true
        status = ""
        error = ""
        scope.launch {
            try {
                if (update) {
                    withContext(Dispatchers.IO) { ServerApi.updateAccount(auth, changing, body) }
                    current = ""; next = ""; repeat = ""
                    status = if (changing) "Password changed" else "Account details saved"
                }
                if (!update || !changing) {
                    val data = withContext(Dispatchers.IO) { ServerApi.account(auth) }
                    name = data.optString("full_name")
                    network = data.optString("network_name")
                    phone = data.optString("phone")
                    account = data
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Could not reach the server"
                if (account == null && e is com.ispmanager.app.data.ServerException && e.code == 0) {
                    cached = withContext(Dispatchers.IO) { offlineLicences(session) }
                }
            } finally { busy = false }
        }
    }

    LaunchedEffect(Unit) { request(false) }
    SectionCard("Licences") {
        val access = LocalAccess.current
        if (access.name.isNotBlank()) Text(access.name, color = Ui.Primary)
        val info = account
        if (info == null && cached.isNotEmpty()) {
            Text("Last verified licences", color = Ui.Warn)
            cached.forEach { Text(it, fontSize = 13.sp) }
        }
        if (info != null) {
            Text(info.optString("email"), color = Ui.Muted)
            val licences = info.getJSONArray("licences")
            if (licences.length() == 0) Text("No licences yet", color = Ui.Warn)
            for (i in 0 until licences.length()) {
                val licence = licences.getJSONObject(i)
                val end = runCatching { Instant.parse(licence.optString("expires_at")) }.getOrNull() ?: continue
                val active = licence.optString("status") == "active" && Instant.now() < end
                Text((if (active && access.name.isNotBlank()) access.name else licence.optString("plan")) + "  ·  " + tr(if (active) "Active" else "Expired or suspended"),
                    color = if (active) Ui.Good else Ui.Warn)
                Text(tr("Expires on %s", end.atZone(ZoneId.systemDefault()).toLocalDate()), fontSize = 13.sp)
            }
        }
        OutlinedButton(onClick = { request(false) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text(if (busy) "Loading..." else "Refresh")
        }
    }
    if (account != null) {
        SegmentTabs(listOf(tr("Profile details"), tr("Password")), tab) {
            if (!busy) {
                tab = it
                current = ""; next = ""; repeat = ""; status = ""; error = ""
            }
        }
        SectionCard {
            val min = account?.optInt("min_password", 8) ?: 8
            if (tab == 0) {
                Field(name, { if (!busy) name = it.take(80) }, "Full name")
                Field(network, { if (!busy) network = it.take(80) }, "Network name")
                Field(phone, { if (!busy) phone = it }, "Phone (with country code)", KeyboardType.Phone)
            } else {
                Text(tr("At least %s characters. Other devices and web sessions will sign out.", min), color = Ui.Muted, fontSize = 13.sp)
            }
            SecretField("Current password", current, !busy) { current = it }
            if (tab == 1) {
                SecretField("New password", next, !busy) { next = it }
                SecretField("Confirm password", repeat, !busy) { repeat = it }
                if (repeat.isNotEmpty() && repeat != next) Text("Passwords do not match", color = Ui.Bad)
            }
            val valid = if (tab == 0) name.isNotBlank() && network.isNotBlank() && phone.isNotBlank()
                else next.length in min..256 && next == repeat && next != current
            Button(onClick = { request(true) }, enabled = !busy && current.isNotEmpty() && valid,
                modifier = Modifier.fillMaxWidth()) { Text(if (tab == 0) "Save" else "Change password") }
        }
    }
    if (status.isNotEmpty()) Text(status, color = Ui.Good)
    if (error.isNotEmpty()) Text(error, color = Ui.Bad)
}
