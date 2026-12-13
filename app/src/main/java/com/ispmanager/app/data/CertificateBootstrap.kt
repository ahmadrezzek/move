package com.ispmanager.app.data

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.JSch
import java.io.ByteArrayInputStream
import java.util.Base64

object CertificateBootstrap {
    // A new, empty repository rejects the host during key exchange, before user authentication.
    fun discover(host:String,port:Int):String? {
        require(SetupRules.localIp(host) && port in 1..65535)
        val jsch=JSch()
        var seen:String?=null
        val reject=object:com.jcraft.jsch.HostKeyRepository by jsch.hostKeyRepository {
            override fun check(name:String,bytes:ByteArray):Int {
                val key=com.jcraft.jsch.HostKey(name,bytes)
                if(key.type in listOf("ssh-ed25519","ssh-rsa","ecdsa-sha2-nistp256"))
                    seen=key.type+" "+key.key
                return com.jcraft.jsch.HostKeyRepository.NOT_INCLUDED
            }
        }
        val session=jsch.getSession("setup",host,port)
        session.setHostKeyRepository(reject)
        session.setConfig("StrictHostKeyChecking","yes")
        session.setConfig("PreferredAuthentications","none")
        try { session.connect(4500) } catch(_:com.jcraft.jsch.JSchException) { /* expected rejection */ }
        finally { session.disconnect() }
        return seen
    }

    // Trust is established out of band using the public host key, before sending a password.
    fun install(host: String, user: String, password: String, publicKey: String, script: String, port:Int=22): Pair<Int,String> {
        require(host.matches(Regex("[a-zA-Z0-9.-]{1,253}")))
        val parts = publicKey.trim().split(Regex("\\s+"))
        require(parts.size >= 2 && parts[0] in setOf("ssh-ed25519", "ssh-rsa", "ecdsa-sha2-nistp256"))
        val key = Base64.getDecoder().decode(parts[1])
        require(key.size in 32..4096)
        val jsch = JSch()
        require(SetupRules.localIp(host) && port in 1..65535)
        val endpoint=if(port==22) host else "[$host]:$port"
        val record = "$endpoint ${parts[0]} ${parts[1]}\n"
        jsch.setKnownHosts(ByteArrayInputStream(record.toByteArray()))
        val session = jsch.getSession(user, host, port)
        session.setConfig("StrictHostKeyChecking", "yes")
        session.setConfig("PreferredAuthentications", "password")
        session.setPassword(password)
        try {
            session.connect(10000)
            session.timeout = 90000
            val channel = session.openChannel("exec") as ChannelExec
            try {
                channel.setCommand(script)
                val stream = channel.inputStream
                channel.connect(10000)
                val output = stream.bufferedReader().use { it.readText() }
                return parseResult(output)
            } finally { channel.disconnect() }
        } finally { session.disconnect() }
    }

    fun parseResult(output:String):Pair<Int,String> {
        val lines=output.lineSequence().map { it.trim() }.toList()
        val port=lines.singleOrNull { it.startsWith("ARAM-PORT=") }?.substringAfter('=')?.toIntOrNull()
        val pin=lines.singleOrNull { it.startsWith("ARAM-PIN=") }?.substringAfter('=')?.replace(":","")
        check(port!=null && port in 1..65535 && pin!=null && pin.matches(Regex("[A-Fa-f0-9]{64}"))) {
            "Could not verify automatic HTTPS setup"
        }
        return port to pin.chunked(2).joinToString(":")
    }
}
