package com.ispmanager.app.ui

import android.app.DatePickerDialog
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ispmanager.app.data.*
import java.time.LocalDate
import java.util.UUID

@Composable
internal fun SubscriptionCard(vm: AppViewModel, s: Subscriber) {
    val ctx = LocalContext.current
    val t = s.info.term ?: Term()
    var edit by remember(s.id,t) { mutableStateOf("") }
    var confirm by remember(s.id,t) { mutableStateOf(false) }
    var limit by remember(s.id) { mutableStateOf(4) }
    SectionCard("Fixed-term subscription") {
        val flags=LocalAccess.current.flags
        val tasks by vm.expiryTasks.collectAsState()
        val task=ExpiryTask.name(s.id,s.username)
        val installed=tasks?.get(task)
        LaunchedEffect(s.id,t.end) { vm.inspectExpiry() }
        if ("ledgerCloud" in flags) {
            LedgerStatus(vm)
            Text("Amounts and correction reasons sync to the server. Do not enter personal details in reasons.",color=Ui.Muted,fontSize=12.sp)
        }
        else Text("Ledger and automation are local to this phone. Keep a copy before uninstalling.", color = Ui.Muted, fontSize = 12.sp)
        val syncState by vm.ledgerStatus.collectAsState()
        val conflict=remember(syncState,s,t) { vm.ledgerConflict(s) }
        if(conflict) {
            var restore by remember { mutableStateOf(false) }
            Text("Ledger conflict",color=Ui.Bad)
            TextButton(onClick={restore=true}) { Text("Use server ledger") }
            if(restore) ConfirmDialog(tr("Use server ledger"),tr("Export local entries first. Local differences will be archived and phone automation will turn off. Check the router schedule separately."),
                tr("Confirm"),true,onConfirm={restore=false;vm.resolveLedger(s)},onDismiss={restore=false})
        }
        if (t.end != null) {
            KeyValue(if (t.expired(LocalDate.now())) tr("Term expired") else tr("Last service day"),t.end.toString())
            KeyValue(tr("Total received"),usd(t.paid))
            KeyValue(tr("Outstanding balance"),usd(t.debt))
            if ("routerExpiry" in flags || installed!=null) RouterExpiryControls(vm,s,t,task,installed,tasks!=null,conflict)
            if (installed==null && !conflict) Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Suspend after expiry", modifier = Modifier.weight(1f))
                Switch(checked = t.automatic, onCheckedChange = { if (it) confirm = true else vm.saveTerm(s,null,false) })
            }
            if (t.automatic) {
                Text("Requires background alerts and a connected, verified router.", color = Ui.Warn, fontSize = 12.sp)
                Text("Manual status changes in this app cancel automatic suspension.", color = Ui.Warn, fontSize = 12.sp)
                if (!MonitorPrefs(ctx).enabled) Text("Background alerts are off", color = Ui.Bad)
            }
            if (t.stopped) Text("Suspended by expiry policy", color = Ui.Bad)
            if (t.stopped && !t.expired(LocalDate.now()) || t.automatic && t.expired(LocalDate.now()) && !s.disabled)
                OutlinedButton(onClick = { vm.retryTerm(s) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Retry router update without payment")
                }
            if (t.debt > 0 && !conflict) OutlinedButton(onClick = { edit = "pay" }, modifier = Modifier.fillMaxWidth()) { Text("Collect payment") }
            val number = whatsappNumber(s.info.phone)
            OutlinedButton(enabled = number.isNotEmpty(), onClick = {
                val text = "عزيزي المشترك ${s.label}، آخر يوم في اشتراكك هو ${t.end}. " +
                    if (t.debt > 0) "المبلغ المتبقي عليك ${usd(t.debt)}. يرجى تسديده، وشكراً لك." else "للتجديد يرجى التواصل معنا. شكراً لك."
                try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$number?text=" + Uri.encode(text)))) }
                catch (_: Exception) { vm.message.value = tr("No app can open WhatsApp links.") }
            }, modifier = Modifier.fillMaxWidth()) { Text("WhatsApp reminder") }
        }
        Button(enabled=!conflict, onClick = { edit = "renew" }, modifier = Modifier.fillMaxWidth()) {
            Text(if (t.end == null) "Start fixed term" else "Renew subscription")
        }
        if (t.rows.isNotEmpty()) {
            Text("Financial history")
            TextButton(onClick = {
                val csv = buildString {
                    appendLine("date,last_day,billed_usd,received_usd,direct_cost_usd")
                    for (r in t.rows) appendLine(listOf(r.date.toString(),r.end?.toString().orEmpty(),
                        usd(r.billed).drop(1),usd(r.paid).drop(1),usd(r.cost).drop(1)).joinToString(","))
                }
                val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,csv)
                try { ctx.startActivity(Intent.createChooser(intent,tr("Share ledger"))) }
                catch (_: Exception) { vm.message.value = tr("Request failed") }
            }) { Text("Share ledger") }
            t.rows.asReversed().take(limit).forEach { row ->
                Text(row.date.toString() + " · " + (row.end?.let { tr("Through %s",it) } ?: tr("Payment")), fontSize = 13.sp)
                Text(tr("Billed %s · Received %s · Cost %s",usd(row.billed),usd(row.paid),usd(row.cost)), color = Ui.Muted,fontSize = 12.sp)
                key(row.id) {
                    if (row.reverses.isNotEmpty()) Text(tr("Reversal reason %s",row.reason), color=Ui.Warn)
                    else if ("ledgerCorrect" in flags && !conflict && t.rows.none { it.reverses==row.id })
                        ReverseEntry(vm,s,t,row)
                }
            }
            if (t.rows.size > limit) TextButton(onClick = { limit += 10 }) { Text("Show more") }
        }
    }
    if (confirm) ConfirmDialog(tr("Suspend after expiry"),tr("After the last day the app disables this account and disconnects it. Renewal only restores accounts suspended by this policy."),tr("Enable"),true,
        onConfirm = { confirm = false; vm.saveTerm(s,null,true) }, onDismiss = { confirm = false })
    if (edit.isNotEmpty()) TermEditor(s, t, edit == "pay", { edit = "" }) {
        edit = ""
        vm.saveTerm(s,it)
    }
}

