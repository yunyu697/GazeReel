package com.gazereel.vr.player

import android.content.Context
import android.provider.Settings
import kotlin.math.roundToInt

/**
 * 屏幕亮度（系统值 0–255 折算成 0–100）+ 退出 VR 后把自动亮度重新触发一次。
 *
 * **读数只读不写**：VR 内改的是本 App 窗口的 `window.screenBrightness`，退出即撤掉，
 * 从不去写 `SCREEN_BRIGHTNESS` 这个系统种子值 —— 那会让「App 用完，手机亮度被改坏了」。
 *
 * 唯一一处写系统设置是 [restoreAutoMode]，而且只写「亮度模式」这一个开关、只写回
 * 用户本来就选的那个值，见那个函数的注释。
 *
 * 2.10.5：手机设置页的「App 亮度 / 跟随系统亮度」两个控件删掉了。它们管的是设置对话框
 * 自己的窗口（一个几秒钟就关掉的页面），而用户真正在意的是 VR 内亮度 —— 那一档在
 * `VrSettings.vrBrightness` 里独立存。两套控件放在同一页，只会让人以为「把手机页调到
 * 100，VR 里就亮了」，实际毫无关系。随之删掉了只服务于那套控件的 `BrightnessPolicy`
 * （三条判据全无调用者），判据改成「这些控件与那条策略都不许回来」。
 */
class SystemBrightness(private val context: Context) {

    /** 系统是否开着「自动调节亮度」。 */
    fun isAutoMode(): Boolean = currentMode() == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC

    /** 当前屏幕亮度 0–100；读不到返回 -1，调用方保持原值，不要当成 0。 */
    fun percent(): Int {
        val raw = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        }.getOrDefault(-1)
        if (raw < 0) return -1
        return (raw * 100f / 255f).roundToInt().coerceIn(0, 100)
    }

    /** 有没有 `WRITE_SETTINGS`（特殊权限，要在系统页面手动开）。 */
    fun canWrite(): Boolean = runCatching { Settings.System.canWrite(context) }.getOrDefault(false)

    /**
     * 退出 VR 后把「自动亮度」重新触发一次；返回 true 表示真的写了两下。
     *
     * **为什么撤掉窗口覆盖还不够**：`window.screenBrightness = BRIGHTNESS_OVERRIDE_NONE` 只是
     * 让窗口不再压亮度，系统随即回到 `SCREEN_BRIGHTNESS` 这个**种子值**；而自动亮度
     * （`AutomaticBrightnessController`）只在**光感回调到来时**才重算面板亮度。手机刚从
     * 纸盒里拿出来、环境光还没跳变的那几十秒，屏幕就停在那里 —— 用户的描述是
     * 「退出 VR 之后还是保持了 VR 设置的亮度，要手动触发自动亮度才会根据环境调节」。
     *
     * 写法：把模式写成「手动」再写回「自动」。两次变化会让设置项观察者各收到一次通知，
     * 自动亮度因此重新跑一遍采样，面板立刻回到环境光对应的值。中间隔 90ms 是必要的 ——
     * 两次同值写入会被合并成一次空操作，观察者根本不会醒。
     *
     * **只在用户本来就选着自动亮度时做**：他若自己关掉了自动亮度，我们没有任何理由
     * 替他打开。没有 `WRITE_SETTINGS` 就如实返回 false，不静默假装成功（调用方写日志）。
     *
     * 会阻塞 90ms，只在后台线程调用（见 `VrActivity.restoreAutoBrightnessAfterVr`）。
     */
    fun restoreAutoMode(): Boolean {
        if (!canWrite()) return false
        if (!isAutoMode()) return false
        val toManual = putMode(Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        if (!toManual) return false
        runCatching { Thread.sleep(90) }
        return putMode(Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC)
    }

    private fun currentMode(): Int = runCatching {
        Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE)
    }.getOrDefault(Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)

    private fun putMode(mode: Int): Boolean = runCatching {
        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, mode)
        true
    }.getOrDefault(false)
}
