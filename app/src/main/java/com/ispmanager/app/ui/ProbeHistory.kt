package com.ispmanager.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ispmanager.app.data.*
import kotlinx.coroutines.*
import org.json.JSONObject
import java.time.*
import java.time.format.DateTimeFormatter

@Composable
internal fun ProbeHistory(vm:AppViewModel,conn:RouterConn,target:String) {
    val context=LocalContext.current
    val monitor=remember(conn) { runCatching {ProbeSchedule(conn,Session(context))}.getOrNull() }
    var expanded by remember(conn) { mutableStateOf(false) }
    var busy by remember(conn) { mutableStateOf(false) }
    TextButton({expanded=!expanded},enabled=!busy) { Text(if(expanded) "Close" else "Continuous monitoring and history") }
    if(!expanded) return
    if(monitor==null) { Text("Run setup first",color=Ui.Warn); return }
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf<Boolean?>(null) }
    var daily by remember { mutableStateOf(false) }
    var index by remember { mutableIntStateOf(0) }
    var reload by remember { mutableIntStateOf(0) }
    val scope=rememberCoroutineScope()
    val access=LocalAccess.current
    val labels=listOf("Google","Server","Gateway","Custom target")
    LaunchedEffect(monitor,reload) {
        while(isActive) {
            try { data=monitor.history(); error="" }
            catch(e:CancellationException){throw e}
            catch(_:Exception){error="Could not load monitoring history"}
            delay(if(data?.optBoolean("pending")==true) 15000 else 60000)
        }
    }
    if(error.isNotEmpty()) Text(error,color=Ui.Bad)
    if(notice.isNotEmpty()) Text(notice,color=Ui.Primary)
    if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    val h=data
    if(h!=null && error.isEmpty()) {
        val enabled=h.optBoolean("enabled")
        val pending=h.optBoolean("pending")
        Text(when {
            pending->"Waiting for first measurement"
            !enabled->"Monitoring off"
            h.optBoolean("stale")->"No recent measurements"
            else->"Receiving measurements"
        },color=if(enabled&&!pending&&!h.optBoolean("stale")) Ui.Good else Ui.Warn)
        Text(tr("Minutes recorded in 24 hours: %s",h.optInt("count")))
        if(enabled) Text(tr("Custom target")+" · "+h.optString("target").ifBlank{"—"})
        Text("Save the fourth target, then apply it to the router.",color=Ui.Muted,fontSize=12.sp)
        Row {
            TextButton({confirm=false},enabled=!busy) { Text(if(enabled||pending) "Update schedule" else "Enable schedule") }
            TextButton({confirm=true},enabled=!busy) { Text("Stop monitoring") }
        }
        SectionTabs(listOf("Last 24 hours","30 days UTC"),if(daily) 1 else 0){daily=it==1;index=0}
        val array=h.getJSONArray(if(daily) "daily" else "rows")
        val start=index.coerceAtMost((array.length()-1).coerceAtLeast(0)/6*6)
        val fmt=DateTimeFormatter.ofPattern(if(daily) "yyyy-MM-dd" else "dd/MM HH:mm")
            .withZone(if(daily) ZoneOffset.UTC else ZoneId.systemDefault())
        fun measurement(v:JSONObject?):String {
            if(v==null) return "—"
            val rtt=if(v.isNull("ms")) tr("No reply") else v.optString("ms")+" ms"
            return rtt+" · "+v.optInt("loss")+"%"
        }
        for(i in start until minOf(start+6,array.length())) {
            val row=array.getJSONObject(i)
            HorizontalDivider()
            Text(fmt.format(Instant.ofEpochMilli(row.getLong("at"))),color=Ui.Primary)
            if(daily) {
                val label=row.optString("label").ifBlank { tr(labels[row.getInt("destination")]) }
                Text(label+" · "+measurement(row),fontSize=13.sp)
            } else {
                val values=row.getJSONArray("values")
                labels.forEachIndexed { j,label ->
                    val title=if(j==3) row.optString("target").ifBlank{tr(label)} else tr(label)
                    Text(title+" · "+measurement(values.optJSONObject(j)),fontSize=12.sp)
                }
            }
        }
        Text("Missing measurements are not counted as packet loss.",fontSize=12.sp,color=Ui.Muted)
        Row {
            TextButton({index=start-6},enabled=start>0){Text("Newer")}
            TextButton({index=start+6},enabled=start+6<array.length()){Text("Older")}
        }
    }
    TextButton({reload++},enabled=!busy){Text("Refresh")}
    confirm?.let { stop ->
        AlertDialog(onDismissRequest={confirm=null},title={Text(if(stop) "Stop monitoring" else "Enable schedule")},
            text={ Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(if(stop) "Remove only the monitoring task. History is retained." else "The router probes each target four times per minute and uploads results even when the phone is off.")
                if(!stop) Text("8.8.8.8 · "+java.net.URI(com.ispmanager.app.BuildConfig.SERVER_URL).host+" · "+tr("Gateway")+" · "+target.ifBlank{"—"})
                Text("A local backup will be created before changes.")
            } },
            confirmButton={ Button({
                confirm=null;busy=true;error="";notice=""
                scope.launch {
                    try {
                        val backup=monitor.update(target,stop){vm.activeConn()==conn && "health" in access.flags && System.currentTimeMillis()<access.deadline}
                        notice=if(backup.isBlank()) "" else tr("Backup")+" · "+backup
                        data=null
                        reload++
                    } catch(e:CancellationException){throw e}
                    catch(_:Exception){notice=tr("Check the server, router permissions and scheduler status.")}
                    finally {busy=false}
                }
            }) {Text("Apply")} },
            dismissButton={TextButton({confirm=null}){Text("Cancel")}})
    }
}
