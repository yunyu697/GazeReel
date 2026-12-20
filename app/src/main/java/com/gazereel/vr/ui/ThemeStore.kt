package com.gazereel.vr.ui

import android.content.Context
import android.content.res.Configuration
import android.util.TypedValue
import com.gazereel.vr.R

/**
 * V2.5 手机端主题。
 *
 * 主题只换颜色令牌（res/values/attrs.xml 的 `gr_*`），不改布局结构、字号与间距。
 * 三套主题都是暗场：看片软件的主界面不该在关灯后变成一块白板。
 *
 * 持久化单独放一个 prefs，不塞进 `VrSettings`：主题只影响戴镜前的界面，
 * 与 VR 内的播放参数不是一类东西，混在一起会让「重置播放设置」顺带把主题也重置掉。
 */
object ThemeStore {

    const val VISION = "vision"
    const val CYAN = "cyan"
    const val AMBER = "amber"
    const val INDIGO = "indigo"

    /** 顺序即循环切换的顺序：中性在最前，因为它是默认。 */
    val ids: List<String> = listOf(VISION, CYAN, AMBER, INDIGO)

    private const val PREFS = "ui_theme"
    private const val KEY = "theme"

    // ── 明暗两档（2.5.1-alpha22）────────────────────────────────────────
    /**
     * 明暗与强调色是**两条独立的轴**：`theme` 管「哪支笔」，`look` 管「写在哪种纸上」。
     *
     * 存同一个 prefs：两者都是「戴镜前就该定好」的显示偏好，不是播放参数；
     * 分开存会让「重置播放设置」有机会只重置一半。
     *
     * 手机端界面目前仍只有一套暗色（四套强调色都是暗场），所以 `look` 现在只由
     * VR 侧读取 —— 这也正是用户定下的「只在 VR 内切、不跟系统走」。
     */
    const val DARK = "dark"
    const val LIGHT = "light"

    /** 循环切换的顺序：夜 → 日。 */
    val looks: List<String> = listOf(DARK, LIGHT)

    private const val KEY_LOOK = "look"

