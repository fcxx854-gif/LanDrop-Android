package com.landrop.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

class ShareServerService : Service() {
    inner class LocalBinder : Binder() {
        fun getService(): ShareServerService = this@ShareServerService
    }

    private val binder = LocalBinder()
    private val logs = ArrayList<String>()
    private var logListener: ((String) -> Unit)? = null

    lateinit var server: LanHttpServer
        private set

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        server = LanHttpServer(applicationContext) { msg ->
            synchronized(logs) {
                logs.add(0, msg)
                if (logs.size > 50) logs.removeAt(logs.size - 1)
            }
            logListener?.invoke(msg)
        }
    }

    fun setLogListener(listener: ((String) -> Unit)?) {
        logListener = listener
    }

    fun startSharing(uri: Uri, directOpen: Boolean): String {
        server.sharedUri = uri
        server.directOpenMode = directOpen
        if (!server.isRunning) {
            val port = NetworkUtils.findAvailablePort(8765)
            server.start(port)
        }
        val ip = NetworkUtils.getLocalWifiIp()
        val url = "http://$ip:${server.port}"

        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("LanDrop يعمل على الشبكة")
            .setContentText(url)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            .build()
        startForeground(101, notif)
        return url
    }

    fun stopSharing() {
        server.stop()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        server.stop()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "LanDrop Server",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    companion object {
        private const val CHANNEL_ID = "landrop_share"
    }
}
