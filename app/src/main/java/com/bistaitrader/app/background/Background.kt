package com.bistaitrader.app.background

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.bistaitrader.app.BistApp
import com.bistaitrader.app.MainActivity
import com.bistaitrader.app.R
import com.bistaitrader.app.data.AppNotice
import com.bistaitrader.app.data.AppSettings
import com.bistaitrader.app.data.NotifyMode
import com.bistaitrader.app.data.Notifier
import com.bistaitrader.core.format.Fmt
import com.bistaitrader.core.market.SessionPhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeUnit

/** Every 15 minutes (Android's minimum for periodic work): one full check. */
class CheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as BistApp).container
        return try {
            withTimeout(8 * 60_000L) { c.trading.runCycle() }
            Result.success()
        } catch (e: Exception) {
            Log.w(TAG, "check failed: ${e.javaClass.simpleName}")
            if (runAttemptCount < 2) Result.retry() else Result.failure()
        }
    }

    companion object {
        private const val TAG = "CheckWorker"
        const val WORK = "bist-check"

        fun schedule(context: Context) {
            try {
                val req = PeriodicWorkRequestBuilder<CheckWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build()
                WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, req)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "WorkManager unavailable: ${e.message}")
            }
        }
    }
}

/**
 * Optional 1-minute watcher for intraday strategies. Started by the user from the app during
 * the session; shows a permanent notification; stops itself when continuous trading ends.
 * Public sites are still limited to one request per symbol per minute (see RateLimiter).
 */
class SessionWatchService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        AndroidNotifier.ensureChannels(this)
        val notification = NotificationCompat.Builder(this, AndroidNotifier.CH_SERVICE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Seans izleniyor")
            .setContentText("Gecikmeli fiyatlar dakikada bir kontrol ediliyor (sanal portföy)")
            .setOngoing(true)
            .setContentIntent(openApp(this))
            .addAction(0, "Durdur", PendingIntent.getService(this, 1, Intent(this, SessionWatchService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE))
            .build()
        try {
            ServiceCompat.startForeground(this, NOTIF_ID, notification,
                if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
        } catch (e: Exception) {
            Log.w("SessionWatch", "cannot start foreground: ${e.javaClass.simpleName}")
            stopSelf(); return START_NOT_STICKY
        }
        if (loop?.isActive != true) loop = scope.launch {
            val c = (application as BistApp).container
            while (isActive) {
                val s = c.settings.current()
                if (!s.foregroundWatch || s.rules.calendar.phase(System.currentTimeMillis()) == SessionPhase.CLOSED) break
                runCatching { c.trading.runCycle() }
                delay(60_000L)
            }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onTimeout(startId: Int) { stopSelf() }

    companion object {
        const val NOTIF_ID = 77
        const val ACTION_STOP = "stop"

        /** Starts the watcher only while the market is open; must be called from the foreground. */
        fun startIfInSession(context: Context, settings: AppSettings) {
            if (!settings.foregroundWatch) return
            if (settings.rules.calendar.phase(System.currentTimeMillis()) == SessionPhase.CLOSED) return
            try { ContextCompat.startForegroundService(context, Intent(context, SessionWatchService::class.java)) }
            catch (e: Exception) { Log.w("SessionWatch", "start refused: ${e.javaClass.simpleName}") }
        }

        fun stop(context: Context) { context.stopService(Intent(context, SessionWatchService::class.java)) }
    }
}

internal fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
    context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
)

/** Notifications: sound / silent / off, and muting for 1 h / 8 h / indefinitely. */
class AndroidNotifier(private val context: Context) : Notifier {
    init { ensureChannels(context) }

    @SuppressLint("MissingPermission") // checked below
    override fun notify(n: AppNotice, settings: AppSettings) {
        if (settings.notifyMode == NotifyMode.OFF || System.currentTimeMillis() < settings.mutedUntil) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val (title, text) = text(n)
        val channel = when {
            settings.notifyMode == NotifyMode.SILENT -> CH_SILENT
            n is AppNotice.Source -> CH_SOURCE
            n is AppNotice.Signal -> CH_SIGNALS
            else -> CH_ORDERS
        }
        val notif: Notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text.lineSequence().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .setSilent(settings.notifyMode == NotifyMode.SILENT)
            .build()
        NotificationManagerCompat.from(context).notify((System.nanoTime() % Int.MAX_VALUE).toInt(), notif)
    }

    companion object {
        const val CH_SIGNALS = "signals"
        const val CH_SILENT = "signals_silent"
        const val CH_ORDERS = "orders"
        const val CH_SOURCE = "source"
        const val CH_SERVICE = "service"

        /** Plain text for each notice. Never promises profit. */
        fun text(n: AppNotice): Pair<String, String> = when (n) {
            is AppNotice.Signal -> (if (n.buy) "AL sinyali: ${n.symbol}" else "SAT sinyali: ${n.symbol}") to buildString {
                append("${n.strategy} · ${n.price?.let { Fmt.price(it) + " ₺" } ?: ""}")
                if (n.delayed) append(" · gecikmeli veri")
                n.reasons.take(3).forEach { append("\n• ").append(it) }
            }
            is AppNotice.OrderFilled -> "Sanal emir" to n.text
            is AppNotice.DailyTarget -> "Günlük hedefe ulaşıldı" to "Bugünkü net sonuç ${Fmt.percent(n.pct)}. Bot bugün yeni pozisyon açmayacak."
            is AppNotice.DailyLoss -> "Günlük zarar limiti" to "Bugünkü net sonuç ${Fmt.percent(n.pct)}. Bot bugün işlemi durdurdu."
            is AppNotice.Source -> "Veri kaynağı" to n.text
        }

        fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH_SIGNALS, context.getString(R.string.channel_signals), NotificationManager.IMPORTANCE_HIGH))
            nm.createNotificationChannel(NotificationChannel(CH_SILENT, context.getString(R.string.channel_signals_silent), NotificationManager.IMPORTANCE_LOW).apply { setSound(null, null); enableVibration(false) })
            nm.createNotificationChannel(NotificationChannel(CH_ORDERS, context.getString(R.string.channel_orders), NotificationManager.IMPORTANCE_DEFAULT))
            nm.createNotificationChannel(NotificationChannel(CH_SOURCE, context.getString(R.string.channel_source), NotificationManager.IMPORTANCE_DEFAULT))
            nm.createNotificationChannel(NotificationChannel(CH_SERVICE, context.getString(R.string.channel_service), NotificationManager.IMPORTANCE_LOW))
        }
    }
}
