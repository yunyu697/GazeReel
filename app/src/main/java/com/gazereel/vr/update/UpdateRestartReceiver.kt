package com.gazereel.vr.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.gazereel.vr.R
import com.gazereel.vr.data.RunLog

/**
 * 2.4.0：更新通道的最后一段——「重启」。
 *
 * Android 上没有“装完自己重新启动”的通行做法：安装会替换包、杀掉本进程，
 * 而且后台启动界面从 10 起就被限制。系统给的确定信号是 `MY_PACKAGE_REPLACED`，
 * 它只会送到**新装上的那个包**，所以拿它当“升级完成”的锚点是可靠的。
 *
 * 能直接拉起就拉起（应用还在前台时通常允许），拉不起就退成一张通知——
 * 不管走哪条，用户都能一步回到刚装好的新版，而不是自己翻应用列表。
 */
class UpdateRestartReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull().orEmpty()
        RunLog.append(context, "update", "已被替换为 v${version.ifEmpty { "?" }}")

        // 2.4.0-alpha3：新版已经装上了，待安装记录与那条常驻通知必须一起销账，
        // 否则用户会看到「已更新」和「待安装」两条通知互相打脸。
        UpdateSource(context).clearPending()
        UpdateNotify.cancelPending(context)

        UpdateNotify.show(
            context,
            context.getString(R.string.update_done_title),
            context.getString(R.string.update_done_text_version, version.ifEmpty { "?" }),
            UpdateNotify.openApp(context)
        )
        runCatching { context.startActivity(UpdateNotify.openApp(context)) }
    }
}