@Composable
private fun TermEditor(s: Subscriber, t: Term, payment: Boolean, close: () -> Unit, post: (Movement) -> Unit) {
    val context = LocalContext.current
    val today = LocalDate.now()
    var mode by remember { mutableStateOf(0) }
    var quantity by remember { mutableStateOf("1") }
    var selected by remember { mutableStateOf(termEnd(today,t.end,1,true) ?: today) }
    var fee by remember { mutableStateOf(if (payment) "0" else s.info.net?.let { String.format(java.util.Locale.US,"%.2f",it) } ?: "") }
    var paid by remember { mutableStateOf(if (payment) usd(t.debt).drop(1) else "0") }
    var cost by remember { mutableStateOf("0") }
    val charge = cents(fee)
    val received = cents(paid)
    val expense = cents(cost)
    val end = if (payment) null else if (mode == 2) selected.takeIf { it >= today && (t.end == null || it > t.end) }
        else termEnd(today,t.end,quantity.toIntOrNull() ?: 0,mode == 0)
    val balance = t.debt + (charge ?: 0) - (received ?: 0)
    val valid = (payment || end != null) && charge != null && received != null && expense != null &&
        balance >= 0 && (!payment || received > 0)
    var preview by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = close, title = { Text(if (payment) "Collect payment" else "Subscription period") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(s.label)
            if (t.end == null) Text("This starts a separate ledger. Monthly records remain on the router. Enter only new charges and payments.", color = Ui.Warn)
            if (!preview) {
                if (!payment) {
                    SectionTabs(listOf("Months","Days","End date"),mode) { mode = it }
                    if (mode == 2) OutlinedButton(onClick = {
                        DatePickerDialog(context,{ _,y,m,d -> selected = LocalDate.of(y,m+1,d) },
                            selected.year,selected.monthValue-1,selected.dayOfMonth).show()
                    }) { Text(selected.toString()) }
                    else OutlinedTextField(quantity,{ quantity=it },label={ Text(if (mode==0) "Months" else "Days") },
                        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),singleLine=true)
                    AmountField("Full period price (USD)",fee) { fee=it }
                    AmountField("Direct cost (USD)",cost) { cost=it }
                }
                AmountField("Received now (USD)",paid) { paid=it }
            } else Text(tr("Billed %s · Received %s · Cost %s",usd(charge!!),usd(received!!),usd(expense!!)))
            if (end != null) KeyValue(tr("Last service day"),end.toString())
            if (valid) KeyValue(tr("New balance"),usd(balance))
            else Text("Check period and amounts. Payment cannot exceed balance.",color=Ui.Bad)
        }
    }, confirmButton = {
        Button(enabled=valid,onClick={
            if (!preview) preview=true
            else post(Movement(UUID.randomUUID().toString(),today,end,charge!!,received!!,expense!!))
        }) { Text(if (preview) "Confirm" else "Review") }
    }, dismissButton = { TextButton(onClick={ if (preview) preview=false else close() }) { Text(if (preview) "Back" else "Cancel") } })
}

@Composable
private fun AmountField(label: String, amount: String, change: (String) -> Unit) {
    OutlinedTextField(amount,change,label={ Text(label) },singleLine=true,
        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),modifier=Modifier.fillMaxWidth())
}

