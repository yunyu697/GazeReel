package com.gazereel.vr.player

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.gazereel.vr.R
import com.gazereel.vr.data.RunLog

/**
 * PRD NET-06 / 6.6：前台服务持有 WifiLock 与 PARTIAL_WAKE_LOCK，
 * 保证锁屏与弱网下长时间串流不被系统回收。
 */
class PlaybackService : Service() {

    companion object {
        const val CHANNEL_ID = "vr_playback"
        const val NOTIFICATION_ID = 1001
    }

    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        // alpha7：这一段是「5 秒硬窗」里的内容。
        //
        // `startForegroundService()` 之后系统只给 5 秒，超时就以
        // `ForegroundServiceDidNotStartInTimeException` 把整个进程杀掉 ——
        // 用户看到的是「点开视频又回到桌面」，日志里只有一句 CRASH。
        // 所以这里不能有任何一步能把异常抛出去：渠道被系统限制、通知被禁、
        // 图标资源不合规，都只记日志，继续往下走到 startForeground。
        val started = runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notification_channel),
                    NotificationManager.IMPORTANCE_LOW
                )
            )
            val notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.notification_text))
                .setOngoing(true)
                .build()
            startForeground(NOTIFICATION_ID, notification)
        }
        if (started.isFailure) {
            val cause = started.exceptionOrNull()
            RunLog.append(
                this, "svc",
                "startForeground 失败 ${cause?.javaClass?.simpleName}: ${cause?.message?.take(120)}"
            )
            // 起不了前台服务就别硬撑：自己收掉这次启动。
            // 留着一个「已 startForegroundService 但永远不 startForeground」的记录，
            // 系统 5 秒后照样会把进程带走，而且报的还是同一个与真因无关的异常。
            stopSelf()
            return
        }

        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION")
        wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "cardboardvr:stream")
            .also { it.acquire() }
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cardboardvr:playback")
            .also { it.acquire(60 * 60 * 1000L) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        if (wifiLock?.isHeld == true) wifiLock?.release()
        if (wakeLock?.isHeld == true) wakeLock?.release()
        wifiLock = null
        wakeLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
