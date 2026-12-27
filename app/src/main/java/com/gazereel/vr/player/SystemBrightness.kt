package com.gazereel.vr.player

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import kotlin.math.roundToInt

/**
 * 屏幕亮度（系统值 0–255 折算成 0–100）+ 退出 VR 后把自动亮度重新触发一次。
 *
 * **读数只读不写**：VR 内改的是本 App 窗口的 `window.screenBrightness`，退出即撤掉，
 * 从不去写 `SCREEN_BRIGHTNESS` 这个系统种子值 —— 那会让「App 用完，手机亮度被改坏了」。
 *
 * 唯一一处写系统设置是 [handoffAutoMode]，而且只写「亮度模式」这一个开关、只写回
 * 用户本来就选的那个值，见那个函数的注释。
 *
 * 2.10.5：手机设置页的「App 亮度 / 跟随系统亮度」两个控件删掉了，VR 内亮度在
 * `VrSettings.vrBrightness` 里独立存。
 *
 * 3.0.3：交接从「写完就宣告成功」改成「写 + 读回 + 等面板换值」。真机上用户已经授权
 * 了 `WRITE_SETTINGS`，退出 VR 后亮度仍然停在 VR 那档 —— 旧实现只要两次 `putInt` 返回
 * 就写日志「已重新触发」，而 `AutomaticBrightnessController` 在两写间隔过短时会把它们
 * 合成一次空操作，OEM 侧又是异步采样，于是面板一个像素都没变、日志却是成功的。
 * 现在 [Handoff] 里每个字段都是读回来的：`beforeRaw` / `afterRaw` / `waitedMs` / `landed`。
 */
class SystemBrightness(private val context: Context) {

    /**
     * 一次亮度交接的真实结果。
     *
     * `landed = false` 不等于失败：环境光在一秒多内没变化时，自动亮度重算出来的值可能
     * 恰好等于切换前那个值。调用方要把读数照实写进日志，别自己解释成「成功」或「失败」。
     *
     * `modeAfter` 是第二写之后回读的亮度模式：只有它仍是 `AUTOMATIC` 才说明这次 toggle
     * 被系统接受了。`landed = false` 而 `modeAfter = AUTOMATIC` 是「模式已切回自动、只是
     * 这一秒钟环境光没变」；`modeAfter ≠ AUTOMATIC` 才是「写入被 ROM 吞了」。
     */
    data class Handoff(
        val wrote: Boolean,
        val beforeRaw: Int,
        val afterRaw: Int,
        val modeAfter: Int,
        val waitedMs: Long,
        val landed: Boolean,
        val reason: String,
    ) {
        /** 第二写之后系统仍处于自动亮度模式（toggle 被接受的最低证据）。 */
        val autoHeld: Boolean get() = modeAfter == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
    }

    /** 系统是否开着「自动调节亮度」。 */
    fun isAutoMode(): Boolean = currentMode() == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC

    /** 面板亮度的原始读数（0–255）；读不到返回 -1，调用方不要当成 0。 */
    fun raw(): Int = runCatching {
        Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
    }.getOrDefault(-1)

    /** 当前屏幕亮度 0–100；读不到返回 -1，调用方保持原值，不要当成 0。 */
    fun percent(): Int {
        val raw = raw()
        if (raw < 0) return -1
        return (raw * 100f / 255f).roundToInt().coerceIn(0, 100)
    }

    /** 有没有 `WRITE_SETTINGS`（特殊权限，要在系统页面手动开）。 */
    fun canWrite(): Boolean = runCatching { Settings.System.canWrite(context) }.getOrDefault(false)

