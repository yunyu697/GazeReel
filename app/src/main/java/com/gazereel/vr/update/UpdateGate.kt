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
    const val DOWNGRADE = "downgrade"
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
        /** 远端不比本机新：没有事要做，不算失败。 */
        object UpToDate : Verdict()

        data class Offer(val manifest: UpdateManifest) : Verdict()

        data class Refused(val reason: String) : Verdict()
    }

    /**
     * 版本名里的通道就是通道，不另设开关。
     *
     * `2.4.0-alpha1` → alpha，`2.5.0-beta2` → beta，`2.6.0-rc2` → rc，`2.6.0` → release。
     * 这样「我装的是哪个通道」永远能从版本名读出来，不需要用户选，也不需要多存一份配置。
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
     * 通道的正式程度：数字越大越"靠后"。跨通道只许往上，不许往回。
     *
     * 没有这张表时 [offer] 要求通道**完全相等**，后果是每个预发布档都是一座孤岛：
     * 装 alpha 的人永远收不到 beta / rc / 正式版，只能自己记得去网页下载。
     */
    private val CHANNEL_RANK = mapOf("alpha" to 0, "beta" to 1, "rc" to 2, "release" to 3)

    /** 通道正式程度：alpha 0 < beta 1 < rc 2 < release 3。给渠道解析用。 */
    fun channelRank(channel: String): Int = CHANNEL_RANK[channel] ?: 0

    /**
     * 检查阶段：远端清单值不值得下。
     *
     * 顺序是有讲究的：先判通道与最低系统，再判版本。
     * 反过来的话，一个「beta 的 3.0.0」会给 alpha 用户弹「有新版本」，
     * 点下去才发现装不了——那是把拒绝原因浪费在一次下载之后。
     */
    fun offer(local: Local, remote: UpdateManifest): Verdict {
        val localRank = CHANNEL_RANK[local.channel] ?: 0
        val remoteRank = CHANNEL_RANK[remote.channel] ?: 0
        // 往回退一律拒：正式版用户不该被一条 alpha 清单顶下去（GitHub 的 latest
        // 在没发正式版时会指向预发布，这条闸门就是防它）。
        if (remoteRank < localRank) return Verdict.Refused(Reasons.CHANNEL)
        if (remote.minSdk > local.sdkInt) return Verdict.Refused(Reasons.MIN_SDK)
        // 只比 versionCode，不比 versionName：字符串比较会把 2.10.0 判成小于 2.9.0。
        if (remote.versionCode < local.versionCode) return Verdict.Refused(Reasons.DOWNGRADE)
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
