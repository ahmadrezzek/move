package com.ispmanager.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.ispmanager.app.data.I18n
import com.ispmanager.app.data.Lang
import com.ispmanager.app.data.ServerApi
import com.ispmanager.app.data.Session
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun CertificateSetup(connection: com.ispmanager.app.data.RouterConn, onPin: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ar = I18n.current == Lang.AR
    var open by remember { mutableStateOf(false) }
    var ip by remember { mutableStateOf("") }
    var fingerprint by remember { mutableStateOf("") }
    var hostKey by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    OutlinedButton(onClick = { open = !open }) { Text(if (ar) "إعداد شهادة HTTPS" else "Set up HTTPS certificate") }
    if (open) Column {
        Text(if (ar) "أدخل عنوان الهاتف المحلي. نفّذ السكربت في طرفية الراوتر الموثوقة. سيحفظ نسخة، ويقيّد HTTPS بالهاتف والخادم ويعطّل HTTP." else
            "Enter the phone LAN address. Run the script in a trusted router terminal. It backs up settings, restricts HTTPS to this phone and hub, and disables HTTP.")
        OutlinedTextField(ip, { ip = it }, label = { Text("Phone LAN IPv4") }, singleLine = true)
        OutlinedTextField(hostKey, { hostKey = it }, label = { Text("SSH host public key (OpenSSH)") }, singleLine = true)
        Text(if (ar) "للإعداد التلقائي استخدم مفتاح المضيف العام الموثوق وبيانات تسجيل الدخول أدناه. سيعمل SSH على المنفذ 22." else
            "Automatic setup uses the trusted public host key and login below over SSH port 22.")
        OutlinedButton(enabled = !busy && hostKey.isNotBlank() && connection.host.isNotBlank() &&
            connection.username.isNotBlank() && connection.password.isNotEmpty() && ip.isNotBlank(), onClick = {
            busy = true
            val trustedKey = hostKey
            val address = ip.trim()
            scope.launch {
                try {
                    val pin = withContext(Dispatchers.IO) {
                        val script = ServerApi.certificateScript(requireNotNull(Session(context).token), address, connection.port)
                        com.ispmanager.app.data.CertificateBootstrap.install(connection.host, connection.username,
                            connection.password, trustedKey, script)
                    }
                    fingerprint = pin
                    onPin(pin)
                    status = if (ar) "تم تثبيت الشهادة. اختبر الاتصال ثم احفظه." else "Certificate installed. Test and save the connection."
                } catch (error: Exception) { status = error.message.orEmpty() }
                finally { busy = false }
            }
        }) { Text(if (ar) "إنشاء الشهادة وتفعيل HTTPS عبر SSH" else "Create certificate and enable HTTPS over SSH") }
        OutlinedButton(enabled = !busy, onClick = {
            scope.launch {
                try {
                    val script = withContext(Dispatchers.IO) {
                        ServerApi.certificateScript(requireNotNull(Session(context).token), ip.trim(), connection.port)
                    }
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("RouterOS HTTPS", script))
                    status = if (ar) "تم النسخ. أدخل بصمة الشهادة بعد التنفيذ." else "Copied. Enter the resulting certificate fingerprint."
                } catch (error: Exception) { status = error.message.orEmpty() }
            }
        }) { Text(if (ar) "نسخ سكربت الشهادة" else "Copy certificate script") }
        OutlinedTextField(fingerprint, { fingerprint = it }, label = { Text("SHA-256") }, singleLine = true)
        val hex = fingerprint.trim().replace(":", "")
        OutlinedButton(enabled = hex.matches(Regex("[a-fA-F0-9]{64}")), onClick = {
            onPin(hex.chunked(2).joinToString(":"))
            status = if (ar) "اختبر الاتصال ثم احفظه" else "Test and save the connection"
        }) { Text(if (ar) "اعتماد البصمة" else "Pin certificate") }
        Text(status)
    }
}
