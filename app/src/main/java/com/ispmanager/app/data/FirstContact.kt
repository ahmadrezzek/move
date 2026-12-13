package com.ispmanager.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.net.Proxy
import java.security.MessageDigest
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager

internal enum class EntryMode(val label:String,val port:Int) {
    AUTO("Automatic connection",443), TLS("HTTPS",443), SSH("SSH",22), HTTP("HTTP",80)
}

internal data class FirstContact(val host:String,val port:Int,val mode:EntryMode,val fingerprint:String="",val key:String="") {
    fun pinned(admin:RouterConn):RouterConn {
        check(admin.host==host && mode!=EntryMode.AUTO && mode!=EntryMode.SSH)
        return admin.copy(port=port,useHttps=mode==EntryMode.TLS,certFingerprint=fingerprint.ifBlank { null })
    }
}

internal object FirstSetup {
    fun routes(mode:EntryMode,port:Int,pinned:Boolean):List<Pair<EntryMode,Int>> {
        require(port in 1..65535)
        if(pinned) {
            check(mode==EntryMode.AUTO || mode==EntryMode.TLS) { "Use the saved secure connection" }
            return listOf(EntryMode.TLS to port)
        }
        return if(mode==EntryMode.AUTO) listOf(EntryMode.TLS to port,EntryMode.SSH to 22,EntryMode.HTTP to 80)
            else listOf(mode to port)
    }

    // Do not send an HTTP request or any account details during TLS discovery.
    fun tlsPin(host:String,port:Int):String {
        val trust=PinningTrustManager(null)
        val ssl=SSLContext.getInstance("TLS").apply { init(null,arrayOf<TrustManager>(trust),null) }
        Socket(Proxy.NO_PROXY).use { raw ->
            raw.connect(InetSocketAddress(host,port),3000)
            raw.soTimeout=4500
            (ssl.socketFactory.createSocket(raw,host,port,true) as SSLSocket).use { it.startHandshake() }
        }
        return requireNotNull(trust.seen)
    }

    suspend fun find(host:String,mode:EntryMode,port:Int,saved:String?):FirstContact = withContext(Dispatchers.IO) {
        require(SetupRules.localIp(host)) { "Use a private IPv4 address" }
        for((kind,p) in routes(mode,port,!saved.isNullOrBlank())) {
            when(kind) {
                EntryMode.TLS -> {
                    val pin=try { tlsPin(host,p) } catch(_:java.io.IOException) { continue }
                    check(saved.isNullOrBlank() || saved.equals(pin,true)) { "Saved router certificate mismatch" }
                    return@withContext FirstContact(host,p,kind,pin)
                }
                EntryMode.SSH -> {
                    val key=CertificateBootstrap.discover(host,p) ?: continue
                    val bytes=Base64.getDecoder().decode(key.substringAfter(' '))
                    val hash=MessageDigest.getInstance("SHA-256").digest(bytes)
                    return@withContext FirstContact(host,p,kind,Base64.getEncoder().withoutPadding().encodeToString(hash),key)
                }
                EntryMode.HTTP -> {
                    if (!httpAvailable(host,p)) continue
                    return@withContext FirstContact(host,p,kind)
                }
                else -> error("Connection failed")
            }
        }
        error(if (!saved.isNullOrBlank()) "Use the saved secure connection" else "No local setup service found")
    }

    fun httpAvailable(host:String,port:Int):Boolean = try {
        Socket(Proxy.NO_PROXY).use { socket ->
            socket.connect(InetSocketAddress(host,port),3000)
            socket.soTimeout=3500
            val probe="GET /rest/system/resource HTTP/1.1\r\nHost: $host:$port\r\nConnection: close\r\n\r\n"
            socket.getOutputStream().write(probe.toByteArray(Charsets.US_ASCII))
            val status=socket.getInputStream().bufferedReader().readLine().orEmpty()
            status.startsWith("HTTP/1.") && status.substringAfter(' ').substringBefore(' ')=="401"
        }
    } catch(_:java.io.IOException) { false }
}

internal fun bootstrapCommands(tag:String,serial:String?):String {
    require(tag.matches(Regex("[a-f0-9]{10}")))
    require(serial==null || serial.matches(Regex("[A-Z0-9]{6,32}")))
    val name="aram-tls-$tag"

    return """
        {
        :local version [/system resource get version]
        :if ([:pick §version 0 2] != "7.") do={ :error "RouterOS v7 required" }
        :local serial ""
        :if ([/system resource get board-name] = "CHR") do={
          :local sid [/system license get system-id]
          :set serial "CHR"
          :for i from=0 to=([:len §sid] - 1) do={
            :local ch [:pick §sid §i (§i + 1)]
            :if (§ch != "-") do={ :set serial (§serial . §ch) }
          }
        } else={ :set serial [/system routerboard get serial-number] }
        :if ([:len §serial] < 6) do={ :error "Missing serial" }
        ${if(serial!=null) """:if (§serial != "$serial") do={ :error "Router identity mismatch" }""" else ""}
        :local svc [/ip service find where name="www-ssl"]
        :if ([:len §svc] != 1) do={ :error "Missing HTTPS service" }
        :local port [/ip service get §svc port]
        :local old [/ip service get §svc certificate]
        :if (([:len §old] > 0) && (§old != "none")) do={ :error "Existing certificate preserved" }
        :if ([:len [/ip service find where port=§port and name!="www-ssl" and disabled=no]] > 0) do={ :error "Port busy" }
        /system backup save name="pre-$name"
        /export file="pre-$name"
        :if ([:len [/file find where name="pre-$name.backup"]] != 1) do={ :error "Missing backup" }
        /certificate add name="$name" common-name="$name" organization="Created by ARAM-TEK App" key-size=2048 days-valid=3650 key-usage=digital-signature,key-encipherment,tls-server,key-cert-sign,crl-sign
        /certificate sign [find where name="$name"] name="$name"
        :local cert [/certificate find where name="$name"]
        :local n 0
        :while (([:len [/certificate get §cert fingerprint]] = 0) && (§n < 30)) do={ :delay 1s; :set n (§n + 1) }
        :local pin [/certificate get §cert fingerprint]
        :if (([:len §pin] != 64) && ([:len §pin] != 95)) do={ :error "Missing SHA256" }
        :if ([:len [/ip service get §svc address]] = 0) do={
          /ip service set §svc address=10.0.0.0/8,172.16.0.0/12,192.168.0.0/16
        }
        /ip service set §svc certificate="$name" disabled=no
        :put ("ARAM-PORT=" . §port)
        :put ("ARAM-PIN=" . §pin)
        }
    """.trimIndent().replace('§','$')
}
