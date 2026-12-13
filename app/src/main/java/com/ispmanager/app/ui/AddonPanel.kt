package com.ispmanager.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ispmanager.app.data.*
import kotlinx.coroutines.*

@Composable
internal fun AddonPanel(vm:AppViewModel) {
    val connection=vm.activeConn() ?: return
    val context=LocalContext.current
    val session=remember { Session(context) }
    val scope=rememberCoroutineScope()
    val access=LocalAccess.current
    val manager=remember(connection) { AddonManager(RouterApi(connection)) }
    val prefs=remember { context.getSharedPreferences("addon-line",0) }
    val prefix=session.activityScope+"/"+connection.id+"/"
    var inventory by remember(connection) { mutableStateOf<Inventory?>(null) }
    var selected by remember(connection) { mutableStateOf<Addon?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var preview by remember(connection) { mutableStateOf<Pair<Change,AddonInput>?>(null) }
    var subnet by remember(prefix) { mutableStateOf(prefs.getString(prefix+"net","").orEmpty()) }
    var mainDown by remember(prefix) { mutableStateOf(prefs.getString(prefix+"down","").orEmpty()) }
    var mainUp by remember(prefix) { mutableStateOf(prefs.getString(prefix+"up","").orEmpty()) }
    fun run(block:suspend ()->Unit) {
        if(busy) return
        busy=true
        error=""
        status=""
        scope.launch {
            try { block() }
            catch(e:CancellationException) { throw e }
            catch(e:Exception) { error=tr(e.message ?: "Request failed") }
            finally { busy=false }
        }
    }
    fun refresh()=run { inventory=null; inventory=manager.inventory() }
    LaunchedEffect(manager) { refresh() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement=Arrangement.spacedBy(10.dp)) {
        SectionCard("Router rules") {
            Text("Check the live router before changing rules.",color=Ui.Muted)
            if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if(error.isNotBlank()) Text(error,color=Ui.Bad)
            if(status.isNotBlank()) Text(status,color=Ui.Good)
            OutlinedButton({refresh()},enabled=!busy) { Text("Refresh") }
        }
        val inv=inventory ?: return@Column
        val k=selected
        if(k==null) {
            for(item in Addon.entries) {
                val owned=inv.owned(item)
                val enabled=item.id in access.flags
                val label=when {
                    !enabled -> "Feature locked"
                    owned.isEmpty() -> "Not installed"
                    owned.any { it.values["disabled"]=="true" } -> "Review rules"
                    else -> "Installed rules"
                }
                OutlinedButton({selected=item;error="";status=""},enabled=enabled&&!busy,modifier=Modifier.fillMaxWidth()) {
                    Text(item.title,modifier=Modifier.weight(1f))
                    Text(tr(label)+(if(enabled&&owned.isNotEmpty()) " · ${owned.size}" else ""),fontSize=12.sp)
                }
            }
        } else key(k) {
            val installed=inv.owned(k).isNotEmpty()
            var lan by remember { mutableStateOf("") }
            var domains by remember { mutableStateOf(k.defaults) }
            var down by remember { mutableStateOf("") }
            var up by remember { mutableStateOf("") }
            TextButton({selected=null;error="";status=""},enabled=!busy) { Text("Back") }
            SectionCard(k.title) {
                if(installed) Text("Remove only tagged rules and restore recorded settings.")
                else if(k==Addon.ORDER) Text("Move new dynamic hotspot queues to the bottom. Existing sessions stay connected.")
                else {
                    Field(subnet,{subnet=it.trim()},"Subscriber subnet (CIDR)",hint="192.168.10.0/24")
                    if(k==Addon.TETHER || k==Addon.REDIRECT) {
                        Text(if(k==Addon.TETHER) "Select the hotspot LAN. TTL filtering can affect downstream routers." else "Redirect TCP and UDP port 53 only on the selected hotspot and subnet.")
                        if(inv.interfaces.isEmpty()) Text("No active hotspot interface",color=Ui.Warn)
                        inv.interfaces.forEach { port ->
                            OutlinedButton({lan=port}) { Text((if(lan==port) "✓ " else "")+port) }
                        }
                    } else {
                        Text("Requires clients to use router DNS. Shared IPs and encrypted DNS can affect accuracy.",color=Ui.Warn)
                        if(!inv.dns) Text("Router DNS is not enabled for clients",color=Ui.Bad)
                        OutlinedTextField(domains,{domains=it.take(5000)},minLines=2,maxLines=6,
                            label={Text("Domains separated by spaces")},modifier=Modifier.fillMaxWidth())
                        if(k==Addon.TEST) Text("Test results can exceed the subscriber plan.",color=Ui.Warn)
                        if(k.speed) {
                            Field(mainDown,{mainDown=it},"Line download (Mbps)",KeyboardType.Decimal)
                            Field(mainUp,{mainUp=it},"Line upload (Mbps)",KeyboardType.Decimal)
                            TextButton({
                                fun suggest(s:String)=s.toLongOrNull()?.takeIf { it in 1..900000 }?.let { ((it*11+9)/10).toString() }.orEmpty()
                                down=suggest(mainDown); up=suggest(mainUp)
                            }) { Text("Suggest 10% above whole Mbps") }
                            Field(down,{down=it},"Download limit (Mbps)",KeyboardType.Decimal)
                            Field(up,{up=it},"Upload limit (Mbps)",KeyboardType.Decimal)
                        }
                    }
                }
                Button({
                    val input=AddonInput(subnet,domains,lan,mainDown,mainUp,down,up)
                    run { preview=manager.plan(inv,k,input) to input }
                },enabled=!busy && k.id in access.flags,modifier=Modifier.fillMaxWidth()) {
                    Text(if(installed) "Preview removal" else "Preview without changes")
                }
            }
        }
    }
    preview?.let { (plan,input) ->
        AlertDialog(onDismissRequest={preview=null},title={Text(plan.kind.title)},text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("A local backup will be created before changes.")
                if(plan.kind!=Addon.ORDER) Text(if(plan.remove) "Remove only tagged rules and restore recorded settings." else "New rules are placed before existing traffic rules.",color=Ui.Warn)
                for(r in plan.profiles) Text(r.values["name"]+" · first → bottom")
                for(r in plan.before) Text(r.path+" "+r.id+"\n"+if(plan.kind==Addon.ORDER) r.values["name"]+" · bottom → first" else r.values.filterKeys { it!="comment" }.toString(),fontSize=12.sp)
                for(r in plan.add) Text(r.path+"\n"+r.fields.entries.joinToString(" "){it.key+"="+it.value},fontSize=12.sp)
            }
        },confirmButton={
            Button({
                preview=null
                run {
                    inventory=null
                    val action=plan.kind.id
                    val backup=try {
                        manager.apply(plan,input) {
                            vm.activeConn()==connection && action in access.flags &&
                                System.currentTimeMillis()<access.deadline && session.activityScope+"/" +connection.id+"/"==prefix
                        }
                    } catch(e:Exception) {
                        vm.recordAddon(action+"Error",tr(plan.kind.title)+" · "+tr("Request failed"))
                        throw e
                    }
                    status=tr(if(plan.remove) "Removed" else "Applied")+" · "+backup
                    vm.recordAddon(action+(if(plan.remove) "Off" else "On"),tr(plan.kind.title)+" · "+status)
                    if(!plan.remove && plan.kind!=Addon.ORDER) {
                        val edit=prefs.edit().putString(prefix+"net",input.subnet)
                        if(plan.kind.speed) edit.putString(prefix+"down",input.mainDown).putString(prefix+"up",input.mainUp)
                        edit.apply()
                    }
                    selected=null
                    inventory=manager.inventory()
                }
            }) { Text(if(plan.remove) "Remove" else "Apply") }
        },dismissButton={TextButton({preview=null}) { Text("Cancel") }})
    }
}
