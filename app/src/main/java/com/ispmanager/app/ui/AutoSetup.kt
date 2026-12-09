package com.ispmanager.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import org.json.JSONObject
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.ispmanager.app.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun AutoSetup(serial: String, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ar = I18n.current == Lang.AR
    var report by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var ppp by remember { mutableStateOf("") }
    var hotspot by remember { mutableStateOf("") }
    var pppNetwork by remember { mutableStateOf("192.168.70.0") }
    var hotspotNetwork by remember { mutableStateOf("192.168.80.0") }
    var approvedConnection by remember { mutableStateOf<RouterConn?>(null) }

    fun run(confirmed: Boolean) {
        val options = JSONObject()
        if (ppp.isNotBlank()) options.put("pppoe", JSONObject().put("iface", ppp.trim()).put("network", pppNetwork.trim()))
        if (hotspot.isNotBlank()) options.put("hotspot", JSONObject().put("iface", hotspot.trim()).put("network", hotspotNetwork.trim()))
        busy = true
        message = ""
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val store = ConnectionStore(context)
                    val conn = store.loadAll().singleOrNull { it.id == store.loadActiveId() }
                        ?: error("Select a local router first")
                    check(conn.useHttps && !conn.certFingerprint.isNullOrBlank()) { "Test and save the HTTPS connection first" }
                    if (confirmed) check(conn == approvedConnection) { "Router changed. Repeat preflight." }
                    val api = RouterApi(conn)
                    check(api.serialNumber().equals(serial, true)) { "Router serial mismatch" }
                    val token = requireNotNull(Session(context).token)
                    val routers = ServerApi.routers(token)
                    val row = (0 until routers.length()).map { routers.getJSONObject(it) }
                        .single { it.getString("serial").equals(serial, true) }
                    val id = row.getInt("id")
                    val plan = ServerApi.servicePlan(token, id, options)
                    val setup = NetworkSetup(api, plan.getJSONArray("steps"))
                    setup.inspect()
                    if (!confirmed) return@withContext conn to (api.preflight() + "\n" + options.toString(2))
                    RouterArchive.capture(context, api, "before-enrollment")
                    if (!plan.getBoolean("enrolled")) {
                        api.enrollNewRouter(ServerApi.routerScript(token, id, automatic = true))
                    }
                    api.checkEnrollment()
                    setup.apply(token, id)
                    conn to ""
                }
                if (confirmed) onDone() else {
                    approvedConnection = result.first
                    report = result.second
                }
            } catch (e: Exception) {
                message = e.message ?: "Setup failed"
            } finally { busy = false }
        }
    }
    Column(Modifier.padding(12.dp)) {
        Text(if (ar) "اترك اسم الواجهة فارغاً لتخطّي الخدمة. اختر واجهات مشتركين غير مستخدمة." else
            "Use unused subscriber interfaces. Leave an interface blank to skip its service.")
        OutlinedTextField(ppp, { ppp = it }, enabled = !busy, label = { Text("PPPoE interface") })
        if (ppp.isNotBlank()) OutlinedTextField(pppNetwork, { pppNetwork = it }, enabled = !busy, label = { Text("PPPoE /24") })
        OutlinedTextField(hotspot, { hotspot = it }, enabled = !busy, label = { Text("Hotspot interface") })
        if (hotspot.isNotBlank()) OutlinedTextField(hotspotNetwork, { hotspotNetwork = it }, enabled = !busy, label = { Text("Hotspot /24") })
        Button(enabled = !busy, onClick = { run(false) }) {
            Text(if (ar) "فحص الراوتر المحلي للربط التلقائي" else "Check local router for automatic enrollment")
        }
        if (busy) Text(if (ar) "جارٍ التنفيذ…" else "Working…")
        if (message.isNotBlank()) Text(message)
    }
    report?.let { summary ->
        AlertDialog(onDismissRequest = { report = null },
            title = { Text(if (ar) "مراجعة قبل الربط" else "Review before enrollment") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(summary)
                Text(if (ar) "سيُنشأ حساب sysmon_rest للقراءة من الخادم فقط. سرعة ملف PPPoE هي 5M/5M." else
                    "Create a read-only sysmon_rest login restricted to the hub. PPPoE profile rate is 5M/5M.")
                Text(if (ar) "سيُنشئ التطبيق نسخة احتياطية ونفق WireGuard ومهمة مراقبة." else
                    "Create a backup, WireGuard tunnel and heartbeat schedule.")
            } },
            confirmButton = { TextButton(onClick = { report = null; run(true) }) { Text(if (ar) "متابعة" else "Continue") } },
            dismissButton = { TextButton(onClick = { report = null }) { Text(if (ar) "إلغاء" else "Cancel") } })
    }
}
