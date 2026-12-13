package com.ispmanager.app.service

import com.ispmanager.app.data.WanIcon
import com.ispmanager.app.data.WanThresholds
import com.ispmanager.app.data.wanLabel
import com.ispmanager.app.data.AlertLevel
import com.ispmanager.app.data.alertLevel
import com.ispmanager.app.data.OutageTracker
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.ispmanager.app.MainActivity
import com.ispmanager.app.R
import com.ispmanager.app.data.AlertEvent
import com.ispmanager.app.data.AppPrefs
import com.ispmanager.app.data.I18n
import com.ispmanager.app.data.NOTIFY_KINDS
import com.ispmanager.app.data.eventDetail
import com.ispmanager.app.data.eventTitle
import com.ispmanager.app.data.tr
import com.ispmanager.app.data.ConnectionStore
import com.ispmanager.app.data.EventLog
import com.ispmanager.app.data.Monitor
import com.ispmanager.app.data.MonitorPrefs
import com.ispmanager.app.data.RouterApi
import com.ispmanager.app.data.Snapshot
import com.ispmanager.app.data.UsageStore
import com.ispmanager.app.data.WidgetState
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground service that asks the router for the current state every minute or so,
 * writes changes to the local event log and shows a notification for the important ones.
 * The router keeps pinging on its own (Netwatch), so nothing is lost while the app is closed.
 */
class MonitorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        I18n.current = AppPrefs(this).language
        createChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val note = ongoing(tr("Starting..."))
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(ONGOING_ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(ONGOING_ID, note)
        }
        if (job == null) job = scope.launch { loop() }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun loop() {
        val log = EventLog(this)
        val prefs = MonitorPrefs(this)
        var prev: Snapshot? = null
        var prevConnId: String? = null
        var tracker = OutageTracker()
        fun publish(events: List<AlertEvent>) {
            val elapsed = android.os.SystemClock.elapsedRealtime()
            val items = events.map { tracker.record(it, elapsed) }
            log.add(items)
            items.filter { it.kind in NOTIFY_KINDS || it.kind.startsWith("wan_") }.forEach { notifyEvent(it) }
        }
        var failures = 0
        var unreachableSent = false
        val usage = UsageStore(this)
        var prevCounters: Map<String, Pair<Long, Long>>? = null
        val appPreferences = AppPrefs(this)
        val thresholds = WanThresholds()
        var lastSectorRead = 0L
        var lastBilling = 0L

        while (scope.isActive) {
            val conn = try {
                val store = ConnectionStore(this)
                store.loadAll().firstOrNull { it.id == store.loadActiveId() }
            } catch (e: Exception) {
                null // the encrypted store can fail to open on some phones; try again next round
            }
            if (conn == null) {
                thresholds.gap()
                updateOngoing(tr("No router configured"))
            } else {
                if (conn.id != prevConnId) {
                    prev = null
                    prevCounters = null
                    prevConnId = conn.id
                    tracker = OutageTracker()
                    lastBilling = 0L
                    failures = 0
                    unreachableSent = false
                }
                try {
                    val api = RouterApi(conn)
                    val snap = Monitor.poll(api)
                    val known = Monitor.retainKnown(prev, snap)
                    publish(Monitor.diff(prev, known))
                    tracker.reconcile(snap)
                    prev = known
                    val total = snap.subs.size
                    WidgetState(this).save(snap.activeNames.distinct().size, total, snap.sectors.count { it.isDown })
                    StatusWidget.refresh(this)
                    prevCounters = sampleUsage(api, usage, prevCounters, com.ispmanager.app.data.Session(this).activityScope + "/" + conn.id)
                    if (conn.useHttps && !conn.certFingerprint.isNullOrBlank() &&
                        (lastBilling == 0L || android.os.SystemClock.elapsedRealtime() - lastBilling >= 60000)) {
                        lastBilling = android.os.SystemClock.elapsedRealtime()
                        try {
                            val session = com.ispmanager.app.data.Session(this)
                            if (session.token != null && "billing" in com.ispmanager.app.ui.cachedAccess(session).flags) {
                                com.ispmanager.app.data.TermStore(this,session.activityScope,conn.id).periodic(api)
                            }
                        } catch (ex: kotlinx.coroutines.CancellationException) { throw ex }
                        catch (_: Exception) { /* retry on next scheduled check */ }
                    }
                    maybeBackup(api)
                    maybeSalesReports(api)
                    if (System.currentTimeMillis() - lastSectorRead > 120_000L && !readingSectors) {
                        lastSectorRead = System.currentTimeMillis()
                        readingSectors = true
                        val sectors = snap.sectors.filter { it.isUp }
                        scope.launch {
                            try { readSectors(sectors) } finally { readingSectors = false }
                        }
                    }
                    if (unreachableSent) {
                        publish(listOf(AlertEvent(System.currentTimeMillis(), "router_up", listOf(conn.host))))
                    }
                    failures = 0
                    unreachableSent = false
                    val down = snap.sectors.count { it.isDown }
                    val status = if (down > 0) tr("%s sector(s) down", down) else tr("All good · %s sectors up", snap.sectors.size)
                    val display = appPreferences.displayFor(conn.id)
                    val port = try {
                        appPreferences.portFor(conn.id).ifBlank { if (display.needsTraffic) api.defaultRouteInterface().orEmpty() else "" }
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { "" }
                    val traffic = try {
                        if (port.isBlank() || !display.needsTraffic) null else api.trafficNow(listOf(port))[port]
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { null }
                    if (port.isBlank()) thresholds.gap()
                    else for (change in thresholds.sample(conn.id, port, display, traffic)) {
                        val kind = if (change.high) "wan_high" else "wan_normal"
                        val event = AlertEvent(System.currentTimeMillis(), kind, listOf(port,
                            if (change.upload) "↑" else "↓", change.rate.toString(), change.limit.toString()))
                        publish(listOf(event))
                    }
                    val detail = when {
                        display.icon == WanIcon.OFF -> status
                        traffic == null -> tr("WAN reading unavailable") + " · " + status
                        else -> "$port · $status"
                    }
                    updateOngoing(detail, traffic, display.icon)
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) {
                    thresholds.gap()
                    failures++
                    updateOngoing(tr("Cannot reach the router"))
                    if (failures >= 3 && !unreachableSent) {
                        unreachableSent = true
                        val ev = AlertEvent(System.currentTimeMillis(), "router_down", listOf(conn.host))
                        publish(listOf(ev))
                    }
                }
            }
            delay(prefs.intervalSec.coerceAtLeast(15) * 1000L)
        }
    }

    @Volatile private var readingSectors = false

    /** Reads every sector radio that has a saved SSH login, so the saved report stays fresh without the app open. */
    private suspend fun readSectors(sectors: List<com.ispmanager.app.data.Sector>) {
        val secrets = com.ispmanager.app.data.SectorSecrets(this)
        val store = com.ispmanager.app.data.SectorReportStore(this)
        for (sec in sectors) {
            val creds = secrets.get(sec.host) ?: continue
            try {
                store.save(sec.host, com.ispmanager.app.data.SectorSsh.fetch(sec.host, sec.brand, creds, secrets))
            } catch (e: Exception) {
                // The radio may be unreachable from this network; try again next round.
            }
        }
    }

    /** Adds the bytes each subscriber moved since the previous check to today's usage. */
    private suspend fun sampleUsage(
        api: RouterApi, usage: UsageStore, before: Map<String, Pair<Long, Long>>?, key: String
    ): Map<String, Pair<Long, Long>>? {
        return try {
            val now = api.pppCounters()
            com.ispmanager.app.data.RecentTraffic.record(key, android.os.SystemClock.elapsedRealtime(), now)
            if (before != null) {
                val deltas = mutableMapOf<String, Pair<Long, Long>>()
                for ((u, c) in now) {
                    val p = before[u]
                    // A counter that went down means a new session started: count it from zero.
                    val d = if (p == null || c.first < p.first) c.first else c.first - p.first
                    val up = if (p == null || c.second < p.second) c.second else c.second - p.second
                    if (d > 0 || up > 0) deltas[u] = d to up
                }
                usage.add(deltas)
            }
            now
        } catch (e: Exception) {
            before
        }
    }

    /**
     * At the end of each day and each month, a notification with the sales of that day or month: hotspot cards and
     * broadband payments apart. A report missed because the phone was off is sent at the next check.
     */
    private suspend fun maybeSalesReports(api: RouterApi) {
        val permissions = runCatching { com.ispmanager.app.ui.cachedAccess(com.ispmanager.app.data.Session(this)) }.getOrNull()
        if (permissions == null || "sales" !in permissions.flags) return
        val prefs = AppPrefs(this)
        if (!prefs.salesReports) return
        val now = LocalDateTime.now()
        val today = now.toLocalDate()
        val late = now.toLocalTime() >= java.time.LocalTime.of(23, 55)
        val dayTarget = if (late) today else today.minusDays(1)
        val monthTarget = if (late && today.plusDays(1).month != today.month) java.time.YearMonth.from(today) else java.time.YearMonth.from(today).minusMonths(1)
        // The first run only marks the current position, so nothing old is reported.
        if (prefs.lastDailyReport.isEmpty()) { prefs.lastDailyReport = dayTarget.toString(); prefs.lastMonthlyReport = monthTarget.toString(); return }
        val dayDue = prefs.lastDailyReport < dayTarget.toString()
        val monthDue = prefs.lastMonthlyReport < monthTarget.toString()
        if (!dayDue && !monthDue) return

        val store = com.ispmanager.app.data.SalesStore(this)
        try { store.recordCards(api.listCards()) } catch (e: Exception) { /* no hotspot on this router */ }
        val unit = com.ispmanager.app.data.CardTemplate(this).unit()
        if (dayDue) {
            sendReport(tr("Sales of %s", dayTarget.toString()), salesLine(store.all().filter { it.date == dayTarget.toString() }, unit), 7001)
            prefs.lastDailyReport = dayTarget.toString()
        }
        if (monthDue) {
            sendReport(tr("Sales of month %s", monthTarget.toString()), salesLine(store.all().filter { it.date.startsWith(monthTarget.toString()) }, unit), 7002)
            prefs.lastMonthlyReport = monthTarget.toString()
        }
    }

    private fun salesLine(list: List<com.ispmanager.app.data.SaleEntry>, unit: String): String {
        val hs = list.filter { it.kind == com.ispmanager.app.data.SaleEntry.HOTSPOT }
        val bb = list.filter { it.kind != com.ispmanager.app.data.SaleEntry.HOTSPOT }
        fun f(d: Double) = com.ispmanager.app.data.CommentCodec.fmtFee(d)
        return tr("Hotspot: %s cards, %s", hs.size, f(hs.sumOf { it.amount }) + if (unit.isBlank()) "" else " $unit") + "\n" +
            tr("Broadband: %s payments, $%s", bb.size, f(bb.sumOf { it.amount }))
    }

    private fun notification(level: AlertLevel): NotificationCompat.Builder {
        val silent = MonitorPrefs(this).quiet.silent(level)
        return NotificationCompat.Builder(this, if (silent) CHANNEL_QUIET else channel(level))
            .setSilent(silent)
            .setPriority(if (silent) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_DEFAULT)
    }

    private fun sendReport(title: String, text: String, id: Int) {
        val n = notification(AlertLevel.Info)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text.replace("\n", " · "))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(contentIntent("sales"))
            .build()
        try { getSystemService(NotificationManager::class.java).notify(id, n) } catch (ex: SecurityException) { /* notifications denied */ }
    }

    /** Once a day, when the user turned it on: save a backup on the router and keep the last 7. */
    private suspend fun maybeBackup(api: RouterApi) {
        val prefs = AppPrefs(this)
        if (!prefs.autoBackup) return
        if (System.currentTimeMillis() - prefs.lastBackup < 23 * 3600_000L) return
        try {
            api.createBackup("isp-auto-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")))
            prefs.lastBackup = System.currentTimeMillis()
            val autos = api.listBackupFiles().filter { it.name.startsWith("isp-auto-") }
                .sortedByDescending { it.name }
            // Each backup is two files (.backup and .rsc), so 14 files = 7 days.
            autos.drop(14).forEach { try { api.deleteFile(it.id) } catch (e: Exception) { /* keep going */ } }
        } catch (e: Exception) {
            // Try again at the next check.
        }
    }

    private fun contentIntent(destination: String = "alerts"): PendingIntent = PendingIntent.getActivity(
        this, if (destination == "sales") 2 else 1, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra("destination", destination),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    // Rounded WAN download in Mbps. Android decides how much room the status icon gets.
    private fun rateIcon(rx: Long): android.graphics.drawable.Icon {
        val bitmap = android.graphics.Bitmap.createBitmap(96, 96, android.graphics.Bitmap.Config.ARGB_8888)
        val label = wanLabel(rx)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            textAlign = android.graphics.Paint.Align.CENTER
            textSize = 88f
            textSize *= minOf(1f, 94f / measureText(label))
        }
        android.graphics.Canvas(bitmap).drawText(label, 48f, 48f - (paint.ascent() + paint.descent()) / 2f, paint)
        return android.graphics.drawable.Icon.createWithBitmap(bitmap)
    }

    private fun ongoing(text: String, rates: Pair<Long, Long>? = null, mode: WanIcon = WanIcon.DOWN): Notification =
        Notification.Builder(this, CHANNEL_MONITOR)
            .apply {
                if (rates == null || mode == WanIcon.OFF) {
                    setSmallIcon(R.drawable.ic_notify)
                    setContentTitle("ISP Manager")
                } else {
                    val speed = mode.value(rates)
                    if (speed == null) setSmallIcon(R.drawable.ic_notify) else setSmallIcon(rateIcon(speed))
                    setContentTitle("WAN ↓ " + com.ispmanager.app.data.formatBps(rates.first) +
                        "  ↑ " + com.ispmanager.app.data.formatBps(rates.second))
                }
            }
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentIntent())
            .build()

    private fun updateOngoing(text: String, rates: Pair<Long, Long>? = null, mode: WanIcon = WanIcon.DOWN) {
        getSystemService(NotificationManager::class.java).notify(ONGOING_ID, ongoing(text, rates, mode))
    }

    private fun notifyEvent(e: AlertEvent) {
        val n = notification(alertLevel(e.kind))
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(android.graphics.Color.parseColor(com.ispmanager.app.data.alertLevel(e.kind).accent))
            .setContentTitle(eventTitle(e))
            .setContentText(eventDetail(e))
            .setStyle(NotificationCompat.BigTextStyle().bigText(eventDetail(e)))
            .setAutoCancel(true)
            .setContentIntent(contentIntent())
            .build()
        try {
            getSystemService(NotificationManager::class.java)
                .notify(if (e.kind.startsWith("wan_")) (if (e.args[1] == "↑") 110002 else 110001) else nextAlertId.getAndIncrement(), n)
        } catch (ex: SecurityException) {
            // Notification permission was denied; the event is still in the log.
        }
    }

    companion object {
        private val nextAlertId = java.util.concurrent.atomic.AtomicInteger(200000 + (System.currentTimeMillis() % 10000000).toInt())
        private const val CHANNEL_QUIET = "alerts_quiet"
        fun channel(level: AlertLevel) = if (level == AlertLevel.Critical) "alerts" else "alerts_" + level.name.lowercase()
        const val CHANNEL_MONITOR = "monitor"
        private const val ONGOING_ID = 1

        fun createChannels(context: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val nm = context.getSystemService(NotificationManager::class.java)
            AlertLevel.entries.forEach { level ->
                val importance = if (level == AlertLevel.Critical || level == AlertLevel.Warning)
                    NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_DEFAULT
                nm.createNotificationChannel(NotificationChannel(channel(level), tr(level.label), importance))
            }
            nm.createNotificationChannel(NotificationChannel(CHANNEL_QUIET, tr("Quiet hours"), NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
                enableVibration(false)
            })
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_MONITOR, tr("Monitoring status"), NotificationManager.IMPORTANCE_LOW)
            )
        }

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, MonitorService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MonitorService::class.java))
        }
    }
}
