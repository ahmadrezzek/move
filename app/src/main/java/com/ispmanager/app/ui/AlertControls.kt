package com.ispmanager.app.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.layout.*
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ispmanager.app.data.*
import java.time.LocalDate
import java.time.LocalTime

@Composable
internal fun QuietControls(prefs: MonitorPrefs) {
    val context = LocalContext.current
    var settings by remember { mutableStateOf(prefs.quiet) }
    fun update(value: QuietHours) {
        settings = value
        prefs.quiet = value
    }
    fun choose(start: Boolean) {
        val minute = if (start) settings.start else settings.end
        TimePickerDialog(context, { _, h, m ->
            val value = h * 60 + m
            if (value != (if (start) settings.end else settings.start)) {
                update(if (start) settings.copy(start = value) else settings.copy(end = value))
            } else android.widget.Toast.makeText(context, tr("Choose different times"), android.widget.Toast.LENGTH_SHORT).show()
        }, minute / 60, minute % 60, true).show()
    }
    SectionCard("Quiet hours") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Silence notifications on this phone", modifier = Modifier.weight(1f))
            Switch(checked = settings.enabled, onCheckedChange = { update(settings.copy(enabled = it)) })
        }
        if (settings.enabled) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { choose(true) }, modifier = Modifier.weight(1f)) {
                    Text(tr("From %s", LocalTime.ofSecondOfDay(settings.start * 60L)))
                }
                OutlinedButton(onClick = { choose(false) }, modifier = Modifier.weight(1f)) {
                    Text(tr("Until %s", LocalTime.ofSecondOfDay(settings.end * 60L)))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Allow critical alerts to sound", modifier = Modifier.weight(1f))
                Switch(checked = settings.allowCritical, onCheckedChange = { update(settings.copy(allowCritical = it)) })
            }
            Text("Uses local time. Monitoring and logging continue during quiet hours.", color = Ui.Muted, fontSize = 12.sp)
        }
    }
}

@Composable
internal fun AlertHistory(events: List<AlertEvent>) {
    val context = LocalContext.current
    var filter by rememberSaveable { mutableStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var type by rememberSaveable { mutableStateOf("") }
    var from by rememberSaveable { mutableStateOf<Long?>(null) }
    var through by rememberSaveable { mutableStateOf<Long?>(null) }
    var count by remember(filter, query, type, from, through) { mutableStateOf(25) }
    fun pick(start: Boolean) {
        val date = (if (start) from else through)?.let { LocalDate.ofEpochDay(it) } ?: LocalDate.now()
        DatePickerDialog(context, { _, y, m, d ->
            val day = LocalDate.of(y, m + 1, d).toEpochDay()
            if (start) {
                from = day
                if (day > (through ?: Long.MAX_VALUE)) through = day
            } else {
                through = day
                if (day < (from ?: Long.MIN_VALUE)) from = day
            }
        }, date.year, date.monthValue - 1, date.dayOfMonth).show()
    }
    val levels = AlertLevel.entries
    val filtered = events.filter {
        (filter == 0 || alertLevel(it.kind) == levels[filter - 1]) && it.matchesAlert(query, type, from, through)
    }
    SectionTabs(listOf("All") + levels.map { it.label }, filter) { filter = it }
    SectionCard {
        OutlinedTextField(query, { query = it }, label = { Text("Search by name, address or event") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        PickerField(tr("Event type"), tr(alertTypes.getValue(type)), alertTypes.keys.toList(),
            { tr(alertTypes.getValue(it)) }, { type = it })
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { pick(true) }, modifier = Modifier.weight(1f)) {
                Text(from?.let { LocalDate.ofEpochDay(it).toString() } ?: tr("Start date"))
            }
            OutlinedButton(onClick = { pick(false) }, modifier = Modifier.weight(1f)) {
                Text(through?.let { LocalDate.ofEpochDay(it).toString() } ?: tr("End date"))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("%s of %s events", filtered.size, events.size), modifier = Modifier.weight(1f), fontSize = 13.sp)
            TextButton(onClick = { filter = 0; type = ""; query = ""; from = null; through = null }) { Text("Reset filters") }
        }
        if (filtered.isEmpty()) Text("No matching events", color = Ui.Muted)
        filtered.take(count).forEach { EventRow(it) }
        if (filtered.size > count) OutlinedButton(onClick = { count += 25 }, modifier = Modifier.fillMaxWidth()) { Text("Show more") }
    }
}
