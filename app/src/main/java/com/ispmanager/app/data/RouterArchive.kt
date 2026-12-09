package com.ispmanager.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

object RouterArchive {
    suspend fun capture(context: Context, api: RouterApi, reason: String) = withContext(Dispatchers.IO) {
        val session = Session(context)
        val token = session.token
        val prefix = if (reason == "scheduled") "isp-auto-" else "isp-app-"
        val name = prefix + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS"))
        api.createBackup(name)
        if (reason == "scheduled") AppPrefs(context).lastBackup = System.currentTimeMillis()
        if (token == null) return@withContext
        val serial = api.serialNumber()
        val file = "$name.rsc"
        var text: String? = null
        for (attempt in 1..6) {
            delay(500)
            text = api.readFile(file)
            if (!text.isNullOrBlank()) break
        }
        val contents = text?.takeIf { it.isNotBlank() } ?: error(tr("RSC file unavailable"))
        val size = api.listBackupFiles().firstOrNull { it.name == file }?.sizeBytes ?: 0
        check(size > 0 && contents.toByteArray().size.toLong() == size) { tr("Incomplete RSC file") }
        check(session.token == token)
        val data = JSONObject().put("serial", serial).put("name", name).put("reason", reason).put("rsc", contents)
        session.queueSnapshot(name, data.toString())
        sync(session)
        val credentials = SectorSecrets(context).get("backup:" + api.host)
        if (credentials != null) {
            val sizeBytes = api.listBackupFiles().first { it.name == "$name.backup" }.sizeBytes
            val bytes = DeviceTransfer.read(api.host, credentials, SectorSecrets(context), "$name.backup")
            check(bytes.size.toLong() == sizeBytes) { "Incomplete binary backup" }
            ServerApi.uploadFile(token, serial, name, "backup", serial, bytes)
        }
    }

    suspend fun sync(session: Session) = withContext(Dispatchers.IO) {
        val token = session.token ?: return@withContext
        for ((name, value) in session.pendingSnapshots()) {
            if (session.token != token) break
            val id = ServerApi.uploadSnapshot(token, JSONObject(value))
            if (session.token == token) session.markSynced(name, id)
        }
    }
}
