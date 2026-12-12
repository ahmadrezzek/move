package com.ispmanager.app.ui

import androidx.compose.runtime.*
import com.ispmanager.app.data.*
import kotlinx.coroutines.*
import org.json.JSONArray
import java.time.Instant

internal data class Access(val name: String, val flags: Set<String>, val deadline: Long)
internal val LocalAccess = compositionLocalOf { Access("", emptySet(), 0) }

internal fun cachedAccess(session: Session): Access {
    val denied = Access("", emptySet(), 0)
    val pem = session.publicKeyPem ?: return denied
    val list = JSONArray(session.licenceTokens ?: "[]")
    var best = denied
    for (i in 0 until list.length()) {
        val p = LicenceCheck.verify(list.getJSONObject(i).getString("token"), pem) ?: continue
        if (p.optString("account_id") != session.activityScope) continue
        val flags = p.optJSONArray("features") ?: continue
        val deadline = listOf("licence_expires_at", "offline_until", "feature_until").minOf {
            Instant.parse(p.getString(it)).toEpochMilli()
        }
        if (deadline > System.currentTimeMillis() && deadline > best.deadline) {
            val allowed = (0 until flags.length()).map { flags.getString(it) }.toMutableSet()
            var next = deadline
            val changes = p.optJSONObject("feature_changes")
            changes?.keys()?.forEach { key ->
                val change = changes.getJSONObject(key)
                val at = Instant.parse(change.getString("at")).toEpochMilli()
                if (at > System.currentTimeMillis()) next = minOf(next, at)
                else if (change.getBoolean("allow")) allowed.add(key) else allowed.remove(key)
            }
            best = Access(p.optString("plan_name"), allowed, next)
        }
    }
    return best
}

@Composable
internal fun AccessProvider(session: Session, content: @Composable () -> Unit) {
    val auth = session.token
    val denied = Access("", emptySet(), 0)
    var access by remember(auth) { mutableStateOf(runCatching { cachedAccess(session) }.getOrDefault(denied)) }
    LaunchedEffect(auth) {
        if (auth == null) return@LaunchedEffect
        while (isActive && session.token == auth) {
            val remaining = access.deadline - System.currentTimeMillis()
            delay(if (remaining <= 0) 60000L else remaining.coerceIn(1000L, 60000L))
            if (access.deadline <= System.currentTimeMillis()) access = runCatching { cachedAccess(session) }.getOrDefault(denied)
            try {
                val latest = withContext(Dispatchers.IO) { ServerApi.licenceTokens(auth) }
                if (session.token != auth) break
                session.licenceTokens = latest.toString()
                access = withContext(Dispatchers.Default) { cachedAccess(session) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e is ServerException && e.code == 401) {
                    if (session.token == auth) session.licenceTokens = null
                    access = denied
                }
            }
        }
    }
    CompositionLocalProvider(LocalAccess provides access, content = content)
}

@Composable
internal fun Feature(key: String?, content: @Composable () -> Unit) {
    val access = LocalAccess.current
    if (key == null || key in access.flags) content()
    else SectionCard("Feature locked") {
        Text(if (access.name.isBlank()) "Connect to the updated server to verify permissions."
            else "Your plan does not include this feature. Contact the owner to change your plan.", color = Ui.Muted)
    }
}

internal fun Screen.permission(): String? = when(this) {
    Screen.List, Screen.Speeds, is Screen.Detail, is Screen.Form -> "broadband"
    Screen.Network, Screen.DishTools, is Screen.SectorDetail, is Screen.SectorForm -> "network"
    Screen.Billing -> "billing"
    Screen.Sales, Screen.OverviewSales -> "sales"
    Screen.Hotspot -> "hotspot"
    Screen.Alerts -> "alerts"
    else -> null
}