    /**
     * 退出 VR 后把「自动亮度」重新触发一次，并**等到面板真的换值**才返回。
     *
     * **为什么撤掉窗口覆盖还不够**：`window.screenBrightness = BRIGHTNESS_OVERRIDE_NONE`
     * 只是让窗口不再压亮度，系统随即回到 `SCREEN_BRIGHTNESS` 这个**种子值**；而自动亮度
     * （`AutomaticBrightnessController`）只在**采样到来时**才重算面板亮度。
     *
     * **为什么不能只看 putInt 的返回值**：设置项的两次写要走 SettingProvider，中间还有
     * 观察者去抖；间隔太短会被合并成一次空操作，看起来写成功、实际没人重采样。所以：
     *   1. 两写之间隔 [TOGGLE_GAP_MS]（800ms，接近人去系统设置里拨一下开关的节奏；
     *      90ms / 300ms 都被真机吞过）；
     *   2. 第二写之后先**回读亮度模式**（[Handoff.autoHeld]），再按 [POLL_MS] 轮询
     *      `SCREEN_BRIGHTNESS`，最多 [timeoutMs]，读到与切换前不同的值即 `landed`；
     *   3. 超时就把最后一次读数如实带回去，由调用方写日志——不静默假装成功。
     *
     * **只在用户本来就选着自动亮度时做**：他若自己关掉了自动亮度，我们没有任何理由
     * 替他打开（`reason = "系统自动亮度未开"`）。没有 `WRITE_SETTINGS` 同样如实返回。
     *
     * 会阻塞 [TOGGLE_GAP_MS] + 最长 [timeoutMs]，只在后台线程调用。
     */
    fun handoffAutoMode(timeoutMs: Long = LAND_TIMEOUT_MS): Handoff {
        val before = raw()
        val mode = currentMode()
        if (!canWrite()) {
            return Handoff(false, before, before, mode, 0, false, "未授权修改系统设置")
        }
        if (!isAutoMode()) {
            return Handoff(false, before, before, mode, 0, false, "系统自动亮度未开")
        }
        if (!putMode(Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)) {
            return Handoff(false, before, raw(), currentMode(), 0, false, "写手动模式被拒")
        }
        runCatching { Thread.sleep(TOGGLE_GAP_MS) }
        if (!putMode(Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC)) {
            return Handoff(false, before, raw(), currentMode(),
                TOGGLE_GAP_MS, false, "写自动模式被拒")
        }
        val modeAfter = currentMode()
        val t0 = SystemClock.elapsedRealtime()
        var last = before
        var landed = false
        while (SystemClock.elapsedRealtime() - t0 < timeoutMs) {
            runCatching { Thread.sleep(POLL_MS) }
            last = raw()
            if (last >= 0 && last != before) {
                landed = true
                break
            }
        }
        return Handoff(true, before, last, modeAfter,
            SystemClock.elapsedRealtime() - t0, landed, "")
    }

    private fun currentMode(): Int = runCatching {
        Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE)
    }.getOrDefault(Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)

    private fun putMode(mode: Int): Boolean = runCatching {
        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, mode)
        true
    }.getOrDefault(false)

    companion object {
        /**
         * 两写之间的间隔。
         *
         * 90ms（2.10.5）与 300ms（3.0.3 初版）都曾被真机吞掉 —— 用户在系统设置里手动
         * 「关一下再开」就有效，人工操作间隔在秒级。这里取 800ms：足够跨过设置的去抖与
         * DisplayPowerController 的一轮轮询，又不至于让遮挡久到能被看见。
         */
        const val TOGGLE_GAP_MS = 800L

        /**
         * 等面板换值的上限。
         *
         * 3.0.3 从 1200 提到 2000：`AutomaticBrightnessController` 的亮度平滑本身就占
         * 一到两秒，1200ms 常常落在平滑的中段，读到的还是旧值。超过这个时长仍没动，
         * 才是「这台 ROM 不认这次 toggle」（由 [Handoff.autoHeld] 与读数一起判读）。
         */
        const val LAND_TIMEOUT_MS = 2000L

        /** 轮询粒度：60ms 约合 3–4 帧，够判「变没变」，又不会把后台线程 CPU 吃满。 */
        const val POLL_MS = 60L
    }
}
