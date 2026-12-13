package com.ispmanager.app.ui
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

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
    var host by remember { mutableStateOf(local?.host ?: guessRouterAddress(context).takeIf(SetupRules::localIp) ?: "192.168.88.1") }
    var port by remember { mutableStateOf(local?.port?.toString() ?: "443") }
    val defaultPort=local?.port?.toString() ?: "443"
    var mode by remember { mutableStateOf(EntryMode.AUTO) }
    var contact by remember { mutableStateOf<FirstContact?>(null) }
    var advanced by remember { mutableStateOf(false) }
    var username by remember { mutableStateOf("admin") }
    var password by remember { mutableStateOf("") }
    var plan by remember { mutableStateOf<SetupPreview?>(null) }

    fun change(next: String) {
        if (busy) return
        password = ""
        plan = null
        error = ""
        stage = -1
        contact = null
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
                    e is IllegalStateException && e.message=="Use the saved secure connection" -> tr("Use the saved secure connection")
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
                val draft = RouterConn("", "", host.trim(), port.toIntOrNull() ?: 0, username.trim(), password, true,null)
                val preview = plan
                if (preview == null) {
                    Text("Join the router Wi-Fi. Administrator credentials are used only during setup.", color = Ui.Muted)
                    SectionCard {
                        val found=contact
                        if (found==null) {
                            Text("Automatic setup can create the router certificate.",color=Ui.Primary)
                            Field(host, { if(!busy) host=normalizeDigits(it) }, "Router address")
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Text("Custom connection",modifier=Modifier.weight(1f))
                                Switch(advanced,{ advanced=it; mode=EntryMode.AUTO; port=defaultPort },enabled=!busy)
                            }
                            if(advanced) {
                                PickerField(tr("Connection method"),tr(mode.label),EntryMode.entries,{tr(it.label)},{
                                    if(!busy) { mode=it; port=if(it==EntryMode.AUTO) defaultPort else it.port.toString() }
                                })
                                if(mode!=EntryMode.AUTO) Field(port,{if(!busy) port=it.take(5)},"Port",KeyboardType.Number)
                            }
                            Button({
                                runAction {
                                    val saved=vm.connections.value.firstOrNull { it.host==draft.host && !it.certFingerprint.isNullOrBlank() }
                                    val target=if(mode==EntryMode.AUTO) saved?.port ?: 443 else draft.port
                                    contact=FirstSetup.find(draft.host,mode,target,saved?.certFingerprint)
                                }
                            },enabled=!busy && draft.port in 1..65535 && session.pendingSetup==null,modifier=Modifier.fillMaxWidth()) {
                                Text("Detect connection")
                            }
                        } else {
                            Text("${found.host} · ${found.mode.label} · ${found.port}",fontWeight=FontWeight.Bold)
                            if(found.mode==EntryMode.HTTP) Text("HTTP exposes the admin password on the local network. Only use an isolated trusted network.",color=Ui.Bad)
                            else {
                                Text(if(found.mode==EntryMode.SSH) "Check the SSH host key before continuing." else "Verify the router certificate fingerprint.")
                                Text("SHA-256  "+found.fingerprint,color=Ui.Muted,fontSize=12.sp)
                            }
                            if(found.mode==EntryMode.SSH) Text("Creates a local backup and enables HTTPS before the setup preview. This change remains if you cancel.",color=Ui.Warn)
                            Field(username, { if(!busy) username=it }, "Username")
                            OutlinedTextField(password,{password=it},singleLine=true,enabled=!busy,
                                label={ Text("Password") },modifier=Modifier.fillMaxWidth(),
                                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),
                                visualTransformation=PasswordVisualTransformation())
                            Button({
                                runAction {
                                    val admin=if(found.mode==EntryMode.SSH) {
                                        val secured=setup.bootstrap(draft,found)
                                        contact=FirstContact(secured.host,secured.port,EntryMode.TLS,requireNotNull(secured.certFingerprint))
                                        secured
                                    } else found.pinned(draft)
                                    plan=setup.preview(admin)
                                }
                            }, enabled=!busy && draft.username.isNotBlank() && password.isNotEmpty(),modifier=Modifier.fillMaxWidth()) {
                                Text(when(found.mode) {
                                    EntryMode.SSH -> "Trust key and prepare HTTPS"
                                    EntryMode.HTTP -> "I accept local HTTP for setup"
                                    else -> "Verify and preview"
                                })
                            }
                            TextButton({contact=null;password="";error=""},enabled=!busy) { Text("Change connection") }
                        }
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
                        if (contact?.mode==EntryMode.HTTP) Text("Enable HTTPS with a new router certificate.")
                        Text(if (preview.enrolled) "Keep the existing tunnel and create a new app login."
                            else "Create separate users, connect the router and schedule backups.")
                        Button({
                            runAction {
                                val connection = setup.install(requireNotNull(contact).pinned(draft), preview) { stage = it }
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
private fun guessRouterAddress(context: Context): String {
    return try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return ""
        val caps = cm.getNetworkCapabilities(net)
        val local = caps != null &&
            (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        if (!local) return ""
        cm.getLinkProperties(net)?.routes
            ?.firstOrNull { it.isDefaultRoute && it.gateway is java.net.Inet4Address }
            ?.gateway?.hostAddress.orEmpty()
    } catch (e: Exception) {
        ""
    }
}
