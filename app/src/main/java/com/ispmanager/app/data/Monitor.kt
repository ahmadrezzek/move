package com.ispmanager.app.data

/** What the router looked like at one moment. */
data class Snapshot(
    val sectors: List<Sector>,
    val dishes: List<DishWatch>,
    /** PPP username -> (display label, sector number) */
    val subs: Map<String, Pair<String, Int?>>,
    val ports: List<Port>,
    /** Names of the PPP sessions that are connected right now (a repeated name = two sessions). */
    val activeNames: List<String> = emptyList(),
    /** False when the session list could not be read, so no conclusion may be drawn from it. */
    val activeKnown: Boolean = true,
    /** DHCP servers nobody approved, as reported by the DHCP alerts on the router. */
    val rogueDhcp: List<RogueDhcp> = emptyList(),
    /** Hotspot cards by name: (profile, state). */
    val cards: Map<String, Pair<String, CardState>> = emptyMap(),
    val cardsKnown: Boolean = false
)

object Monitor {
    suspend fun poll(api: RouterApi): Snapshot {
        val (sectors, dishes) = api.watchLists()
        val subs = api.secretComments().associate { (user, comment) ->
            val info = CommentCodec.parse(comment)
            user to (info.name.ifBlank { user } to info.sector)
        }
        val ports = api.listPorts().filter { it.type == "ether" || it.type == "sfp" }
        val rates = try {
            api.ethernetStatus(ports.filter { it.running }.map { it.name })
        } catch (e: Exception) {
            emptyMap()
        }
        var activeKnown = true
        val active = try { api.activeNames() } catch (e: Exception) { activeKnown = false; emptyList() }
        val rogue = try { api.rogueDhcp() } catch (e: Exception) { emptyList() }
        var cardsKnown = true
        val cards = try { api.cardStates() } catch (e: Exception) { cardsKnown = false; emptyMap() }
        return Snapshot(
            sectors, dishes, subs,
            ports.map { p -> rates[p.name]?.let { p.copy(rate = it.first, fullDuplex = it.second) } ?: p },
            active, activeKnown, rogue, cards, cardsKnown
        )
    }

    // Preserve the last known state for comparisons only, never for live status displays.
    fun retainKnown(previous: Snapshot?, current: Snapshot): Snapshot {
        if (previous == null) return current
        val sectors = previous.sectors.associateBy { it.id to it.host }
        val dishes = previous.dishes.associateBy { it.id to it.host }
        return current.copy(
            sectors = current.sectors.map { if (it.isUp || it.isDown) it else it.copy(status = sectors[it.id to it.host]?.status ?: it.status) },
            dishes = current.dishes.map { if (it.isUp || it.isDown) it else it.copy(status = dishes[it.id to it.host]?.status ?: it.status) }
        )
    }

    fun diff(prev: Snapshot?, cur: Snapshot, now: Long = System.currentTimeMillis()): List<AlertEvent> {
        if (prev == null) return emptyList()
        val out = mutableListOf<AlertEvent>()

        val prevSectors = prev.sectors.associateBy { it.id to it.host }
        val downNow = cur.sectors.filter { it.isDown }.map { it.num }.toSet()
        val downBefore = prev.sectors.filter { it.isDown }.map { it.num }.toSet()

        for (s in cur.sectors) {
            val before = prevSectors[s.id to s.host] ?: continue
            val suffix = if (s.name.isNotBlank() && s.name != "-") " · ${s.name}" else ""
            val affected = cur.subs.values.count { it.second == s.num }.toString()
            if (s.isDown && !before.isDown) {
                out += AlertEvent(now, "sector_down", listOf(s.num.toString(), suffix, affected, s.host))
            } else if (s.isUp && before.isDown) {
                out += AlertEvent(now, "sector_up", listOf(s.num.toString(), suffix, affected, s.host))
            }
        }

        val prevDishes = prev.dishes.associateBy { it.user to it.host }
        for (d in cur.dishes) {
            val before = prevDishes[d.user to d.host] ?: continue
            val (label, sector) = cur.subs[d.user] ?: (d.user to null)
            if (d.isDown && (!before.isDown || (sector in downBefore && sector !in downNow))) {
                // Hidden when the whole sector is down: that is already one alert.
                if (sector == null || sector !in downNow) {
                    out += AlertEvent(now, "dish_down", listOf(label, d.host, d.user))
                }
            } else if (d.isUp && before.isDown) {
                if (sector == null || sector !in downBefore && sector !in downNow) {
                    out += AlertEvent(now, "dish_up", listOf(label, d.host, d.user))
                }
            }
        }

        val prevPorts = prev.ports.associateBy { it.name }
        for (p in cur.ports) {
            val before = prevPorts[p.name] ?: continue
            if (p.disabled) continue
            if (!p.running && before.running) {
                out += AlertEvent(now, "port_down", listOf(p.name, p.comment))
            } else if (p.running && !before.running) {
                out += AlertEvent(now, "port_up", listOf(p.name, p.rate))
            } else if (p.running && before.rate.isNotBlank() && p.rate.isNotBlank() && p.rate != before.rate &&
                speedValue(p.rate) < speedValue(before.rate)
            ) {
                out += AlertEvent(now, "port_rate", listOf(p.name, before.rate, p.rate))
            }
        }

        // Many subscribers gone at once usually means a general fault, not one customer's problem.
        if (prev.activeKnown && cur.activeKnown) {
            val previous = prev.activeNames.toSet()
            val current = cur.activeNames.toSet()
            val dropped = (previous - current).count { user ->
                val sector = cur.subs[user]?.second ?: prev.subs[user]?.second
                sector !in downNow
            }
            if (dropped >= 8 && dropped.toLong() * 100 >= previous.size.toLong() * 15) {
                out += AlertEvent(now, "mass_drop", listOf(dropped.toString(), current.size.toString(), previous.size.toString()))
            }
        }

        val knownRogue = prev.rogueDhcp.map { it.iface + it.mac }.toSet()
        for (r in cur.rogueDhcp) {
            if ((r.iface + r.mac) !in knownRogue) out += AlertEvent(now, "rogue_dhcp", listOf(r.mac, r.iface, r.port))
        }

        if (prev.cardsKnown && cur.cardsKnown) {
            for ((name, now2) in cur.cards) {
                val before = prev.cards[name]?.second ?: continue
                if (before == CardState.NEW && now2.second == CardState.USED) {
                    out += AlertEvent(now, "card_used", listOf(name, now2.first))
                } else if (before != CardState.EXPIRED && now2.second == CardState.EXPIRED) {
                    out += AlertEvent(now, "card_expired", listOf(name, now2.first))
                }
            }
        }

        if (!cur.activeKnown) return out
        val dupBefore = prev.activeNames.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        val dupNow = cur.activeNames.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        for (u in dupNow - dupBefore) {
            out += AlertEvent(now, "dup_session", listOf(cur.subs[u]?.first ?: u))
        }
        return out
    }

    /** "1Gbps" -> 1000, "100Mbps" -> 100, "10Gbps" -> 10000 (in Mbps). */
    fun speedValue(rate: String): Int {
        val n = rate.takeWhile { it.isDigit() || it == '.' }.toDoubleOrNull() ?: return 0
        return when {
            rate.contains("G", ignoreCase = true) -> (n * 1000).toInt()
            else -> n.toInt()
        }
    }
}
