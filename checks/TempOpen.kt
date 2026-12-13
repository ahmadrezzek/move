import com.ispmanager.app.data.TempOpen

fun main() {
    val phone = "10.99.200.5"
    val router = "10.99.0.4"
    check(TempOpen.valid(phone, router, "192.168.1.20"))
    for (ip in listOf(phone,router,"10.99.0.5","10.99.200.10","127.0.0.1","8.8.8.8","192.168.0.555","10.2.3.4/24"))
        check(!TempOpen.valid(phone, router, ip))
    check(TempOpen.pickPort((20000..29999).toSet()) == null)
    check(TempOpen.pickPort(emptySet())!! in 20000..29999)
    println("Temporary target and port checks passed")
}
