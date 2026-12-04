package com.gazereel.vr.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings

/**
 * 2.5.0-alpha8：「所有文件访问」这一个权限的判断与申请入口。
 *
 * 为什么播放器要它：外挂字幕（.srt / .vtt）和 poster.jpg 都属于**非媒体文件**。
 * Android 11 起的分区存储下，只拿 READ_MEDIA_VIDEO 的 App 在 MediaStore 里
 * 完全看不见它们（文件表查询直接返回空行），于是「片子旁边放着同名字幕」
 * 这件最普通的事在手机上做不成。
 *
 * 只做两件事：判断有没有、给出跳系统设置的那条 Intent。不做「首启弹窗硬要权限」——
 * 没这个权限时播放本身照旧，只是字幕读不到，入口放在用户真的需要它的地方
 * （控制台「字幕轨」里），避免一进来就被拦一次授权。
 */
object MediaAccess {

    /** API 30 以下没有这个概念，一律当作「有」。静态判断，不需要 Context。 */
    fun hasAllFiles(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

    /** 带 Context 的重载只是为了让调用处读起来像「这个应用有没有」，实现完全一致。 */
    @Suppress("UNUSED_PARAMETER")
    fun hasAllFiles(context: Context): Boolean = hasAllFiles()

    /**
     * 系统的「所有文件访问」授权页。
     *
     * 优先精确到本应用那一页（ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION）；
     * 个别 ROM 没有这个 Activity，退回权限列表页，否则用户会看到「设置已停止」。
     */
    fun requestIntent(context: Context): Intent {
        val app = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:${context.packageName}")
        )
        val list = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        return if (context.packageManager.resolveActivity(app, 0) != null) app else list
    }
}
