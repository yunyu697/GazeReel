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

    /** 2.4.0-alpha3：「有包待安装」这条单独一个 id，装成才撤。 */
    private const val PENDING_ID = 2003

    fun show(context: Context, title: String, text: String, tap: Intent? = null) {
        val builder = builder(context, title, text)
            .setAutoCancel(true)
        if (tap != null) builder.setContentIntent(tapFor(context, NOTIFICATION_ID, tap))
        // 通知权限可能被拒（V2.46 起只在戴镜前问一次，用户有权说不），
        // 拒了就是拒了，更新流程本身不能因此失败。
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, builder.build()) }
    }

    /**
     * 2.4.0-alpha3：包已下好、还没装成时的一条**常驻**通知。
     *
     * 为什么它必须存在：应用内更新只在下载完成那一刻弹一次系统确认框。
     * 用户点了「取消」、或者中途接了个电话，之后再想装，就得重新走一遍检查——
     * 而这条通知和设置页那一行，是「装不上那一刻」之后唯一还指得回去的路。
     * 装成（`MY_PACKAGE_REPLACED`）或换了新版本才撤掉，划不掉也丢不了。
     */
    fun showPending(context: Context, versionName: String, display: String?) {
        val text = if (display.isNullOrEmpty()) {
            context.getString(R.string.update_pending_text, versionName)
        } else {
            context.getString(R.string.update_pending_text_saved, versionName, display)
        }
        val builder = builder(context, context.getString(R.string.update_pending_title), text)
            .setOngoing(true)
            .setAutoCancel(false)
        builder.setContentIntent(tapFor(context, PENDING_ID, openForInstall(context)))
        runCatching { NotificationManagerCompat.from(context).notify(PENDING_ID, builder.build()) }
    }

    fun cancelPending(context: Context) {
        runCatching { NotificationManagerCompat.from(context).cancel(PENDING_ID) }
    }

    private fun builder(context: Context, title: String, text: String): NotificationCompat.Builder {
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
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
    }

    private fun tapFor(context: Context, id: Int, tap: Intent): PendingIntent {
        tap.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(
            context,
            id,
            tap,
            PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_IMMUTABLE else 0)
        )
    }

    fun openApp(context: Context): Intent =
        Intent(context, SetupActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(SetupActivity.EXTRA_UPDATED, true)

    /**
     * 点「待安装」通知：回到设置页，**并立刻把安装重新提交一次**。
     *
     * 只能回应用再弹系统确认框，不能从通知直接拉起安装器——
     * 后台启动界面受限，而点通知属于用户主动操作，这一步是合法的。
     */
    fun openForInstall(context: Context): Intent =
        Intent(context, SetupActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(SetupActivity.EXTRA_INSTALL_NOW, true)
}
