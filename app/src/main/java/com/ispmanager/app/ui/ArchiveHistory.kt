package com.ispmanager.app.ui

import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.github.difflib.DiffUtils
import com.ispmanager.app.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.OutputStream

private data class Revision(val id: Long, val serial: String, val label: String)
private data class Change(val kind: String, val group: String, val value: String)

private fun compareRsc(before: String, after: String): List<Change> {
    fun sections(text: String): List<Pair<String, String>> {
        var section = "General"
        return text.lineSequence().map { line ->
            if (line.startsWith('/')) section = line
            section to line
        }.toList()
    }
    val changes = mutableListOf<Change>()
    val patch = DiffUtils.diff(sections(before), sections(after))
    for (delta in patch.deltas) {
        val old = delta.source.lines
        val new = delta.target.lines
        for (i in 0 until maxOf(old.size, new.size)) {
            val left = old.getOrNull(i)
            val right = new.getOrNull(i)
            val kind = when {
                left == null -> "+"
                right == null -> "-"
                else -> "~"
            }
            val value = listOfNotNull(left?.second, right?.second).joinToString(" → ")
            val group = if (value.contains("password=", true)) "Passwords" else (right ?: requireNotNull(left)).first
            changes.add(Change(kind, group, value))
        }
    }
    return changes
}

private fun exportChanges(rows: List<Change>, output: OutputStream) {
    val paint = Paint().apply { typeface = Typeface.MONOSPACE; textSize = 9f }
    val document = PdfDocument()
    try {
        var number = 1
        fun page() = document.startPage(PdfDocument.PageInfo.Builder(595, 842, number++).create())
        var current = page()
        var y = 32f
        for (row in rows) {
            for (line in (row.kind + " " + row.group + " " + row.value).chunked(94)) {
                if (y > 810) {
                    document.finishPage(current)
                    current = page()
                    y = 32f
                }
                current.canvas.drawText(line, 28f, y, paint)
                y += 13f
            }
        }
        document.finishPage(current)
        document.writeTo(output)
    } finally {
        document.close()
    }
}

@Composable
fun ArchiveHistory() {
    val context = LocalContext.current
    val session = remember { Session(context) }
    val scope = rememberCoroutineScope()
    val ar = I18n.current == Lang.AR
    var revisions by remember { mutableStateOf(emptyList<Revision>()) }
    var selected by remember { mutableStateOf<Revision?>(null) }
    var changes by remember { mutableStateOf<List<Change>?>(null) }
    var filter by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val rows = changes.orEmpty().filter { filter == null || it.group == filter }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openOutputStream(uri)).use { exportChanges(rows, it) }
                }
                message = if (ar) "تم حفظ الملف" else "PDF saved"
            } catch (e: Exception) { message = e.message.orEmpty() }
        }
    }

    fun runRequest(block: suspend (String) -> Unit) {
        scope.launch {
            busy = true
            message = ""
            try {
                val token = requireNotNull(session.token)
                block(token)
            } catch (e: Exception) { message = e.message.orEmpty() }
            finally { busy = false }
        }
    }

    OutlinedButton(enabled = !busy, onClick = {
        runRequest { token ->
            selected = null
            changes = null
            revisions = withContext(Dispatchers.IO) {
                val items = ServerApi.history(token)
                List(items.length()) { i ->
                    val item = items.getJSONObject(i)
                    Revision(item.getLong("id"), item.getString("serial"),
                        item.getString("created") + " · " + item.getString("reason"))
                }
            }
            if (revisions.isEmpty()) message = if (ar) "لا توجد نسخ" else "No snapshots"
        }
    }) { Text(if (ar) "سجل النسخ ومقارنة RSC" else "RSC history and comparison") }
    if (message.isNotBlank()) Text(message)
    if (revisions.isNotEmpty()) {
        Text(if (ar) "اختر النسخة الأولى ثم الثانية" else "Select a baseline and then a second revision")
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 220.dp)) {
            items(revisions) { revision ->
                TextButton(enabled = !busy, onClick = {
                    val first = selected
                    if (first == null || first.serial != revision.serial || first == revision) {
                        selected = if (first == revision) null else revision
                        changes = null
                    } else runRequest { token ->
                        filter = null
                        changes = withContext(Dispatchers.IO) {
                            fun content(id: Long) = session.cachedRsc(id) ?: ServerApi.rsc(token, id)
                            compareRsc(content(first.id), content(revision.id))
                        }
                        selected = null
                    }
                }) { Text((if (selected == revision) "✓ " else "") + revision.label) }
            }
        }
    }
    changes?.let { all ->
        Text(listOf("+", "-", "~").joinToString("    ") { symbol -> "$symbol " + all.count { it.kind == symbol } })
        if (all.isNotEmpty()) {
            val groups = all.map { it.group }.distinct()
            TextButton(onClick = { filter = groups.getOrNull(groups.indexOf(filter.orEmpty()) + 1) }) {
                Text(filter ?: if (ar) "كل الأقسام" else "All sections")
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
                items(rows) { row ->
                    val color = when (row.kind) {
                        "+" -> Color(0xff299447)
                        "-" -> Color(0xffde4141)
                        else -> Color(0xffbc8c00)
                    }
                    Column { Text(row.group); Text(row.kind + " " + row.value, color = color) }
                }
            }
            OutlinedButton(onClick = { save.launch("rsc-diff.pdf") }) {
                Text(if (ar) "تصدير PDF" else "Export PDF")
            }
        }
    }
}
