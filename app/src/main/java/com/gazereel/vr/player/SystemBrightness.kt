package com.gazereel.vr.player

import android.content.Context
import android.provider.Settings
import kotlin.math.roundToInt

/**
 * 屏幕亮度 = 系统值（0–255）折算成 0–100，只有这一份真相。
 *
 * 2.8.8：设置页的「亮度」原来只读 app 自己存的那一格，用户把系统滑到一半再进来，
 * 界面还停在旧值上（常见的就是「显示 0，屏幕并不黑」）。现在打开这一页先问系统，
 * 系统读不到（-1，例如自动亮度且 provider 缺席）才保持 app 里的值。
 *
 * 只读不写：写 `Settings.System.SCREEN_BRIGHTNESS` 要 WRITE_SETTINGS 权限，
 * 为一个播放器的亮度条去要那颗权限不划算；改亮度改的是本 App 窗口的
 * `window.screenBrightness`，退出即恢复系统值，这也是播放器的通行做法。
 */
class SystemBrightness(private val context: Context) {

    /** 当前屏幕亮度 0–100；读不到返回 -1，调用方保持原值，不要当成 0。 */
    fun percent(): Int {
        val raw = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        }.getOrDefault(-1)
        if (raw < 0) return -1
        return (raw * 100f / 255f).roundToInt().coerceIn(0, 100)
    }
}
