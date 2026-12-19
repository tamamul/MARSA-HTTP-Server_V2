package com.marsa.httpserver

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.marsa.httpserver.server.FileServer
import com.marsa.httpserver.server.SafStore
import io.ktor.server.engine.ApplicationEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.net.ServerSocket

object ServerState {
    val running = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
}

class ServerService : Service() {

    companion object {
        const val ACTION_STOP = "com.marsa.httpserver.STOP"
        private const val CHANNEL = "marsa_server"
        private const val NOTIF_ID = 1
    }

    @Volatile private var engine: ApplicationEngine? = null
    @Volatile private var starting = false
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            scope.launch {
                stopServer()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return START_NOT_STICKY
        }
        goForeground()
        startServer()
        return START_NOT_STICKY
    }

    private fun goForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "MARSA HTTP Server", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ServerService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val ip = NetUtil.localIp()
        val text = if (ip != null) "Aktif di http://$ip:${Prefs(this).port}" else "Server berjalan"
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("MARSA HTTP Server")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "STOP", stop)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

private fun startServer() {
    if (engine != null || starting) return

    starting = true
    val prefs = Prefs(this)
    val tree = prefs.treeUri

    if (tree == null) {
        ServerState.error.value = "Pilih folder yang dibagikan dulu"
        starting = false
        stopSelf()
        return
    }

    scope.launch {
        try {
            val port = prefs.port

            // Cek apakah port tersedia
            ServerSocket(port).close()

            val store = SafStore(
                applicationContext,
                Uri.parse(tree)
            )

            engine = FileServer(
                applicationContext,
                store,
                prefs.pin,
                prefs.ytKey
            ).start(port)

            acquireLocks()

            ServerState.error.value = null
            ServerState.running.value = true

        } catch (e: Throwable) {
            ServerState.error.value =
                "Gagal start: " + (e.message ?: e.javaClass.simpleName)

            ServerState.running.value = false
            stopSelf()

        } finally {
            starting = false
        }
    }
}

    private fun stopServer() {
        val e = engine
        engine = null
        try {
            e?.stop(300, 1000)
        } catch (ex: Throwable) {
        }
        releaseLocks()
        ServerState.running.value = false
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "marsa:server").apply {
            setReferenceCounted(false)
            acquire()
        }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifi = wm.createWifiLock(mode, "marsa:wifi").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseLocks() {
        try {
            wake?.let { if (it.isHeld) it.release() }
            wifi?.let { if (it.isHeld) it.release() }
        } catch (e: Throwable) {
        }
        wake = null
        wifi = null
    }

    override fun onDestroy() {
        stopServer()
        super.onDestroy()
    }
}
