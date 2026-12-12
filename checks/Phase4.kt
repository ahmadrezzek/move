import com.ispmanager.app.data.*

fun main() {
    val key = "test/r1"
    fun record(t: Long, amount: Long) = RecentTraffic.record(key,t,mapOf("alice" to (amount to amount/2)))
    for (i in 0L..25L) record(i*5000, i*625000)
    val rates = checkNotNull(RecentTraffic.rates(key,"alice",125000))
    check(rates.seconds == 120 && rates.download == 1000000L && rates.upload == 500000L)
    check(RecentTraffic.rates("test/r2","alice",125000) == null)
    check(RecentTraffic.rates(key,"bob",125000) == null)
    check(RecentTraffic.rates(key,"alice",170000) == null)
    record(130000,0)
    check(RecentTraffic.rates(key,"alice",130000) == null)
    record(135000,625000)
    RecentTraffic.record(key,140000,emptyMap())
    check(RecentTraffic.rates(key,"alice",140000) == null)
    check("تعذر التحقق من الصحن" in offlineSummary("down","down"))
    check("كهرباء الصحن" in offlineSummary("up","down"))
    check("الراوتر المنزلي" in offlineSummary("up","up"))
    check("لا يستجيب" !in offlineSummary(null,null))
    val original = "isp-free | custom"
    val stamp = AppStamp.mark(AppStamp.mark(original, "Free Speed"), "Free Speed", true)
    check(AppStamp.original(stamp) == original)
    check(stamp.split("ARAM-TEK").size == 2)
    println("12 phase 4 checks passed")
}
