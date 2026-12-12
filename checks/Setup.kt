import com.ispmanager.app.data.SetupRules

fun main() {
    listOf("10.1.2.3", "192.168.88.1", "172.16.0.1", "172.31.0.254").forEach { check(SetupRules.localIp(it)) }
    listOf("8.8.8.8","172.15.0.1","172.32.0.1","127.0.0.1","10.01.0.1","192.168.0.256","10.0.0.1:80").forEach {
        check(!SetupRules.localIp(it))
    }
    check(SetupRules.identity("CHR", "", "ab12-cd34") == "CHRAB12CD34")
    check(SetupRules.identity("RB", "a12345", "") == "A12345")
    check(runCatching { SetupRules.identity("CHR", "a12345", "") }.isFailure)
    check(!SetupRules.supported("6.49", true))
    check(SetupRules.supported("7.1 (stable)", true))
    check(!SetupRules.supported("7.8", false))
    check(SetupRules.supported("7.10.2", false))
    println("18 setup checks passed")
}
