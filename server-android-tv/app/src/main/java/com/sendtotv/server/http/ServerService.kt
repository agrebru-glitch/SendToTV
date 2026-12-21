package com.sendtotv.server.http

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import com.sendtotv.server.App
import com.sendtotv.server.Prefs
import com.sendtotv.server.MainActivity
import com.sendtotv.server.R
import com.sendtotv.server.SandboxStore

/**
 * Фоновый сервис: держит HTTP-сервер и автопоиск активными,
 * пока приложение открыто.
 */
class ServerService : Service() {

    private var httpServer: TvHttpServer? = null
    private var discovery: DiscoveryResponder? = null

    override fun onBind(intent: Intent?): IBinder? = null

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var advertised: String? = null
    private val healthCheck = object : Runnable {
        override fun run() {
            if (active !== this@ServerService) return
            startServers()
            val ip = DiscoveryResponder.localIpAddress()
            if (ip != advertised) startForegroundWithNotification()
            handler.postDelayed(this, 10_000L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        active = this
        stopping = false
        backgroundRequested = Prefs.runInBackground
        notificationLanguage = Prefs.languageCode
        startForegroundWithNotification()
        handler.removeCallbacks(healthCheck)
        healthCheck.run()
        if (!App.isVisible) onHidden()
        return if (Prefs.runInBackground) START_STICKY else START_NOT_STICKY
    }

    private fun startServers() {
        if (httpServer?.isAlive != true) {
            httpServer?.stop()
            val store = SandboxStore.get(applicationContext)
            val server = TvHttpServer(applicationContext, store, HTTP_PORT)
            try {
                // второй аргумент — потоки-демоны NanoHTTPD
                server.start(SOCKET_TIMEOUT_MS, true)
                httpServer = server
                lastError = null
            } catch (e: Exception) {
                runCatching { server.stop() }
                android.util.Log.w("SendToTV", "HTTP start failed, will retry", e)
                httpServer = null
                lastError = e.message ?: e.javaClass.simpleName
            }
            isRunning = httpServer != null
        }
        if (isRunning) {
            val responder = discovery ?: DiscoveryResponder(HTTP_PORT).also { discovery = it }
            responder.start()
        } else {
            discovery?.stop()
            discovery = null
        }
    }

    private fun startForegroundWithNotification() {
        val localized = Prefs.localized(this)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                localized.getString(R.string.channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
        }
        advertised = DiscoveryResponder.localIpAddress()
        val ip = advertised ?: "—"
        val address = "http://$ip:$HTTP_PORT"
        val pi = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val builder: Notification.Builder =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                Notification.Builder(this, CHANNEL_ID)
            else
                Notification.Builder(this)
        val notification = builder
            .setSmallIcon(R.drawable.ic_stat_tv)
            .setContentTitle(localized.getString(R.string.app_name))
            .setContentText(localized.getString(R.string.notification_text, address))
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
        startForeground(NOTIFICATION_ID, notification)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (active === this) active = null
        try { httpServer?.stop() } catch (e: Exception) { }
        httpServer = null
        isRunning = false
        discovery?.stop()
        discovery = null
        super.onDestroy()
    }

    companion object {
        const val HTTP_PORT = 8570
        private const val CHANNEL_ID = "sendtotv_server"
        private const val NOTIFICATION_ID = 42
        // Таймаут чтения сокета: при медленном Wi-Fi 5 с обрывали загрузку больших файлов.
        private const val SOCKET_TIMEOUT_MS = 60_000

        @Volatile var isRunning = false
            private set
        @Volatile var lastError: String? = null
            private set

        private var active: ServerService? = null
        private var backgroundRequested = false
        private var notificationLanguage = ""
        private var stopping = false
        private val stopIfHidden = object : Runnable {
            override fun run() {
                if (App.isVisible || Prefs.runInBackground) return
                val service = active ?: return
                // Give an in-flight response time to reach the sender.
                if (service.httpServer?.receiving == true) {
                    App.main.postDelayed(this, 2000L)
                } else {
                    stopping = true
                    service.stopSelf()
                }
            }
        }

        fun onHidden() {
            App.main.removeCallbacks(stopIfHidden)
            if (!Prefs.runInBackground) App.main.postDelayed(stopIfHidden, 3000L)
        }

        fun onVisible(context: Context) {
            App.main.removeCallbacks(stopIfHidden)
            if (active != null && !stopping && isRunning &&
                backgroundRequested == Prefs.runInBackground && notificationLanguage == Prefs.languageCode) return
            val intent = Intent(context, ServerService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
