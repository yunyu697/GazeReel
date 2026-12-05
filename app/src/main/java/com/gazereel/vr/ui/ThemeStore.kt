package com.gazereel.vr.ui

import android.content.Context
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

    fun of(context: Context): String {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, VISION)
        return if (saved in ids) saved!! else VISION
    }

    fun labelOf(id: String): String = when (id) {
        VISION -> "凝影中性"
        AMBER -> "放映琥珀"
        INDIGO -> "靛蓝"
        else -> "品牌青"
    }

    fun styleOf(id: String): Int = when (id) {
        VISION -> R.style.Theme_GazeReel_Vision
        AMBER -> R.style.Theme_GazeReel_Amber
        INDIGO -> R.style.Theme_GazeReel_Indigo
        else -> R.style.Theme_GazeReel
    }

    /** 在 `setContentView` 之前调用；返回本次生效的主题 id。 */
    fun apply(context: Context): String {
        val id = of(context)
        context.setTheme(styleOf(id))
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
