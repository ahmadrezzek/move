package com.ispmanager.app.data

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

data class QuietHours(val enabled: Boolean = false, val start: Int = 1320, val end: Int = 420, val allowCritical: Boolean = false) {
    fun silent(level: AlertLevel, time: LocalTime = LocalTime.now()): Boolean {
        if (!enabled || start == end || (allowCritical && level == AlertLevel.Critical)) return false
        val now = time.hour * 60 + time.minute
        return if (start < end) now in start until end else now >= start || now < end
    }
}

fun AlertEvent.matchesAlert(query: String, type: String, from: Long?, through: Long?, zone: ZoneId = ZoneId.systemDefault()): Boolean {
    if (type.isNotBlank() && kind.substringBefore('_') != type) return false
    val day = Instant.ofEpochMilli(time).atZone(zone).toLocalDate().toEpochDay()
    if (from != null && day < from || through != null && day > through) return false
    val q = query.trim()
    return q.isEmpty() || eventTitle(this).contains(q, true) || eventDetail(this).contains(q, true) ||
        args.any { it.contains(q, true) }
}

val alertTypes = linkedMapOf(
    "" to "All types", "router" to "Router", "sector" to "Sectors", "dish" to "Receiver dishes",
    "port" to "Ports", "wan" to "WAN traffic", "mass" to "Mass disconnections",
    "dup" to "Duplicate sessions", "rogue" to "Unknown DHCP", "card" to "Hotspot cards"
)

// One tracker per monitored connection. Durations use elapsed time, unaffected by wall-clock changes.
class OutageTracker {
    private val starts = mutableMapOf<List<String>,Long>()
    fun reconcile(snapshot: Snapshot) {
        val up = snapshot.dishes.filter { it.isUp }.map { listOf("dish", it.host, it.user) }.toSet()
        starts.keys.removeAll(up)
    }

    fun record(e: AlertEvent, elapsed: Long): AlertEvent {
        val kind = e.kind.substringBefore('_')
        val key = when (kind) {
            "router" -> listOf(kind)
            "sector" -> listOf(kind, e.args[0], e.args[3])
            "dish" -> listOf(kind, e.args[1], e.args.getOrElse(2) { e.args[0] })
            "port" -> listOf(kind, e.args[0])
            else -> return e
        }
        if (e.kind.endsWith("_down")) starts.putIfAbsent(key, elapsed)
        if (!e.kind.endsWith("_up")) return e
        val start = starts.remove(key) ?: return e
        return e.copy(durationMs = (elapsed - start).takeIf { it >= 0 })
    }
}
