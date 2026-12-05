package com.gazereel.vr.render

import android.content.ContentResolver
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.provider.Settings
import android.util.Log

/**
 * 真机定档用的调试通道：`adb shell settings put global <key> <value>` 改玻璃的三个
 * 观感变量，画面约 0.7 秒后自己变，不用重装、不用摘盒。
 *
 * 为什么需要它：面板透光率、整面提亮、模糊步长这三项只能在真机 PPD 下由人眼定 ——
 * 模拟器（SwiftShader、x86 软件光栅）上定出来的值换个屏幕就变味。没有这个通道，
 * 每调一格要「改常量 → 编译 1.5 分钟 → 安装 → 戴盒 → 摘盒」，一轮两分钟起；
 * 有了它，戴着头盔让边上的人敲一条命令就行。
 *
 * 四个键：
 * - `gazereel_glass_veil`：面板 veil，8 位十六进制 ARGB，如 `C0202025`
 * - `gazereel_glass_float`：浮层 veil（提示胶囊 / 失败卡 / 拒绝卡），8 位十六进制 ARGB
 * - `gazereel_glass_lift`：整面提亮，8 位十六进制 ARGB，如 `10FFFFFF`
 * - `gazereel_glass_step`：模糊采样步长，取窗口的倍数，0.02～0.60，如 `0.45`
 *
 * 浮层为什么要单独一档：它比面板小得多、又直接压在画面正中，透到背景就等于
 * 「字浮在视频上」，可读性先崩。定稿给 13% 透光（面板是 25%），一半。
 *
 * 读不到 / 写 `null` / 值不合法都当「没设」，回落代码里的定稿常量 —— 所以这个通道
 * 永远不可能把界面带到一个常量表达不了的状态。release 包（非 debuggable）整段失效。
 */
object GlassTune {

    private const val TAG = "GlassTune"
    private const val KEY_VEIL = "gazereel_glass_veil"
    private const val KEY_FLOAT = "gazereel_glass_float"
    private const val KEY_LIFT = "gazereel_glass_lift"
    private const val KEY_STEP = "gazereel_glass_step"

    /** 两次读取的间隔：`Settings.Global` 读是 binder 调用，不能在每帧里来。 */
    private const val POLL_MS = 700L

    /** 面板 veil 覆盖。null = 用 [VrTheme.PANEL_VEIL]。 */
    var veil: Int? = null
        private set

    /** 浮层 veil 覆盖（0..255，只覆盖不透明度）。null = 用 [VrTheme.PILL_VEIL] / [VrTheme.CARD_VEIL]。 */
    var floatAlpha: Int? = null
        private set

    /** 整面提亮覆盖。null = 用 [VisionShape] 里的 LIFT。 */
    var lift: Int? = null
        private set

    /** 模糊步长覆盖（采样窗口的倍数）。null = 用 0.45。 */
    var step: Float? = null
        private set

    private var app: Context? = null
    private var lastAt = 0L

    fun bind(context: Context) {
        // AGP 8 默认不生成 BuildConfig，直接用 debuggable 判断：debug 包有、release 包没有。
        if ((context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) == 0) return
        val c = context.applicationContext
        app = c
        lastAt = 0L
        apply(read(c.contentResolver))
    }

    /** GL 线程每帧调一次，内部按 [POLL_MS] 节流。 */
    fun maybeRefresh() {
        val c = app ?: return
        val now = SystemClock.uptimeMillis()
        if (now - lastAt < POLL_MS) return
        lastAt = now
        apply(read(c.contentResolver))
    }

    private class Values(val veil: Int?, val float: Int?, val lift: Int?, val step: Float?)

    private fun read(r: ContentResolver) = Values(
        readHex(r, KEY_VEIL),
        readAlpha(r, KEY_FLOAT),
        readHex(r, KEY_LIFT),
        readStep(r, KEY_STEP)
    )

    private fun apply(v: Values) {
        // 只在真的变了时打日志，否则每 0.7 秒一行会把 logcat 刷满。
        if (v.veil != veil) Log.i(TAG, "veil=${hex(v.veil)}")
        if (v.float != floatAlpha) Log.i(TAG, "float=${v.float ?: "默认"}")
        if (v.lift != lift) Log.i(TAG, "lift=${hex(v.lift)}")
        if (v.step != step) Log.i(TAG, "step=${v.step ?: "默认 0.45"}")
        veil = v.veil
        floatAlpha = v.float
        lift = v.lift
        step = v.step
    }

    private fun hex(v: Int?) = v?.let { "0x" + Integer.toHexString(it).uppercase() } ?: "默认"

    private fun readHex(r: ContentResolver, key: String): Int? {
        val raw = Settings.Global.getString(r, key)?.trim().orEmpty()
        if (raw.isEmpty() || raw.equals("null", true)) return null
        val body = raw.removePrefix("0x").removePrefix("0X")
        // 先转 Long 再截断：0xF5161A20 这类大于 Int.MAX_VALUE 的值直接 toInt(16) 会抛。
        return body.toLongOrNull(16)?.toInt()
    }

    private fun readStep(r: ContentResolver, key: String): Float? {
        val raw = Settings.Global.getString(r, key)?.trim().orEmpty()
        if (raw.isEmpty() || raw.equals("null", true)) return null
        // 上界 0.60：再大就采样到窗口外面去了，5 点核会取到相邻眼的像素。
        return raw.toFloatOrNull()?.takeIf { it in 0.02f..0.60f }
    }

    /**
     * 浮层只调不透明度，不调颜色：三处浮层的色调本来就不同（胶囊偏冷、卡片偏暖，
     * 卡片还带暖色环境光），整体覆盖 ARGB 会把「冷/暖」一起抹平。
     */
    private fun readAlpha(r: ContentResolver, key: String): Int? {
        val raw = Settings.Global.getString(r, key)?.trim().orEmpty()
        if (raw.isEmpty() || raw.equals("null", true)) return null
        val body = raw.removePrefix("0x").removePrefix("0X")
        // 只认 1～2 位十六进制；写成 8 位 ARGB 会被判非法回落，避免两种口径混用。
        if (body.length > 2) return null
        return body.toIntOrNull(16)?.takeIf { it in 1..255 }
    }
}
