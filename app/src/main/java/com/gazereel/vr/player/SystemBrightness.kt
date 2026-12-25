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

    /**
     * 系统是否开着「自动调节亮度」。
     *
     * 2.9.1：这个开关决定 [percent] 那一条读数能不能当「此刻亮度」用 —— 自动模式下
     * `SCREEN_BRIGHTNESS` 只是用户上次手动留下的种子值，面板实际亮度由系统按环境光算，
     * 两者经常差一大截（暗室里种子 255、面板只有 40）。把它当真相并写给窗口，
     * 就是「打开设置突然变亮、而且再也不跟着环境光走」。
     */
    fun isAutoMode(): Boolean = runCatching {
        Settings.System.getInt(
            context.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS_MODE
        ) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
    }.getOrDefault(false)

    /**
     * 当前屏幕亮度 0–100；读不到返回 -1，调用方保持原值，不要当成 0。
     *
     * **只在手动模式下是真相**：自动模式下它读的是种子值，调用方必须先问 [isAutoMode]。
     */
    fun percent(): Int {
        val raw = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        }.getOrDefault(-1)
        if (raw < 0) return -1
        return (raw * 100f / 255f).roundToInt().coerceIn(0, 100)
    }
}

/**
 * 亮度采纳与接管的两条判据（纯函数，单测钉住）。
 *
 * 一份数字在界面上有两种含义：**读数**（跟着系统走）与**接管**（本 App 钉死窗口亮度）。
 * 自动亮度下这两件事必须分开 —— 采纳种子值、或者打开页面就接管窗口，都会让屏幕瞬间变亮。
 */
object BrightnessPolicy {

    /** 打开设置页时能否拿系统值覆盖 App 里存的那一格。 */
    fun adoptsSystemValue(autoMode: Boolean, systemPercent: Int): Boolean =
        !autoMode && systemPercent in 0..100

    /** 这一页要不要给窗口钉一个固定亮度。 */
    fun overridesWindow(autoMode: Boolean, userAdjusted: Boolean): Boolean =
        !autoMode || userAdjusted

    /** 读数要显示「自动」而不是某个百分数：自动模式且用户没拖过滑块。 */
    fun showsAutoLabel(autoMode: Boolean, userAdjusted: Boolean): Boolean =
        autoMode && !userAdjusted
}
