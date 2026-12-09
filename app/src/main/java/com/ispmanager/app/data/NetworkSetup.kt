package com.ispmanager.app.data

import org.json.JSONArray
import org.json.JSONObject

internal class NetworkSetup(private val api: RouterApi, private val steps: JSONArray) {
    private val paths = setOf("/user/group", "/user", "/ip/pool", "/ppp/profile",
        "/interface/pppoe-server/server", "/ip/address", "/ip/hotspot/profile", "/ip/hotspot")
    private val rows = List(steps.length()) { index ->
        val step = steps.getJSONObject(index)
        val path = step.getString("path")
        require(path in paths)
        path to step.getJSONObject("values")
    }

    private fun address(value: String): Long {
        val octets = value.split('.')
        require(octets.size == 4)
        return octets.fold(0L) { total, octet ->
            val n = octet.toInt()
            require(n in 0..255)
            total * 256 + n
        }
    }

    private fun range(value: String): LongRange {
        val start = address(value.substringBefore('/').substringBefore('-'))
        if ('-' in value) return start..address(value.substringAfter('-'))
        val bits = value.substringAfter('/', "32").toInt()
        require(bits in 0..32)
        val length = 1L shl (32 - bits)
        val base = start / length * length
        return base until base + length
    }

    suspend fun inspect() {
        val ports = api.entries("/interface", "name,type,disabled")
        val services = api.entries("/interface/pppoe-server/server", "interface") +
            api.entries("/ip/hotspot", "interface")
        val addresses = api.entries("/ip/address", "address,interface")
        val existing = addresses.map { range(it.getString("address")) } +
            api.entries("/ip/pool", "ranges").flatMap { pool ->
                pool.getString("ranges").split(',').map { range(it.trim()) }
            }
        for ((path, values) in rows) {
            if (values.has("name")) {
                val name = values.getString("name")
                check(api.entries(path, "name").none { it.optString("name") == name }) { "Already configured: $name" }
            }
            if (values.has("interface")) {
                val iface = values.getString("interface")
                check(ports.any { it.optString("name") == iface && !it.optBoolean("disabled") }) { "Interface unavailable: $iface" }
                check(services.none { it.optString("interface") == iface }) { "Service already exists on $iface" }
                check(addresses.none { it.optString("interface") == iface }) { "Use an unaddressed subscriber interface: $iface" }
            }
            if (path == "/ip/pool") {
                val requested = range(values.getString("ranges").substringBefore('-') + "/24")
                check(existing.none { it.first <= requested.last && requested.first <= it.last }) { "Overlapping subnet" }
            }
        }
    }

    suspend fun apply(token: String, id: Int) {
        inspect()
        val created = mutableListOf<Pair<String, String>>()
        try {
            for ((path, values) in rows) {
                val key = api.createEntry(path, values)
                created.add(path to key)
            }
            val password = rows.single { it.first == "/user" }.second.getString("password")
            api.verifyManagement(token, id, password)
        } catch (failure: Exception) {
            val failed = mutableListOf<String>()
            for ((path, key) in created.asReversed()) {
                try { api.removeEntry(path, key) } catch (_: Exception) { failed.add(path) }
            }
            if (failed.isNotEmpty()) error("Check rollback: " + failed.joinToString())
            throw failure
        }
    }
}
