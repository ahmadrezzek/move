package com.ispmanager.app.data

object SetupRules {
    fun localIp(host: String): Boolean {
        val pieces = host.split('.')
        if (pieces.size != 4) return false
        val n = pieces.map {
            val num = it.toIntOrNull() ?: return false
            if (num !in 0..255 || it != num.toString()) return false
            num
        }
        return n[0] == 10 || (n[0] == 172 && n[1] in 16..31) || (n[0] == 192 && n[1] == 168)
    }

    fun identity(board: String, serial: String, systemId: String): String {
        val chr = board.equals("CHR", true)
        val value = (if (chr) systemId else serial).uppercase().trim()
        require(value.matches(Regex("[A-Z0-9-]+"))) { "Router identity unavailable" }
        val id = if (chr) "CHR" + value.replace("-", "") else value
        require(id.matches(Regex("[A-Z0-9]{6,32}"))) { "Router identity unavailable" }
        return id
    }

    fun supported(version: String, secure: Boolean): Boolean {
        val parts = Regex("^(\\d+)\\.(\\d+)").find(version)?.groupValues ?: return false
        return parts[1].toIntOrNull() == 7 && (parts[2].toIntOrNull() ?: 0) >= if (secure) 1 else 9
    }
}
