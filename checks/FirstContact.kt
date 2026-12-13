import com.ispmanager.app.data.*
import java.net.ServerSocket
import java.net.InetAddress
import kotlin.concurrent.thread

fun main() {
    check(FirstSetup.routes(EntryMode.AUTO,443,false).map { it.first } == listOf(EntryMode.TLS,EntryMode.SSH,EntryMode.HTTP))
    check(FirstSetup.routes(EntryMode.AUTO,8443,true)==listOf(EntryMode.TLS to 8443))
    check(runCatching { FirstSetup.routes(EntryMode.HTTP,80,true) }.isFailure)
    check(runCatching { FirstSetup.routes(EntryMode.SSH,22,true) }.isFailure)
    check(runCatching { FirstSetup.routes(EntryMode.AUTO,0,false) }.isFailure)
    val pin="ab".repeat(32)
    val response="ARAM-PORT=8443\nARAM-PIN=$pin"
    val result=CertificateBootstrap.parseResult(response)
    check(result.first==8443 && result.second==pin.chunked(2).joinToString(":"))
    for(bad in listOf(response.dropLast(1),response+"\n"+response,"ARAM-PORT=0\nARAM-PIN=$pin","")) {
        check(runCatching { CertificateBootstrap.parseResult(bad) }.isFailure)
    }
    val script=bootstrapCommands("0123456789","ABCDE123")
    check(script.indexOf("backup save") in 1 until script.indexOf("/certificate add"))
    check("ABCDE123" in script && "ARAM-PORT" in script && "ARAM-PIN" in script && "password" !in script)
    check(runCatching { bootstrapCommands("0123456789","bad value") }.isFailure)
    val admin=RouterConn("","","192.168.88.1",443,"admin","example",true,null)
    val draft=FirstContact(admin.host,8443,EntryMode.TLS,result.second).pinned(admin)
    check(draft.useHttps && draft.port==8443 && draft.certFingerprint==result.second)
    check(runCatching { FirstContact("192.168.1.1",8443,EntryMode.TLS,result.second).pinned(admin) }.isFailure)
    for(status in listOf(401,302,200,404)) {
        ServerSocket(0,1,InetAddress.getByName("127.0.0.1")).use { server ->
            var request=""
            val worker=thread {
                server.accept().use { socket ->
                    val reader=socket.getInputStream().bufferedReader()
                    while(true) {
                        val line=reader.readLine() ?: break
                        if(line.isEmpty()) break
                        request+=line+"\n"
                    }
                    socket.getOutputStream().write("HTTP/1.1 $status Test\r\nContent-Length: 0\r\n\r\n".toByteArray())
                }
            }
            check(FirstSetup.httpAvailable("127.0.0.1",server.localPort)==(status==401))
            worker.join()
            check("Authorization" !in request && "admin" !in request && "example" !in request)
        }
    }
    println("Bootstrap, pin preservation and unauthenticated local HTTP checks passed")
}
