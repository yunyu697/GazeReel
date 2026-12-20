package com.gazereel.vr.update

/**
 * 通道决策的**纯函数层**：不碰 Context、不碰 SharedPreferences、不碰网络。
 *
 * 为什么要单独拎出来：更新链路到 2.7.1 为止一共翻车三次，三次都不是网络问题，
 * 而是「通道」这一处判断没人管——
 *
 * 1. `2.7.0` 之前清单地址写死 `releases/latest`，发一个 rc 就把正式版用户顶到 rc 上；
 * 2. `2.7.1-alpha2` 之前 rc 落进 else 被当成 release，rc 用户自报错通道；
 * 3. `2.7.1-alpha3` 之前「先算清单地址、后定通道」，地址按默认 release 算完才改成 alpha，
 *    装 alpha 拿回正式版清单，被 [UpdateGate] 判 downgrade，用户看到「根本检查不到更新」。
 *
 * 三次的共同点：判断题写在带副作用的方法里（读 prefs、拼 URL、发请求混在一起），
 * 改一次顺序就换一副面孔，而 release 门禁只看「清单文件本身合法」，一条都拦不住。
 * 把判断收敛到这里以后，它是纯函数，[UpdateResolveTest] 逐条钉住，
 * 门禁里的 `:app:testDebugUnitTest` 每次发版都跑——改坏就红，不靠记性。
 */
object UpdateResolve {

    /** 四条通道，从最旧到最正式。顺序即正式程度。 */
    val CHANNELS = listOf("alpha", "beta", "rc", "release")

    fun isChannel(value: String): Boolean = value in CHANNELS

    /** 通道的正式程度：alpha 0 < beta 1 < rc 2 < release 3。未知值按最旧处理。 */
    fun rank(channel: String): Int = when (channel) {
        "beta" -> 1
        "rc" -> 2
        "release" -> 3
        else -> 0
    }

    /**
     * 版本名 → 通道。版本名就是通道的事实源，不另存开关。
     * `2.7.1-alpha3` → alpha；`2.7.0-rc1` → rc；`2.7.0` → release。
     */
    fun channelOf(versionName: String): String = when {
        versionName.contains("-alpha") -> "alpha"
        versionName.contains("-beta") -> "beta"
        versionName.contains("-rc") -> "rc"
        else -> "release"
    }

    /**
     * 真正生效的通道。
     *
     * 规则两条，顺序不能换：
     * 1. 没选过 / 选了不认识的值 → 跟安装版本（不要靠某次误触把通道钉死）；
     * 2. 选定的通道**不得比已安装版本更正式** → 装 alpha 却按 release 查，
     *    拿回来的是更老的正式版，条条被判 downgrade。
     *
     * 允许反方向（正式版用户自愿进测试通道），那是显式选择，不该拦。
     */
    fun channel(installedVersionName: String, selected: String?): String {
        val installed = channelOf(installedVersionName)
        val chosen = selected?.trim().orEmpty()
        if (!isChannel(chosen)) return installed
        return if (rank(chosen) > rank(installed)) installed else chosen
    }

    /** 与 [channel] 同义，但入参已是通道（调用点手上只有通道时用）。 */
    fun channelOfChannel(installedChannel: String, selected: String?): String {
        val installed = if (isChannel(installedChannel)) installedChannel else "release"
        val chosen = selected?.trim().orEmpty()
        if (!isChannel(chosen)) return installed
        return if (rank(chosen) > rank(installed)) installed else chosen
    }
}
