package com.ispmanager.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ispmanager.app.data.*

@Composable
internal fun DashboardEditor(initial: DashboardLayout, flags: Set<String>, close: () -> Unit, save: (DashboardLayout) -> Unit) {
    var draft by remember { mutableStateOf(initial) }
    var down by remember { mutableStateOf(initial.down.toString()) }
    var up by remember { mutableStateOf(initial.up.toString()) }
    val available = draft.order.filter { it.allowed(flags) }
    val valid = down.toIntOrNull() != null && up.toIntOrNull() != null && draft.visible(flags).isNotEmpty()
    AlertDialog(onDismissRequest = close, title = { Text("Customize dashboard") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Enter actual line capacity in Mbps. Zero hides the percentage.", fontSize = 13.sp)
            val keys = KeyboardOptions(keyboardType = KeyboardType.Number)
            OutlinedTextField(value = down, onValueChange = { if (it.length <= 7 && it.all(Char::isDigit)) down = it },
                label = { Text("Download capacity (Mbps)") }, singleLine = true, keyboardOptions = keys)
            OutlinedTextField(value = up, onValueChange = { if (it.length <= 7 && it.all(Char::isDigit)) up = it },
                label = { Text("Upload capacity (Mbps)") }, singleLine = true, keyboardOptions = keys)
            TextButton(onClick = { draft = DashboardLayout() }) { Text("Restore card order and visibility") }
            available.forEachIndexed { index, card ->
                key(card) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = card !in draft.hidden, onCheckedChange = {
                            draft = draft.copy(hidden = if (it) draft.hidden - card else draft.hidden + card)
                        })
                        Text(card.title, modifier = Modifier.weight(1f), fontSize = 14.sp)
                        IconButton(onClick = { draft = draft.move(card, -1, flags) }, enabled = index > 0) {
                            Icon(Icons.Filled.ArrowUpward, tr("Move up"))
                        }
                        IconButton(onClick = { draft = draft.move(card, 1, flags) }, enabled = index < available.lastIndex) {
                            Icon(Icons.Filled.ArrowDownward, tr("Move down"))
                        }
                    }
                }
            }
            if (draft.visible(flags).isEmpty()) Text("Keep at least one card visible", color = Ui.Bad)
        }
    }, confirmButton = {
        Button(enabled = valid, onClick = { save(draft.copy(down = down.toInt(), up = up.toInt())) }) { Text("Save") }
    }, dismissButton = { TextButton(onClick = close) { Text("Cancel") } })
}