    fun ofLook(context: Context): String {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LOOK, DARK)
        return if (saved in looks) saved!! else DARK
    }

    fun labelOfLook(id: String): String = if (id == LIGHT) "日间" else "夜间"

    fun setLook(context: Context, id: String) {
        val safe = if (id in looks) id else DARK
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_LOOK, safe).apply()
    }
    fun of(context: Context): String {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, VISION)
        return if (saved in ids) saved!! else VISION
    }

    fun labelOf(id: String): String = when (id) {
        // VR 内的分组卡与选择卡只有 4 个字宽，这里给短名（青/琥珀/靛蓝）；
        // 手机设置页的四张强调色卡用 strings 里的全名（品牌青 / 放映琥珀），见 themeLabel()。
        VISION -> "中性"
        AMBER -> "琥珀"
        INDIGO -> "靛蓝"
        else -> "青"
    }

    fun styleOf(id: String): Int = when (id) {
        VISION -> R.style.Theme_GazeReel_Vision
        AMBER -> R.style.Theme_GazeReel_Amber
        INDIGO -> R.style.Theme_GazeReel_Indigo
        else -> R.style.Theme_GazeReel
    }

    // ── 手机端明暗：默认跟随系统，可手动固定 ────────────────────────────
    /**
     * 明暗是三选：跟随系统（默认）/ 浅色 / 深色。
     *
     * 默认跟随系统——系统切深色，界面跟着深；但「跟随」是**默认值**，不是唯一形态：
     * 手动选浅色或深色即固定，不再看系统。所以这里单独存 `phone_look`，
     * 与 VR 内的 `look` 分开：戴着头显时系统怎么切都不该改画面（VR 内只手动切）。
     */
    const val LOOK_SYSTEM = "system"
    val phoneLooks: List<String> = listOf(LOOK_SYSTEM, LIGHT, DARK)
    private const val KEY_PHONE_LOOK = "phone_look"

    fun ofPhoneLook(context: Context): String {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PHONE_LOOK, LOOK_SYSTEM)
        return if (saved in phoneLooks) saved!! else LOOK_SYSTEM
    }

    fun setPhoneLook(context: Context, id: String) {
        val safe = if (id in phoneLooks) id else LOOK_SYSTEM
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_PHONE_LOOK, safe).apply()
    }

    fun labelOfPhoneLook(context: Context): Int = when (ofPhoneLook(context)) {
        LIGHT -> R.string.settings_look_light
        DARK -> R.string.settings_look_dark
        else -> R.string.settings_look_system
    }

    /**
     * 当前这套手机界面是不是浅色。
     *
     * 手动档直接给答案；跟随档看系统 —— 系统没表过态
     * （UI_MODE_NIGHT_UNDEFINED，多数手机第一次开机就是这样）按浅色算：
     * 跟随的语义是「跟系统走」，系统没说要暗，就不该把它当成暗。
     */
    fun isSystemLight(context: Context): Boolean = when (ofPhoneLook(context)) {
        LIGHT -> true
        DARK -> false
        else -> {
            val mode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            mode != Configuration.UI_MODE_NIGHT_YES
        }
    }

    /** 浅色只有一套「纸」，但笔（强调色）仍然分四支——见 themes.xml 的 Light.*。 */
    fun phoneStyleOf(context: Context): Int =
        if (isSystemLight(context)) lightStyleOf(context) else styleOf(of(context))

    /**
     * 浅底的强调色版本。
     * 中性在浅底不能沿用暗场那支白：白底上的白强调色等于没有强调色，
     * 所以中性有自己的浅底版（深板岩 #101B28），四支在浅底下各自可辨。
     */
    fun lightStyleOf(context: Context): Int = when (of(context)) {
        AMBER -> R.style.Theme_GazeReel_Light_Amber
        INDIGO -> R.style.Theme_GazeReel_Light_Indigo
        CYAN -> R.style.Theme_GazeReel_Light_Cyan
        else -> R.style.Theme_GazeReel_Light_Neutral
    }

    /** 主题卡上的色块：取的是**当前明暗下**真实生效的那支强调色。 */
    fun accentColorOf(context: Context, id: String): Int {
        val light = isSystemLight(context)
        return when (id) {
            VISION -> if (light) 0xFF101B28.toInt() else 0xFFFFFFFF.toInt()
            AMBER -> if (light) 0xFF8A5A00.toInt() else 0xFFFFD570.toInt()
            INDIGO -> if (light) 0xFF3D51C4.toInt() else 0xFF8FA8FF.toInt()
            else -> if (light) 0xFF0E7490.toInt() else 0xFF67E8F9.toInt()
        }
    }

    /** 弹层跟同一套明暗：浅色卡上套暗色 Material 弹层会浮出几道浅灰分隔线。 */
    fun dialogStyleOf(context: Context): Int =
        if (isSystemLight(context)) R.style.SetupDialog_Light else R.style.SetupDialog

    /**
     * 整页窗口的同一支：与非浮窗版并行，差别只在「窗口要不要按浮窗摆」。
     * 浮窗会在四周留一圈投影，整页内容就压不到底边，屏幕下方露一条灰带。
     */
    fun pageStyleOf(context: Context): Int =
        if (isSystemLight(context)) R.style.SetupDialog_Light_Page else R.style.SetupDialog_Page

    /** 在 `setContentView` 之前调用；返回本次生效的主题 id。 */
    fun apply(context: Context): String {
        val id = of(context)
        context.setTheme(phoneStyleOf(context))
        return id
    }

    fun set(context: Context, id: String) {
        val safe = if (id in ids) id else VISION
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, safe).apply()
    }
}

/**
 * 取当前主题里某个 `gr_*` 令牌的颜色。
 *
 * 布局里已经全部改成 `?attr/gr_*`；Kotlin 里手写颜色的地方（日志页、状态行、
 * 对话框底色）必须走这里，否则换主题后这些地方会留在旧色上。
 */
fun Context.grColor(attr: Int): Int {
    val value = TypedValue()
    if (!theme.resolveAttribute(attr, value, true)) return 0
    return if (value.resourceId != 0) getColor(value.resourceId) else value.data
}
