package com.ispmanager.app.data

enum class AlertLevel(val label: String, val accent: String) {
    Critical("Critical", "#C63546"),
    Warning("Warning", "#B96A00"),
    Recovery("Recovery", "#128363"),
    Info("Information", "#376BDC")
}

fun alertLevel(kind: String): AlertLevel = when (kind) {
    "wan_normal" -> AlertLevel.Recovery
    "wan_high", "port_rate", "dup_session" -> AlertLevel.Warning
    "sector_down", "dish_down", "port_down", "router_down", "mass_drop", "rogue_dhcp" -> AlertLevel.Critical
    "router_up", "port_up", "dish_up", "sector_up" -> AlertLevel.Recovery
    else -> AlertLevel.Info
}
