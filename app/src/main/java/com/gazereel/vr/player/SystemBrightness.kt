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
     * 自动模式下读的是种子值，未必等于面板此刻亮度；2.9.11 起仍允许它当「接管起点」，
     * 因为起点会立刻被写进本窗口（见 [BrightnessPolicy.adoptsSystemValue]）。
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
 * 亮度的三条判据（纯函数，单测钉住）。
 *
 * 2.9.10 之前这里问的是「系统是不是自动亮度」，答案是推出来的、而且随环境光变；
 * 界面上只有一根滑块，于是「读数」和「接管」永远压在同一根拇指上。现在问的是
 * 用户自己的选择 [VrSettings.followSystemBrightness]：
 * - **跟随**：本 App 不写窗口亮度，读数只写「跟随系统」（自动亮度下那个百分数不是真相）；
 * - **接管**：滑块可拖，拖到哪本 App 窗口就多亮，退出后恢复系统值。
 */
object BrightnessPolicy {

    /**
     * 能否拿系统读数当「App 亮度」的起点。
     *
     * 2.9.11：**自动亮度下也采纳**。用户的取舍是「保留此刻的亮度值」——关掉跟随的那一瞬，
     * 滑块应该停在眼前这块屏幕的亮度上，而不是跳回 app 里存了很久的旧档。
     *
     * 自动模式下这个数只是种子值、未必等于面板此刻亮度，但紧接着会按这一档
     * **立刻落窗口**（用户在关开关的动作里接受了这一次接管），所以「滑块 = 屏幕」
     * 从那一刻起必然成立；读数与实物不一致的窗口只有一帧。
     *
     * 读不到（-1 / 越界）才不采纳，调用方保持原值。
     */
    fun adoptsSystemValue(systemPercent: Int): Boolean = systemPercent in 0..100

    /** 要不要给窗口钉一个固定亮度：只在用户关掉「跟随系统亮度」之后。 */
    fun overridesWindow(followSystem: Boolean): Boolean = !followSystem

    /** 读数写「跟随系统」而不是百分数：跟随时不给一个假数字。 */
    fun showsFollowLabel(followSystem: Boolean): Boolean = followSystem
}
