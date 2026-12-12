package com.ispmanager.app.data

/** One sale: a hotspot card used for the first time, or a broadband month paid. [date] is yyyy-MM-dd. */
data class SaleEntry(val id: String, val date: String, val kind: String, val amount: Double, val ref: String) {
    companion object {
        const val HOTSPOT = "hotspot"
        const val BROADBAND = "broadband"
    }
}

data class SalesBucket(val label: String, val hsSum: Double, val hsN: Int, val bbSum: Double, val bbN: Int)

/** Keep hotspot units separate from broadband dollars, including in the combined report. */
fun salesBuckets(sales: List<SaleEntry>, kind: String?, monthly: Boolean): List<SalesBucket> =
    sales.filter { kind == null || it.kind == kind }
        .groupBy { if (monthly) it.date.take(7) else it.date }
        .map { (label, rows) ->
            val hotspot = rows.filter { it.kind == SaleEntry.HOTSPOT }
            val broadband = rows.filter { it.kind == SaleEntry.BROADBAND }
            SalesBucket(label, hotspot.sumOf { it.amount }, hotspot.size, broadband.sumOf { it.amount }, broadband.size)
        }.sortedByDescending { it.label }
