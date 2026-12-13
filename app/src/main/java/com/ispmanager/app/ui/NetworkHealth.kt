package com.ispmanager.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ispmanager.app.BuildConfig
import com.ispmanager.app.data.*
import kotlinx.coroutines.*

@Composable
internal fun NetworkHealth(vm: AppViewModel) {
    val conn = vm.activeConn() ?: return
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("health", 0) }
    val key = remember(conn) { java.util.UUID.nameUUIDFromBytes((Session(context).activityScope + "/" + conn.id).toByteArray()).toString() }
    var target by remember(key) { mutableStateOf(prefs.getString(key, "").orEmpty()) }
    var draft by remember(key) { mutableStateOf(target) }
    val valid = draft.isBlank() || android.util.Patterns.IP_ADDRESS.matcher(draft.trim()).matches() ||
        android.util.Patterns.DOMAIN_NAME.matcher(draft.trim()).matches()
    val server = remember { java.net.URI(BuildConfig.SERVER_URL).host }
    var hosts by remember(conn, target) { mutableStateOf(listOf("8.8.8.8", server, "", target)) }
    var results by remember(conn, target) { mutableStateOf(List<PingResult?>(4) { null }) }
    LaunchedEffect(conn, target) {
        val api = RouterApi(conn)
        while (isActive) {
            val gw = try { api.gatewayAddress() } catch (e: CancellationException) { throw e } catch (_: Exception) { "" }
            val addresses = listOf("8.8.8.8", server, gw, target)
            val samples = addresses.map { host ->
                async {
                    if (host.isBlank()) null else try { api.ping(host, 4) }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                }
            }.awaitAll()
            hosts = addresses
            results = samples
            delay(10000)
        }
    }
    SectionCard("Network health") {
        listOf("Google", "Server", "Gateway", "Custom target").forEachIndexed { i, label ->
            val r = results[i]
            val ms = r?.avgMs
            val color = when {
                r == null -> Ui.Muted
                r.received == 0 -> Ui.Bad
                r.lossPercent > 0 || ms == null || ms > (if (i == 2) 30 else 100) -> Ui.Warn
                else -> Ui.Good
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("●", color = color, fontSize = 18.sp)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(label)
                    Text(hosts[i].ifBlank { "—" }, color = Ui.Muted, fontSize = 12.sp)
                }
                Text(if (r == null) "—" else (ms?.let { "%.1f ms".format(it) } ?: "—") + " · " + r.lossPercent + "%", color = color)
            }
        }
        Text("Router ping · packet loss · 4 probes", fontSize = 12.sp, color = Ui.Muted)
        OutlinedTextField(draft, { draft = it.take(253) }, singleLine = true, isError = !valid,
            label = { Text("Custom target") }, modifier = Modifier.fillMaxWidth())
        TextButton({ target = draft.trim(); prefs.edit().putString(key, target).apply() },
            enabled = valid && draft.trim() != target) { Text("Save") }
        ProbeHistory(vm, conn, target)
    }
}
