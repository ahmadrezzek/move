package com.ispmanager.app.data

enum class WanIcon(val title: String) {
    DOWN("Download in Mbps"), UP("Upload in Mbps"), BOTH("Download + upload in Mbps"),
    PLAIN("Notification only"), OFF("Hide WAN usage");

    fun value(rates: Pair<Long, Long>): Long? = when (this) {
        DOWN -> rates.first
        UP -> rates.second
        BOTH -> rates.first + rates.second
        else -> null
    }
}

data class WanDisplay(val icon: WanIcon = WanIcon.DOWN, val down: Int = 0, val up: Int = 0) {
    val needsTraffic get() = icon != WanIcon.OFF || down > 0 || up > 0
}

fun wanLabel(bps: Long) = when {
    bps >= 1_000_000_000 -> "1G+"
    bps in 1..999_999 -> "<1"
    else -> (bps / 1_000_000).toString()
}

data class WanChange(val upload: Boolean, val high: Boolean, val rate: Long, val limit: Int)

class WanThresholds {
    private class Band {
        private var high = false
        private var streak = 0
        fun sample(rate: Long?, limit: Int, upload: Boolean): WanChange? {
            val threshold = limit * 1_000_000L
            val crossing = rate != null && limit > 0 &&
                if (high) rate < threshold * 9 / 10 else rate >= threshold
            streak = if (crossing) streak + 1 else 0
            if (streak < 2 || rate == null) return null
            high = !high
            streak = 0
            return WanChange(upload, high, rate, limit)
        }
    }
    private var source: Pair<String,String>? = null
    private var limits = 0 to 0
    private var down = Band()
    private var up = Band()

    fun gap() {
        down.sample(null, 0, false)
        up.sample(null, 0, true)
    }

    fun sample(router: String, port: String, config: WanDisplay, rates: Pair<Long,Long>?): List<WanChange> {
        val next = router to port
        if (source != next || limits.first != config.down) down = Band()
        if (source != next || limits.second != config.up) up = Band()
        source = next
        limits = config.down to config.up
        return listOfNotNull(down.sample(rates?.first, config.down, false), up.sample(rates?.second, config.up, true))
    }
}

// RouterOS can return an interface directly (e.g. PPPoE) or an IP%interface.
// Never guess a LAN port when the default route cannot be resolved.
fun wanGatewayPort(gateway: String): String? {
    val first = gateway.substringBefore(',').trim()
    val port = first.substringAfter('%').substringBefore('@').trim()
    if (port.isEmpty() || port.any { it.isISOControl() }) return null
    if ('%' !in first && (':' in port || port.all { it.isDigit() || it == '.' })) return null
    return port
}
