import com.ispmanager.app.data.*

fun main() {
    check(wanGatewayPort("192.0.2.1%ether1") == "ether1")
    check(wanGatewayPort("pppoe-out1") == "pppoe-out1")
    check(wanGatewayPort("192.0.2.1") == null)
    check(wanGatewayPort("192.0.2.1%vlan10,192.0.2.2%vlan20") == "vlan10")
    val pair = 100_000_000L to 20_000_000L
    check(WanIcon.DOWN.value(pair) == pair.first)
    check(WanIcon.UP.value(pair) == pair.second)
    check(WanIcon.BOTH.value(pair) == 120_000_000L)
    check(WanIcon.PLAIN.value(pair) == null && WanIcon.OFF.value(pair) == null)
    check(!WanDisplay(WanIcon.OFF).needsTraffic && WanDisplay(WanIcon.OFF, up=5).needsTraffic)
    check(listOf(0L,1L,999999L,1000000L,999999999L,1000000000L).map(::wanLabel) ==
        listOf("0","<1","<1","1","999","1G+"))
    val state = WanThresholds()
    val config = WanDisplay(down=100, up=20)
    fun feed(r: Pair<Long,Long>? = pair, id: String = "A", port: String = "wan", limits: WanDisplay = config) =
        state.sample(id, port, limits, r)
    check(feed().isEmpty())
    check(feed(null).isEmpty())
    check(feed().isEmpty())
    val high = feed()
    check(high.size == 2 && high.all { it.high } && high.map { it.upload } == listOf(false,true))
    repeat(4) { check(feed().isEmpty()) }
    repeat(2) { check(feed(90_000_000L to 18_000_000L).isEmpty()) }
    val low = 89_999_999L to 19_000_000L
    check(feed(low).isEmpty())
    state.gap()
    check(feed(low).isEmpty())
    check(feed(low).single().let { !it.high && !it.upload })
    check(feed().isEmpty())
    check(feed(id="B").isEmpty())
    check(feed(id="B", port="wan2").isEmpty())
    check(feed(id="B", port="wan2", limits=WanDisplay(up=10)).isEmpty())
    check(feed(id="B", port="wan2", limits=WanDisplay(up=10)).single().upload)
    repeat(3) { check(feed(limits=WanDisplay()).isEmpty()) }
    check(alertLevel("wan_high")==AlertLevel.Warning && alertLevel("wan_normal")==AlertLevel.Recovery)
    println("WAN display and alert tests passed")
}
