import com.ispmanager.app.data.*

fun main() {
    val rows = listOf(
        SaleEntry("1", "2026-11-30", SaleEntry.HOTSPOT, 3500.0, "card"),
        SaleEntry("2", "2026-12-01", SaleEntry.BROADBAND, 12.5, "user"),
        SaleEntry("3", "2026-12-02", SaleEntry.HOTSPOT, 1500.0, "card"),
        SaleEntry("4", "2026-12-02", SaleEntry.BROADBAND, 7.5, "user")
    )
    check(salesBuckets(rows, null, true) == listOf(
        SalesBucket("2026-12", 1500.0, 1, 20.0, 2),
        SalesBucket("2026-11", 3500.0, 1, 0.0, 0)
    ))
    check(salesBuckets(rows, SaleEntry.BROADBAND, true).single() == SalesBucket("2026-12", 0.0, 0, 20.0, 2))
    check(salesBuckets(rows, SaleEntry.HOTSPOT, false).all { it.bbN == 0 && it.hsN == 1 })
    check(salesBuckets(rows, null, false).first() == SalesBucket("2026-12-02", 1500.0, 1, 7.5, 1))
    check(salesBuckets(emptyList(), null, false).isEmpty())
    check(alertLevel("sector_down") == AlertLevel.Critical)
    check(alertLevel("rogue_dhcp") == AlertLevel.Critical)
    check(alertLevel("port_rate") == AlertLevel.Warning)
    check(alertLevel("router_up") == AlertLevel.Recovery)
    check(alertLevel("card_used") == AlertLevel.Info)
    check(alertLevel("card_expired") == AlertLevel.Info)
    println("11 checks passed")
}
