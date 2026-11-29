package com.yokatta.remote.hid

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.yokatta.remote.MainActivity
import com.yokatta.remote.R

class HidForegroundService : Service(), BluetoothHidManager.Listener {

    companion object {
        private const val CHANNEL_ID = "yokatta_hid_service_channel"
        private const val NOTIFICATION_ID = 1001
    }

    inner class LocalBinder : Binder() {
        fun getService(): HidForegroundService = this@HidForegroundService
    }

    private val binder = LocalBinder()
    lateinit var hidManager: BluetoothHidManager
        private set

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        hidManager = BluetoothHidManager(applicationContext)
        hidManager.addListener(this)
        startForegroundCompat("藍牙 HID 服務待命中")
        hidManager.initialize()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!hidManager.isServiceReady()) {
            hidManager.initialize()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        hidManager.removeListener(this)
        hidManager.cleanup()
        super.onDestroy()
    }

    override fun onConnectionStateChanged(state: HidConnectionState) {
        val text = when (state) {
            is HidConnectionState.Connected -> "已連線：${state.deviceName}（背景維持中）"
            is HidConnectionState.AutoReconnecting -> "自動重連中：${state.deviceName}..."
            is HidConnectionState.Connecting -> "連線中：${state.deviceName}..."
            is HidConnectionState.Standby -> "待命中（點擊開啟遙控器）"
            is HidConnectionState.Uninitialized -> "正在初始化藍牙 HID..."
        }
        updateNotification(text)
    }

    override fun onServiceReady() {
        // 服務端就緒回呼由 BluetoothHidManager 內部自動處理重連
    }

    private fun startForegroundCompat(contentText: String) {
        val notification = buildNotification(contentText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(contentText: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(contentText))
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("YokattaRemote 好咖機遙控器")
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_remote_notification)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "好咖機藍牙連線維持服務",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "維持手機與好咖機的藍牙 HID 連線，切換 App 時不斷線"
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(channel)
    }
}