@Composable
internal fun TermSummary(subs: List<Subscriber>, open: (String) -> Unit) {
    val accounts = subs.filter { it.info.term != null }
    if (accounts.isEmpty()) return
    val terms = accounts.map { it.info.term!! }
    val today = LocalDate.now()
    SectionCard("Fixed terms · all recorded periods") {
        KeyValue(tr("Total billed"),usd(terms.sumOf { it.billed }))
        KeyValue(tr("Total received"),usd(terms.sumOf { it.paid }))
        KeyValue(tr("Outstanding balance"),usd(terms.sumOf { it.debt }))
        KeyValue(tr("Direct costs"),usd(terms.sumOf { it.cost }))
        KeyValue(tr("Gross profit"),usd(terms.sumOf { it.billed-it.cost }))
        Text("Gross profit uses billed amounts less entered costs, including unpaid invoices.", color=Ui.Muted,fontSize=12.sp)
        Text(tr("Expired terms %s",terms.count { it.expired(today) }))
        accounts.sortedBy { it.info.term?.end }.forEach { sub ->
            val t = sub.info.term!!
            Row(Modifier.fillMaxWidth().clickable { open(sub.id) }.padding(vertical=6.dp)) {
                Text(sub.label,modifier=Modifier.weight(1f))
                Text("${t.end} · ${usd(t.debt)}",color=if (t.expired(today)) Ui.Bad else Ui.Muted)
            }
        }
    }
}

@Composable
internal fun LedgerStatus(vm:AppViewModel) {
    val status by vm.ledgerStatus.collectAsState()
    Row(verticalAlignment=Alignment.CenterVertically) {
        Text(status,modifier=Modifier.weight(1f),color=if(status=="Sync completed") Ui.Good else Ui.Warn)
        TextButton(onClick={ vm.syncLedger() }) { Text("Sync now") }
    }
}

@Composable
private fun ReverseEntry(vm:AppViewModel,s:Subscriber,t:Term,row:Movement) {
    var open by remember { mutableStateOf(false) }
    var reason by remember { mutableStateOf("") }
    TextButton(onClick={open=true}) { Text("Reverse entry") }
    if(open) AlertDialog(onDismissRequest={open=false},title={Text("Reverse entry")},text={
        Column {
            Text(row.date.toString())
            Text(tr("Billed %s · Received %s · Cost %s",usd(row.billed),usd(row.paid),usd(row.cost)))
            Text("Reverses money only. The expiry date stays unchanged.")
            if(t.debt<row.billed-row.paid) Text("Reverse later payments first",color=Ui.Bad)
            OutlinedTextField(reason,{ if(it.length<=160) reason=it },label={Text("Reason")},singleLine=true)
        }
    },confirmButton={
        Button(enabled=reason.isNotBlank() && t.debt>=row.billed-row.paid,onClick={
            open=false
            vm.saveTerm(s,Movement(UUID.randomUUID().toString(),LocalDate.now(),null,-row.billed,-row.paid,-row.cost,row.id,reason.trim()))
        }) { Text("Confirm") }
    },dismissButton={TextButton(onClick={open=false}) { Text("Cancel") }})
}

@Composable
private fun RouterExpiryControls(vm:AppViewModel,s:Subscriber,t:Term,task:String,installed:String?,ready:Boolean,conflict:Boolean) {
    var ask by remember { mutableStateOf<Boolean?>(null) }
    val enabled="routerExpiry" in LocalAccess.current.flags
    Text("Router expiry schedule")
    Text("Runs on the router after the last service day, even with the phone off.",color=Ui.Muted,fontSize=12.sp)
    if(!ready) TextButton(onClick={vm.inspectExpiry()}) { Text("Check scheduler status") }
    else {
        if(installed!=null) {
            Text(if(installed=="$task-fired") "Suspended by expiry policy" else tr("Scheduled through %s",installed.removePrefix("$task-")))
            TextButton(onClick={ask=false}) { Text("Remove schedule") }
        }
        if(installed!=null && installed!="$task-${t.end}" && !t.expired(LocalDate.now()))
            Text("Expiry update pending",color=Ui.Bad)
        if(enabled && installed!="$task-${t.end}" && !t.expired(LocalDate.now())) {
            if(t.automatic || t.stopped) Text("Turn off phone automation first",color=Ui.Warn)
            else OutlinedButton(enabled=!conflict,onClick={ask=true}) { Text("Apply expiry to router") }
        }
    }
    ask?.let { on ->
        ConfirmDialog(tr("Router expiry schedule"), if(on) tr("Disable and disconnect %s after %s?",s.username,t.end) else tr("Remove schedule"),
            tr("Confirm"),true,onConfirm={ask=null;vm.setExpiry(s,on)},onDismiss={ask=null})
    }
}
