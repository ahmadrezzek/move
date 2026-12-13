import com.ispmanager.app.data.*

fun main() {
    val initial = DashboardLayout()
    val flags = setOf("network","billing")
    check(initial.visible(emptySet()) == listOf(DashCard.WAN,DashCard.ROUTER))
    check(initial.move(DashCard.WAN,-1,flags) == initial)
    val moved = initial.move(DashCard.ROUTER,-1,flags).copy(hidden=setOf(DashCard.DEVICES), down=100, up=25)
    check(moved.visible(flags) == listOf(DashCard.WAN,DashCard.ROUTER,DashCard.BILLING,DashCard.ATTENTION))
    check(moved.visible(flags + "sales").contains(DashCard.SALES))
    check(DashboardLayout.decode(moved.encode()) == moved)
    val bad = DashboardLayout.decode("WAN,WAN,old|junk|-1|??")
    check(bad.order.size == DashCard.entries.size && bad.order.distinct().size == bad.order.size)
    check(bad.down == 0 && bad.up == 0 && bad.hidden.isEmpty())
    check(lineUse(50_000_000,100)==50 && lineUse(30_000_000,25)==120)
    check(lineUse(null,50)==null && lineUse(0,0)==null && lineUse(0,100)==0)
    check(lineUse(1_000_000_000L,1000)==100)
    check(deviceCounts(listOf("UP","down","unknown","", "up")) == DeviceCounts(2,1,2))
    check(deviceCounts(emptyList()) == DeviceCounts(0,0,0))
    println("Dashboard checks passed")
}
