package com.ispmanager.app.data

import java.time.LocalDate

fun cents(text: String): Long? {
    val value = text.trim().replace('٫','.').map { it.digitToIntOrNull()?.toString() ?: it.toString() }.joinToString("")
    if (!Regex("[0-9]{1,9}(\\.[0-9]{1,2})?").matches(value)) return null
    return value.toBigDecimal().movePointRight(2).longValueExact()
}
fun usd(amount: Long) = "$" + java.math.BigDecimal.valueOf(amount, 2).toPlainString()

// The last day is included. An early renewal starts the day after the existing term.
fun termEnd(today: LocalDate, existing: LocalDate?, amount: Int, months: Boolean): LocalDate? {
    if (amount !in 1..(if (months) 120 else 3650)) return null
    val start = existing?.takeUnless { it < today }?.plusDays(1) ?: today
    val anniversary = if (months) start.plusMonths(amount.toLong()) else start.plusDays(amount.toLong())
    return (if (months && anniversary.dayOfMonth < start.dayOfMonth) anniversary else anniversary.minusDays(1))
        .takeIf { it.year <= 9999 }
}

data class Movement(val id: String, val date: LocalDate, val end: LocalDate?, val billed: Long, val paid: Long, val cost: Long, val reverses: String = "", val reason: String = "")
data class Term(val rows: List<Movement> = emptyList(), val automatic: Boolean = false, val stopped: Boolean = false) {
    val end = rows.lastOrNull { it.end != null }?.end
    val paid = rows.sumOf { it.paid }
    val billed = rows.sumOf { it.billed }
    val cost = rows.sumOf { it.cost }
    val debt = billed - paid
    fun append(row: Movement, today: LocalDate): Term {
        require(row.date == today && rows.none { it.id == row.id })
        if (row.reverses.isNotEmpty()) {
            val original = rows.single { it.id == row.reverses }
            require(original.reverses.isEmpty() && rows.none { it.reverses == original.id })
            require(row.reason.isNotBlank() && row.reason.length <= 160 && row.reason.none { it.isISOControl() })
            require(row.end == null && row.billed == -original.billed && row.paid == -original.paid && row.cost == -original.cost)
            require(debt + row.billed - row.paid >= 0)
            return copy(rows = rows + row)
        }
        require(listOf(row.billed,row.paid,row.cost).all { it in 0..99999999999L })
        require(row.paid <= debt + row.billed)
        if (row.end == null) require(end != null && row.billed == 0L && row.cost == 0L && row.paid > 0)
        else require(row.end >= today && (end == null || row.end > end))
        return copy(rows = rows + row)
    }
    fun expired(day: LocalDate) = end?.isBefore(day) == true
    fun targetDisabled(day: LocalDate, disabled: Boolean): Boolean? = when {
        end == null -> null
        expired(day) && automatic && !disabled -> true
        !expired(day) && stopped && disabled -> false
        else -> null
    }
}
