package com.gazereel.vr.core

/**
 * 触发键三种手势可以绑定的动作。
 *
 * 纸盒里只有一块触控片（外加线控/实体键作为备用通道），单击、双击、长按就是
 * 它全部的表达能力。正因为只有这三个，绑什么必须交给用户 —— 有人看片时最常按
 * 的是暂停，有人最常按的是叫控制台。
 *
 * **破坏性动作只允许绑在长按上**，这是产品约束，不是技术限制：
 * 长按需要 600ms 的连续按压，是三种手势里唯一能表达「我确实要这样」的一个；
 * 单击和双击都可能来自脸颊擦碰（纸盒里屏幕贴着鼻梁，这是常态）。
 * 把「返回」放到单击上，等于把最容易误触的手势接到最能造成损失的动作上。
 *
 * 存的是枚举名而不是序号：以后增删动作、调整顺序，用户的选择不会错位。
 */
enum class TriggerBinding(
    val label: String,
    /** 会不会让用户离开当前画面（返回 / 退出 VR）。只允许绑长按。 */
    val destructive: Boolean = false
) {
    /**
     * 播放页/浮层：切换控制台；准星落在按钮上时仍优先点按钮。
     *
     * 名字用「切换控制台」而不是「显示 / 隐藏控制台」：设置页那一行只有
     * 184px，九个字必然溢出到右边那张卡上，读起来像是双击的值。
     */
    CONSOLE("切换控制台"),
    PLAY_PAUSE("播放 / 暂停"),
    RECENTER("重定中心"),
    SETTINGS("打开设置"),
    BACK("返回", destructive = true),
    EXIT_VR("退出 VR", destructive = true);

    companion object {
        val DEFAULT_CLICK = CONSOLE
        val DEFAULT_DOUBLE = RECENTER
        val DEFAULT_LONG = BACK

        /** 某个手势的可选候选。单击 / 双击不含破坏性动作。 */
        fun choices(forLongPress: Boolean): List<TriggerBinding> =
            values().filter { forLongPress || !it.destructive }

        /**
         * 从存储里读回。读不到（旧安装）或读到不认识的串（降级安装、手改配置）
         * 一律落回默认；读到的值若违反「破坏性只许长按」，同样落回默认 ——
         * 不能让一份坏配置把返回键接到单击上。
         */
        fun parse(raw: String?, fallback: TriggerBinding, forLongPress: Boolean): TriggerBinding {
            val hit = values().firstOrNull { it.name == raw } ?: return fallback
            return if (!forLongPress && hit.destructive) fallback else hit
        }

        /** 点一下切到下一个候选，用于设置页那一行。 */
        fun next(current: TriggerBinding, forLongPress: Boolean): TriggerBinding {
            val list = choices(forLongPress)
            val i = list.indexOf(current).takeIf { it >= 0 } ?: 0
            return list[(i + 1) % list.size]
        }
    }
}
