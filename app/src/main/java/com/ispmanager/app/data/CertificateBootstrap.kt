package com.ispmanager.app.data

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.JSch
import java.io.ByteArrayInputStream
import java.util.Base64

object CertificateBootstrap {
    // Trust is established out of band using the public host key, before sending a password.
    fun install(host: String, user: String, password: String, publicKey: String, script: String): String {
        require(host.matches(Regex("[a-zA-Z0-9.-]{1,253}")))
        val parts = publicKey.trim().split(Regex("\\s+"))
        require(parts.size >= 2 && parts[0] in setOf("ssh-ed25519", "ssh-rsa", "ecdsa-sha2-nistp256"))
        val key = Base64.getDecoder().decode(parts[1])
        require(key.size in 32..4096)
        val jsch = JSch()
        val record = "$host ${parts[0]} ${parts[1]}\n"
        jsch.setKnownHosts(ByteArrayInputStream(record.toByteArray()))
        val session = jsch.getSession(user, host, 22)
        session.setConfig("StrictHostKeyChecking", "yes")
        session.setConfig("PreferredAuthentications", "password")
        session.setPassword(password)
        try {
            session.connect(10000)
            session.timeout = 60000
            val channel = session.openChannel("exec") as ChannelExec
            try {
                channel.setCommand(script)
                val stream = channel.inputStream
                channel.connect(10000)
                val output = stream.bufferedReader().use { it.readText() }
                val pin = output.lineSequence().map { it.trim().replace(":", "") }
                    .firstOrNull { it.matches(Regex("[0-9a-fA-F]{64}")) }
                return requireNotNull(pin) { "Check HTTPS service and certificate in the router console" }
                    .chunked(2).joinToString(":")
            } finally { channel.disconnect() }
        } finally { session.disconnect() }
    }
}
