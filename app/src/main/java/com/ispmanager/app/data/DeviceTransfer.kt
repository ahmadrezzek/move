package com.ispmanager.app.data

import com.jcraft.jsch.ChannelSftp
import java.io.ByteArrayOutputStream

object DeviceTransfer {
    fun read(host: String, credentials: SshCreds, secrets: SectorSecrets, path: String): ByteArray {
        require(path == "/tmp/system.cfg" || Regex("isp-(auto|app)-[0-9-]+[.]backup").matches(path))
        val session = SectorSsh.openSession(host, credentials, secrets)
        try {
            session.timeout = 30000
            val channel = session.openChannel("sftp") as ChannelSftp
            try {
                channel.connect(10000)
                val size = channel.stat(path).size
                require(size in 1L..18874368L) { "File must be between 1 byte and 18 MiB" }
                val output = ByteArrayOutputStream(size.toInt())
                channel.get(path).use { stream ->
                    val buffer = ByteArray(32768)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        check(output.size() + count <= size)
                        output.write(buffer, 0, count)
                    }
                }
                check(output.size().toLong() == size) { "Incomplete file" }
                return output.toByteArray()
            } finally { channel.disconnect() }
        } finally { session.disconnect() }
    }
}
