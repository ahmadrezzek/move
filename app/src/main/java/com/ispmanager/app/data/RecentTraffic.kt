package com.ispmanager.app.data

// Monotonic timestamps. Never bridge a missing session or an extended sampling gap.
object RecentTraffic {
    data class Rates(val seconds: Int, val download: Long, val upload: Long, val peakDown: Long, val peakUp: Long)
    private data class Reading(val at: Long, val bytes: Pair<Long,Long>)
    private val windows = mutableMapOf<String,MutableMap<String,ArrayDeque<Reading>>>()

    @Synchronized fun record(key: String, at: Long, counters: Map<String,Pair<Long,Long>>) {
        windows.entries.removeAll { it.value.values.none { q -> at - q.last().at <= 120000 } }
        val users = windows.getOrPut(key) { mutableMapOf() }
        users.keys.retainAll(counters.keys)
        for ((user, bytes) in counters) {
            val q = users.getOrPut(user) { ArrayDeque() }
            val prev = q.lastOrNull()
            if (prev != null) {
                if (at <= prev.at) continue
                if (at - prev.at > 35000 || bytes.first < prev.bytes.first || bytes.second < prev.bytes.second) q.clear()
                else if (at - prev.at < 1000) continue
            }
            q.addLast(Reading(at, bytes))
            while (at - q.first().at > 120000) q.removeFirst()
        }
    }

    @Synchronized fun rates(key: String, user: String, now: Long): Rates? {
        val q = windows[key]?.get(user) ?: return null
        if (q.size < 2 || now - q.last().at !in 0L..35000L) return null
        val ms = q.last().at - q.first().at
        fun rate(a: Reading, b: Reading, down: Boolean): Long {
            fun bytes(r: Reading) = if (down) r.bytes.first else r.bytes.second
            return ((bytes(b) - bytes(a)) * 8000.0 / (b.at - a.at)).toLong()
        }
        return Rates((ms/1000).toInt(), rate(q.first(),q.last(),true), rate(q.first(),q.last(),false),
            q.zipWithNext { a,b -> rate(a,b,true) }.max(), q.zipWithNext { a,b -> rate(a,b,false) }.max())
    }
}

fun offlineSummary(sector: String?, dish: String?): String = buildString {
    appendLine("🔴 اشتراكك غير متصل حالياً.")
    appendLine(when (sector) {
        "up" -> "🟢 المرسل الموجّه إليك يعمل."
        "down" -> "🔴 المرسل الموجّه إليك لا يستجيب."
        else -> "⚪ تعذر التحقق من المرسل."
    })
    appendLine(when {
        sector == "down" -> "⚪ تعذر التحقق من الصحن عبر هذا المرسل."
        dish == "up" -> "🟢 الصحن الخاص بك يعمل."
        dish == "down" && sector == "up" -> "🔴 الصحن الخاص بك لا يستجيب."
        else -> "⚪ تعذر التحقق من الصحن."
    })
    append(when {
        sector == "down" -> "لا تغيّر إعدادات أجهزتك. يرجى التواصل مع الدعم."
        sector == "up" && dish == "down" -> "يرجى التأكد من كهرباء الصحن والكابلات."
        sector == "up" && dish == "up" -> "يرجى التأكد من تشغيل الراوتر المنزلي وتوصيل الكابل."
        else -> "يرجى التواصل مع الدعم لإكمال الفحص."
    })
}
