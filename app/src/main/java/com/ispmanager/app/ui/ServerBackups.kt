package com.ispmanager.app.ui

import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import com.ispmanager.app.data.*
import kotlinx.coroutines.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun ServerBackups() {
    val context = LocalContext.current
    var revision by remember { mutableStateOf(0) }
    var limit by remember { mutableStateOf(10) }
    var rows by remember { mutableStateOf(listOf<Pair<String, String>>()) }
    var status by remember { mutableStateOf("Loading...") }
    LaunchedEffect(revision) {
        status = "Loading..."
        rows = emptyList()
        try {
            val token = requireNotNull(Session(context).token)
            rows = withContext(Dispatchers.IO) {
                val router = ServerApi.routers(token).optJSONObject(0) ?: return@withContext emptyList()
                val items = ServerApi.backups(token, router.getInt("id"))
                val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())
                List(items.length()) { i ->
                    val row = items.getJSONObject(i)
                    val time = fmt.format(Instant.parse(row.getString("created_at")))
                    val note = row.optString("note").takeUnless { it.isBlank() || it == "null" }
                        ?: tr(when (row.optString("reason")) {
                            "scheduled" -> "Scheduled backup"
                            "first" -> "First backup"
                            "manual" -> "Manual backup"
                            else -> "Configuration change"
                        })
                    Pair(row.getString("kind").uppercase() + " · " + time, note)
                }
            }
            status = if (rows.isEmpty()) "No server backups yet" else ""
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { status = "Could not load server backups" }
    }
    SectionCard("Server backups") {
        if (status.isNotBlank()) Text(status, color = Ui.Muted)
        rows.take(limit).forEach { (title, note) ->
            Text(title, color = Ui.Primary)
            Text(note, fontSize = 13.sp)
        }
        if (rows.size > limit) TextButton({ limit += 10 }) { Text("Show more") }
        TextButton({ revision++ }, enabled = status != "Loading...") { Text("Refresh") }
    }
}
