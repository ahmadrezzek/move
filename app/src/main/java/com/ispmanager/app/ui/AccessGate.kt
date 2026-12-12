package com.ispmanager.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ispmanager.app.MainActivity
import com.ispmanager.app.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val stages = listOf("Checking router and licence", "Saving a recovery copy", "Checking HTTPS",
    "Testing the app user", "Creating a read-only server user", "Linking the tunnel",
    "Installing monitoring and backups", "Waiting for the first heartbeat", "Setup complete")

@Composable
fun AccessGate(vm: AppViewModel) {
    val context = LocalContext.current
    val session = remember { Session(context) }
    val setup = remember { RouterSetup(session) }
    val scope = rememberCoroutineScope()
    val local = vm.localConn()
    var page by remember { mutableStateOf(if (local == null) "setup" else "choose") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var stage by remember { mutableStateOf(-1) }
    var host by remember { mutableStateOf(local?.host ?: "192.168.88.1") }
    var port by remember { mutableStateOf(local?.port?.toString() ?: "443") }
    var tls by remember { mutableStateOf(true) }
    var username by remember { mutableStateOf("admin") }
    var password by remember { mutableStateOf("") }
    var plan by remember { mutableStateOf<SetupPreview?>(null) }

    fun change(next: String) {
        if (busy) return
        password = ""
        plan = null
        error = ""
        stage = -1
        page = next
    }
    fun runAction(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                error = when {
                    e is ServerException && e.code == 403 -> tr("No active licence")
                    e is ServerException && e.code == 401 -> tr("Sign in again")
                    e is ServerException || e is RouterException || e is IllegalStateException ||
                        e is IllegalArgumentException -> tr(e.message ?: "Connection failed")
                    else -> tr("Connection failed")
                }
                if (stage >= 0) { password = ""; stage = -1; plan = null }
            } finally { busy = false }
        }
    }
    fun connect(outside: Boolean) {
        if (local == null) return
        runAction { vm.enter(PhoneAccess.enter(context, session, local, outside), outside) }
    }
    BackHandler(enabled = busy || page == "manual" || page == "saved" || (page == "setup" && (local != null || plan != null))) {
        if (!busy) {
            if (plan != null) plan = null
            else change(if (local == null) "setup" else "choose")
        }
    }
    if (page == "manual") {
        AddRouterScreen { change(if (local == null) "setup" else "choose") }
        return
    }
    if (page == "saved") {
        RouterScreen(vm, onConnected = { change("choose") }, onBack = { change("setup") })
        return
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState())
        .padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Spacer(Modifier.height(12.dp))
        Icon(if (page == "choose") Icons.Filled.Wifi else Icons.Filled.Router, null,
            modifier = Modifier.size(42.dp), tint = Ui.Primary)
        Text(when(page) {
            "choose" -> "Choose connection"
            "done" -> "Setup complete"
            else -> "Router setup"
        }, fontWeight = FontWeight.ExtraBold, fontSize = 26.sp)
        when {
            page == "done" -> {
                SectionCard {
                    Text("Server registration confirmed", color = Ui.Good, fontWeight = FontWeight.Bold)
                    Text(local?.name.orEmpty())
                    Button({ vm.enter(requireNotNull(local), false) }, modifier = Modifier.fillMaxWidth()) { Text("Open dashboard") }
                }
            }
            page == "choose" && local != null -> {
                Text(local.name.ifBlank { local.host }, color = Ui.Muted, fontSize = 17.sp)
                SectionCard {
                    Text("Inside the network", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(local.host, color = Ui.Muted)
                    Button({ connect(false) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("Connect locally")
                    }
                }
                SectionCard {
                    Text("Outside the network", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text("VPN starts automatically for this router only.", color = Ui.Muted, fontSize = 13.sp)
                    OutlinedButton({
                        val activity = context as? MainActivity
                        if (activity == null) error = tr("Connection failed")
                        else activity.requestVpnPermission { granted ->
                            if (granted) connect(true) else error = tr("Permission to use the VPN was not granted")
                        }
                    }, enabled = !busy && "vpn" in LocalAccess.current.flags, modifier = Modifier.fillMaxWidth()) { Text("Connect from outside") }
                    if ("vpn" !in LocalAccess.current.flags) Text("Feature locked", color = Ui.Warn)
                }
                TextButton({ change("setup") }, enabled = !busy) { Text("Run setup again") }
            }
            stage >= 0 -> {
                SectionCard {
                    Text(stages[stage], fontWeight = FontWeight.Bold)
                    LinearProgressIndicator(progress = { (stage + 1f) / stages.size }, modifier = Modifier.fillMaxWidth())
                    Text("Keep this screen open until setup finishes.", color = Ui.Muted)
                }
            }
            else -> {
                val draft = RouterConn("", "", host.trim(), port.toIntOrNull() ?: 0, username.trim(), password, tls,
                    local?.takeIf { tls && it.host == host.trim() && it.port.toString() == port }?.certFingerprint)
                val preview = plan
                if (preview == null) {
                    Text("Join the router Wi-Fi. Administrator credentials are used only during setup.", color = Ui.Muted)
                    SectionCard {
                        Field(host, { host = it }, "Router address")
                        Field(port, { port = it.take(5) }, "Port", KeyboardType.Number)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("HTTPS", modifier = Modifier.weight(1f))
                            Switch(tls, { tls = it; port = if (it) "443" else "80" }, enabled = !busy)
                        }
                        if (!tls) Text("HTTP exposes the admin password on the local network. Only use an isolated trusted network.", color = Ui.Bad)
                        Field(username, { username = it }, "Username")
                        OutlinedTextField(password, { password = it }, singleLine = true, enabled = !busy,
                            label = { Text("Password") }, modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            visualTransformation = PasswordVisualTransformation())
                        Button({
                            runAction {
                                val result = setup.preview(draft)
                                if (host.trim() == draft.host && port.toIntOrNull() == draft.port && username.trim() == draft.username)
                                    plan = result
                            }
                        }, enabled = !busy && draft.port in 1..65535 && draft.username.isNotBlank() && password.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth()) { Text("Preview without changes") }
                    }
                    if (session.pendingSetup != null) {
                        Text("Previous setup needs review before retrying.", color = Ui.Warn)
                        Button({ runAction {
                            password = ""
                            val connection = setup.resume()
                            vm.saveConnection(connection)
                            if (vm.localConn()?.id != connection.id) vm.setActive(connection.id)
                            session.pendingSetup = null
                            page = "done"
                        } }, enabled = !busy) { Text("Verify and resume setup") }
                    }
                    TextButton({ change("manual") }, enabled = !busy) { Text("Manual setup · Copy script") }
                    TextButton({ change("saved") }, enabled = !busy) { Text("Manual connection") }
                    if (local != null) TextButton({ change("choose") }, enabled = !busy) { Text("Back") }
                } else {
                    SectionCard("Review setup") {
                        Text(preview.board + " · " + preview.version, fontWeight = FontWeight.Bold)
                        Text(preview.serial, color = Ui.Primary)
                        preview.pin?.let { Text("SHA-256  $it", color = Ui.Muted, fontSize = 11.sp) }
                        Text("A local backup will be created before changes.")
                        if (!tls) Text("Enable HTTPS with a new router certificate.")
                        Text(if (preview.enrolled) "Keep the existing tunnel and create a new app login."
                            else "Create separate users, connect the router and schedule backups.")
                        Button({
                            runAction {
                                val connection = setup.install(draft, preview) { stage = it }
                                password = ""
                                vm.saveConnection(connection)
                                if (vm.localConn()?.id != connection.id) vm.setActive(connection.id)
                                session.pendingSetup = null
                                plan = null
                                page = "done"
                            }
                        }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Apply setup") }
                        TextButton({ plan = null }, enabled = !busy) { Text("Back") }
                    }
                }
            }
        }
        if (busy && stage < 0) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (error.isNotBlank()) Text(error, color = Ui.Bad)
    }
}
