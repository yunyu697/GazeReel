package com.gazereel.vr.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import com.gazereel.vr.R
import com.gazereel.vr.data.RunLog

/**
 * 2.4.0：安装结果的回调。
 *
 * 声明在 Manifest 里而不是动态注册：提交安装之后本进程随时可能被杀，
 * 动态注册的接收器会跟着一起没，回调就永远收不到——
 * 用户看到的现象是“点了安装，什么都没发生”。
 */
class UpdateStatusReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != UpdateInstaller.ACTION_STATUS) return
        val session = intent.getIntExtra(UpdateInstaller.EXTRA_SESSION, -1)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                RunLog.append(context, "update", "等待系统确认安装 session=$session")
                val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirm != null) {
                    // 这个 Intent 是系统安装器给的，必须原样拉起来，不能自己拼一个。
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(confirm) }.onFailure { error ->
                        RunLog.append(context, "update", "拉起确认页失败 · ${error.javaClass.simpleName}")
                    }
                }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                RunLog.append(context, "update", "安装成功 session=$session")
                // 装成了：待安装记录与那条常驻通知到此为止。
                UpdateSource(context).clearPending()
                UpdateNotify.cancelPending(context)
                UpdateNotify.show(
                    context,
                    context.getString(R.string.update_done_title),
                    context.getString(R.string.update_done_text),
                    UpdateNotify.openApp(context)
                )
            }

            else -> {
                // 用户点「取消」也走这条路径，不能报成故障。
                val aborted = status == PackageInstaller.STATUS_FAILURE_ABORTED
                RunLog.append(context, "update", "安装未完成 status=$status session=$session · $message")
                val saved = UpdateSource(context).pending
                UpdateNotify.show(
                    context,
                    context.getString(
                        if (aborted) R.string.update_abort_title else R.string.update_fail_title
                    ),
                    if (aborted) context.getString(R.string.update_abort_text) else message.ifEmpty { "status=$status" }
                )
                // 2.4.0-alpha3：没装成不等于没事了。包还在盘上，把「待安装」那条通知重新挂出来，
                // 否则用户手上只剩一张一闪而过的提示，包就再也找不回来了。
                if (saved != null) {
                    UpdateNotify.showPending(context, saved.versionName, saved.display)
                }
            }
        }
    }
}
