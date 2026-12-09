package com.ispmanager.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.ispmanager.app.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun DeviceArchives(vm: AppViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ar = I18n.current == Lang.AR
    val session = remember { Session(context) }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var host by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var files by remember { mutableStateOf(emptyList<Pair<Long, String>>()) }
    var selected by remember { mutableStateOf(0L) }
    fun request(action: suspend (String) -> String) {
        scope.launch {
            busy = true
            status = ""
            try {
                val token = requireNotNull(session.token)
                status = withContext(Dispatchers.IO) { action(token) }
            } catch (error: Exception) {
                status = error.message ?: "Transfer failed"
            } finally { busy = false }
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) request { token ->
            val bytes = ServerApi.downloadFile(token, selected)
            requireNotNull(context.contentResolver.openOutputStream(uri)).use { it.write(bytes) }
            if (ar) "تم الحفظ" else "Saved"
        }
    }
    Text(if (ar) "اتصال SFTP للنسخ الثنائية" else "SFTP for binary backups")
    OutlinedTextField(user, { user = it }, label = { Text("SSH user") }, singleLine = true)
    OutlinedTextField(password, { password = it }, label = { Text("Password") },
        singleLine = true, visualTransformation = PasswordVisualTransformation())
    OutlinedButton(enabled = !busy && user.isNotBlank() && password.isNotEmpty(), onClick = {
        val conn = vm.activeConn()
        if (conn == null) status = tr("Add a router in the router settings first.")
        else {
            SectorSecrets(context).put("backup:" + conn.host, SshCreds(user.trim(), password))
            password = ""
            status = if (ar) "تم حفظ بيانات SSH للراوتر" else "Router SSH credentials saved"
        }
    }) { Text(if (ar) "حفظ مشفّر للراوتر الحالي" else "Save encrypted login for current router") }
    OutlinedTextField(host, { host = it }, label = { Text("UBNT IP") }, singleLine = true)
    OutlinedButton(enabled = !busy && host.isNotBlank() && user.isNotBlank() && password.isNotEmpty(), onClick = {
        val address = host.trim()
        val credentials = SshCreds(user.trim(), password)
        password = ""
        request { token ->
            val serial = RouterApi(requireNotNull(vm.activeConn())).serialNumber()
            val bytes = DeviceTransfer.read(address, credentials, SectorSecrets(context), "/tmp/system.cfg")
            ServerApi.uploadFile(token, serial, "ubnt-" + System.currentTimeMillis(), "ubnt", address, bytes)
            if (ar) "حُفظت إعدادات الجهاز" else "Configuration archived"
        }
    }) { Text(if (ar) "نسخ إعدادات UBNT" else "Back up UBNT configuration") }
    OutlinedButton(enabled = !busy, onClick = {
        request { token ->
            val items = ServerApi.files(token)
            val rows = List(items.length()) { i ->
                val item = items.getJSONObject(i)
                val extension = if (item.getString("kind") == "ubnt") ".cfg" else ".backup"
                item.getLong("id") to (item.getString("name") + extension)
            }
            withContext(Dispatchers.Main) { files = rows }
            if (ar) "عدد الملفات ${rows.size}" else "Files: ${rows.size}"
        }
    }) { Text(if (ar) "ملفات الخادم" else "Server files") }
    if (status.isNotBlank()) Text(status)
    files.forEach { (id, name) ->
        TextButton(enabled = !busy, onClick = { selected = id; save.launch(name) }) { Text(name) }
    }
}
