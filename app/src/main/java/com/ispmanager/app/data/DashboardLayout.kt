package com.ispmanager.app.data

import kotlin.math.roundToInt

enum class DashCard(val title: String, val feature: String? = null) {
    CLIENTS("Subscriber overview", "broadband"),
    WAN("WAN traffic"),
    DEVICES("Network devices", "network"),
    BILLING("Payments and deadlines", "billing"),
    SALES("Today's sales", "sales"),
    CARDS("Hotspot card status", "hotspot"),
    HEALTH("Network health", "health"),
    ROUTER("Router details"),
    ATTENTION("Needs attention", "network"),
    TOP("Top users right now", "broadband"),
    ACTIONS("Subscriber shortcuts", "broadband");

    fun allowed(flags: Set<String>) = feature == null || feature in flags
}

data class DashboardLayout(
    val order: List<DashCard> = DashCard.entries.toList(),
    val hidden: Set<DashCard> = emptySet(),
    val down: Int = 0,
    val up: Int = 0
) {
    fun visible(flags: Set<String>) = order.filter { it.allowed(flags) && it !in hidden }
    fun move(card: DashCard, delta: Int, flags: Set<String>): DashboardLayout {
        val enabled = order.filter { it.allowed(flags) }
        if (card !in enabled) return this
        val other = enabled.getOrNull(enabled.indexOf(card) + delta) ?: return this
        return copy(order = order.map { when (it) { card -> other; other -> card; else -> it } })
    }
    fun encode() = listOf(order.joinToString(","), hidden.joinToString(","), down, up).joinToString("|")
    companion object {
        fun decode(value: String): DashboardLayout {
            val parts = value.split('|')
            fun cards(i: Int) = parts.getOrNull(i).orEmpty().split(',').mapNotNull { name ->
                DashCard.entries.find { it.name == name }
            }
            fun capacity(i: Int) = parts.getOrNull(i)?.toIntOrNull()?.takeIf { it in 0..9999999 } ?: 0
            return DashboardLayout((cards(0) + DashCard.entries).distinct(), cards(1).toSet(), capacity(2), capacity(3))
        }
    }
}

fun lineUse(rate: Long?, capacity: Int): Int? =
    if (rate == null || rate < 0 || capacity <= 0) null else (rate / (capacity * 10000.0)).roundToInt()

data class DeviceCounts(val up: Int, val down: Int, val unknown: Int)
fun deviceCounts(states: List<String>): DeviceCounts {
    val up = states.count { it.equals("up", true) }
    val down = states.count { it.equals("down", true) }
    return DeviceCounts(up, down, states.size - up - down)
}
