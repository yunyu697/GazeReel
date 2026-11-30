package com.gazereel.vr.update

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.gazereel.vr.R
import com.gazereel.vr.ui.SetupActivity

/**
 * 2.4.0：更新通道的通知。
 *
 * 为什么更新通道要发通知，而不是装完直接拉起界面：
 * Android 10 起后台启动界面本身就被限制，加上安装那一刻本进程大概率已被系统杀掉，
 * 「装完自动回到 GazeReel」在系统层面就不成立。
 * 能做的是留一张点一下就进来的通知——这也是“重启”一段在 Android 上的真实形态。
 */
object UpdateNotify {

    const val CHANNEL_ID = "vr_update"
    private const val NOTIFICATION_ID = 2002

    fun show(context: Context, title: String, text: String, tap: Intent? = null) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.update_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
        if (tap != null) {
            tap.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            builder.setContentIntent(
                PendingIntent.getActivity(
                    context,
                    NOTIFICATION_ID,
                    tap,
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_IMMUTABLE else 0)
                )
            )
        }
        // 通知权限可能被拒（V2.46 起只在戴镜前问一次，用户有权说不），
        // 拒了就是拒了，更新流程本身不能因此失败。
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, builder.build()) }
    }

    fun openApp(context: Context): Intent =
        Intent(context, SetupActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(SetupActivity.EXTRA_UPDATED, true)
}
