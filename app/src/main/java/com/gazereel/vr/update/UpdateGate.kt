package com.gazereel.vr.update

/**
 * 2.4.0：应用内更新的「闸门」。
 *
 * 这一层只做判断，不碰网络、不碰 Android：把「远端这个包能不能装」拆成几条纯规则，
 * 才能被 `tools/check_update_channel.py` 用固定夹具逐条核对——
 * 手写一个「应该能更新」的期望值不算验证，规则表本身才是。
 *
 * 全部拒绝原因都在这里定义，界面与日志只做翻译，不自己造词：
 * 同一个原因在三个地方拼出三种说法，事后查日志就对不上。
 */
object Reasons {
    const val BAD_JSON = "bad-json"
    const val BAD_URL = "bad-url"
    const val BAD_SHA256 = "bad-sha256"
    const val CHANNEL = "channel-mismatch"
    const val MIN_SDK = "min-sdk"
    /**
     * 2.7.1 正式版：**不是**「本机更新所以不给装」，而是「这个 Android 版本不允许原地降级」。
     *
     * 系统从 Android 14（API 34）起才给 `SessionParams.setRequestDowngrade`；
     * 13 及以下把更低的 versionCode 直接判 `INSTALL_FAILED_VERSION_DOWNGRADE`，
     * 用户看到的是一句「应用未安装」。这条原因就是那句话的替身。
     */
    const val DOWNGRADE_UNSUPPORTED = "downgrade-unsupported"
    const val SIZE = "size-mismatch"
    const val SHA256 = "sha256-mismatch"
    const val SIGNER = "signer-mismatch"
    const val ARCHIVE_VERSION = "archive-version"
    const val ARCHIVE_UNREADABLE = "archive-unreadable"
    const val HTTP_STATUS = "http-status"
    const val NETWORK = "network"
    const val NO_SOURCE = "no-source"
    const val INSTALL = "install-failed"
}

/** 任何一步不合规都抛这个，`reason` 直接落日志。 */
class Refusal(val reason: String) : Exception(reason)

object UpdateGate {

    /** 本机的版本事实。字段都是整数/字符串，方便和清单逐条比。 */
    data class Local(
        val versionCode: Long,
        val versionName: String,
        val channel: String,
        val sdkInt: Int
    )

    sealed class Verdict {
        /** 目标通道上就是本机这一版：没有事要做，不算失败。 */
        object UpToDate : Verdict()

        /**
         * 可以装。**不区分「升级」还是「回退」**——那是界面按 versionCode 比出来的措辞，
         * 不是闸门的判断：同一个包，装在 alpha23 上是升级、装在 2.7.1 上是回退。
         */
        data class Offer(val manifest: UpdateManifest) : Verdict()

        data class Refused(val reason: String) : Verdict()
    }

    /**
     * 版本名里的通道就是通道，不另设开关。
     *
     * `2.4.0-alpha1` → alpha，`2.5.0-beta2` → beta，`2.6.0-rc2` → rc，`2.6.0` → release。
     * 这样「我装的是哪个通道」永远能从版本名读出来，不需要多存一份配置。
     *
     * 2.6.0-rc2：原来只认 alpha/beta，`-rc` 落进 else 被当成 release —— 于是 rc1 自报
     * release 通道，既收不到 alpha/beta 的清单，也和自己的 `channel=rc` 清单对不上，
     * 装上去就是个死通道。
     */
    fun channelOf(versionName: String): String = when {
        versionName.contains("-alpha") -> "alpha"
        versionName.contains("-beta") -> "beta"
        versionName.contains("-rc") -> "rc"
        else -> "release"
    }

    /**
     * 通道的正式程度：数字越大越"靠后"。界面排序、文案，以及 [groupOf] 的分档都用这张表。
     *
     * 2.7.4 起 [offer] 不再拿它做「不比所选档位更不正式」的比较——那条判据让测试版线
     * 收下了正式版，两档失去意义。现在只用于把 alpha/beta/rc 归成「测试版」一组。
     */
    private val CHANNEL_RANK = mapOf("alpha" to 0, "beta" to 1, "rc" to 2, "release" to 3)

    /** 通道正式程度：alpha 0 < beta 1 < rc 2 < release 3。 */
    fun channelRank(channel: String): Int = CHANNEL_RANK[channel] ?: 0

    /** 三条预发布线归一组：界面上只有「测试版 / 正式版」两档。 */
    fun groupOf(channel: String): String = if (channelRank(channel) >= 3) "stable" else "test"

    /**
     * 检查阶段：远端清单值不值得下。
     *
     * **2.7.4 起的第一条判据是「两档不能互串」**，不再是「不比所选档位更不正式」。
     *
     * 为什么改：旧判据写的是 `rank(remote) < rank(target)` 才拒，于是「测试版」（target=alpha，
     * rank 0）收到任何东西都放行 —— 包括正式版。而发布脚本当时发正式版时四条通道一起滚，
     * ch-alpha 里装的正是那一版正式版，结果就是「选了测试版也能检查到正式版更新」，
     * 两档分了个寂寞。这条规则本身没错在「按所选档位判」，错在拿**正式程度**当判据：
     * 测 试 版这条线的定义是「预发布」，不是「不比 alpha 更正式的东西」。
     *
     * 现在判据是**同档**：
     *
     * - 测试版（alpha / beta / rc 任一）只能收到预发布清单；
     * - 正式版只能收到正式版清单；
     * - 同档内部的先后（alpha → beta → rc）不设限，那正是「测试版这条线一直往前走」。
     *
     * 其余两条不变：
     * 2. 系统要装得上（`minSdk`）；
     * 3. 同一个 versionCode 就是同一份产物 —— 装在机上就没有「更新」可言；
     *    版本不同就放行，**不管它更高还是更低**（用户明确要求过：点哪档就查到哪档最新版，
     *    比本机旧也能装）。
     *
     * 顺序仍是有讲究的：先通道、再系统、最后版本。反过来的话，一条装不上的清单
     * 会先在这里被判成「可更新」，点下去才发现系统不够；而「跨档 + 同版本号」这种组合
     * 现在会先被通道拒掉，界面如实说「这一档没有更新」，而不是拿另一档的包算成「已是最新」。
     */
    fun offer(local: Local, remote: UpdateManifest, target: String = local.channel): Verdict {
        if (groupOf(remote.channel) != groupOf(target)) {
            return Verdict.Refused(Reasons.CHANNEL)
        }
        if (remote.minSdk > local.sdkInt) return Verdict.Refused(Reasons.MIN_SDK)
        if (remote.versionCode == local.versionCode) return Verdict.UpToDate
        return Verdict.Offer(remote)
    }

    /**
     * 下载后、安装前：字节数与摘要都要对上。
     *
     * 只核版本号是不够的——清单里写着 2.4.0，下来的却是个截断的包，
     * 系统装到一半报错，用户看到的是一句莫名其妙的「应用未安装」。
     * 这里先拦，日志里写清楚是 size 还是 sha256。
     */
    fun keepDownloaded(remote: UpdateManifest, actualBytes: Long, actualSha256: String): String? {
        if (actualBytes != remote.sizeBytes) return Reasons.SIZE
        if (!actualSha256.equals(remote.sha256, ignoreCase = true)) return Reasons.SHA256
        return null
    }
}
