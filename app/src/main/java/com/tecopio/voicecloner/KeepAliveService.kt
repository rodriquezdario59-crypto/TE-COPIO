package com.tecopio.voicecloner

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class KeepAliveService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private val handler = Handler(Looper.getMainLooper())
    private val intervalMs = 10 * 60 * 1000L // Cada 10 minutos

    private val pingRunnable = object : Runnable {
        override fun run() {
            pingServers()
            handler.postDelayed(this, intervalMs)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val notification = buildNotification()
        startForeground(101, notification)

        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TeCopio::KeepAliveWakeLock")
        wakeLock?.acquire()

        handler.post(pingRunnable)
    }

    private fun pingServers() {
        thread {
            try {
                val prefs = getSharedPreferences("tecopio_prefs", Context.MODE_PRIVATE)
                val hfUrl = prefs.getString("hf_url", "https://hf.space")?.trim()
                val gradioUrl = prefs.getString("gradio_url", "")?.trim()

                listOfNotNull(hfUrl, gradioUrl)
                    .filter { it.startsWith("http") }
                    .distinct()
                    .forEach { targetUrl ->
                        try {
                            val url = URL(targetUrl)
                            val conn = url.openConnection() as HttpURLConnection
                            conn.requestMethod = "GET"
                            conn.connectTimeout = 15000
                            conn.readTimeout = 15000
                            conn.responseCode
                            conn.disconnect()
                        } catch (_: Exception) {
                        }
                    }
            } catch (_: Exception) {
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "tecopio_keep_alive",
                "Servicio Activo TE-COPIO",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, "tecopio_keep_alive")
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("TE-COPIO activo")
            .setContentText("Manteniendo conexión y servidor listos")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(pingRunnable)
        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
