package com.gazereel.vr.update

import android.content.Context

/**
 * 2.4.0：更新源与上次检查的缓存头。
 *
 * 单独一份 SharedPreferences，不塞进 `vr_settings`：那份是戴镜头显里的播放偏好，
 * 更新源是“分发”这件事的配置，混在一起以后想清偏好会顺手把更新源也清掉。
 */
class UpdateSource(context: Context) {

    private val prefs = context.getSharedPreferences("update_channel", Context.MODE_PRIVATE)

    /**
     * 用户手填的地址。空 = 用内置默认源，**不是**「没配」。
     *
     * 2.5.0：点更新却让人先填更新源，是把分发这件事的成本甩给用户。
     * 默认源必须内置，手填只作为长按里的高级逃生口（比如临时指到 NAS 上的内测包）。
     */
    val overrideUrl: String
        get() = prefs.getString(KEY_URL, "").orEmpty().trim()

    /** 是否在用内置默认源。界面靠它决定详情那一行说什么。 */
    val usingDefault: Boolean
        get() = overrideUrl.isEmpty()

    /**
     * 2.7.0：用户选定的通道。空 = 跟随安装版本。
     *
     * 为什么允许“空”：换通道是一次**有意的决定**，没做过这个决定的人，
     * 通道就该由版本名决定，而不是靠某次误触把它钉死在一条线上。
     */
    var selectedChannel: String
        get() = prefs.getString(KEY_CHANNEL, "").orEmpty().trim()
        set(value) {
            prefs.edit().putString(KEY_CHANNEL, value.trim()).remove(KEY_ETAG).apply()
        }

    /**
     * 真正生效的通道：选过就用选的，没选过看装的是哪个版本；选定通道不得比安装版本更正式。
     *
     * 判断本身搬到了 [UpdateResolve.channelOfChannel]——纯函数，单测钉住。
     * 之前这条规则写在这里，改一次顺序就翻一次车，而发版门禁看不见。
     */
    fun channelOrDefault(installed: String): String =
        UpdateResolve.channelOfChannel(installed, selectedChannel)

    /**
     * 实际要请求的清单地址：手填优先，其次所选通道的滚动清单。
     *
     * 2.7.0 之前这里永远指向 `releases/latest`，后果是**一个仓库只能挂一条通道**：
     * 发了 rc，正式版用户就被 latest 指到一条比自己的正式程度更低的清单上。
     * 每条通道各有自己的 tag，链接才不随发版变化。
     */
    var manifestUrl: String
        get() = overrideUrl.ifEmpty { UpdateSources.channelManifestUrl(channel) }
        set(value) {
            // 换地址必须把 ETag 一起清掉：旧地址的缓存头套到新地址上，
            // 服务端会回 304，界面就一直停在“已是最新”，明明那儿有个新版。
            prefs.edit().putString(KEY_URL, value.trim()).remove(KEY_ETAG).apply()
        }

    /** 当前生效的通道，供界面显示“这条通道查的是哪份清单”。 */
    var channel: String
        get() = prefs.getString(KEY_RESOLVED, "").orEmpty().trim()
            .ifEmpty { "release" }
        set(value) {
            prefs.edit().putString(KEY_RESOLVED, value.trim()).remove(KEY_ETAG).apply()
        }

    var etag: String
        get() = prefs.getString(KEY_ETAG, "").orEmpty()
        set(value) {
            prefs.edit().putString(KEY_ETAG, value).apply()
        }

    var lastCheckedAt: Long
        get() = prefs.getLong(KEY_AT, 0L)
        set(value) {
            prefs.edit().putLong(KEY_AT, value).apply()
        }

    /**
     * 2.7.0：镜像选择。`auto` = 按实测延迟排，选过就钉住那一条。
     *
     * 钉住不等于“只用它”：检查与下载仍会回退到其余镜像，
     * 否则用户在这里锁定一次，以后那条镜像挂了就等于更新功能挂了。
     */
    var mirrorId: String
        get() = prefs.getString(KEY_MIRROR, UpdateSources.MIRROR_AUTO).orEmpty()
            .ifEmpty { UpdateSources.MIRROR_AUTO }
        set(value) {
            prefs.edit().putString(KEY_MIRROR, value.trim()).apply()
        }

    /** 一次测速的结果，id → 毫秒。测不通的记 [UpdateSources.LATENCY_FAIL]。 */
    val latencies: Map<String, Long>
        get() = UpdateSources.MIRRORS.mapNotNull { mirror ->
            val ms = prefs.getLong(KEY_LATENCY + mirror.id, 0L)
            if (ms == 0L) null else mirror.id to ms
        }.toMap()

    fun saveLatencies(readings: Map<String, Long>) {
        val editor = prefs.edit()
        readings.forEach { (id, ms) -> editor.putLong(KEY_LATENCY + id, ms) }
        editor.putLong(KEY_LATENCY_AT, System.currentTimeMillis())
        editor.apply()
    }

    var latenciesMeasuredAt: Long
        get() = prefs.getLong(KEY_LATENCY_AT, 0L)
        set(value) {
            prefs.edit().putLong(KEY_LATENCY_AT, value).apply()
        }

    /**
     * 本次检查/下载的镜像顺序。
     *
     * 自动：按上次实测延迟升序，没测过的排在有数据的后面；
     * 手选：选中的那条排第一，其余按同一顺序跟在后面当回退。
     */
    fun mirrorOrder(): List<UpdateSources.Mirror> {
        val base = UpdateSources.MIRRORS
        val measured = latencies
        val auto = base.sortedWith(
            compareBy(
                { measured[it.id]?.takeIf { ms -> ms > 0L } ?: Long.MAX_VALUE },
                { base.indexOf(it) }
            )
        )
        if (mirrorId == UpdateSources.MIRROR_AUTO) return auto
        val picked = base.firstOrNull { it.id == mirrorId } ?: return auto
        return listOf(picked) + auto.filter { it.id != picked.id }
    }

    /**
     * 2.4.0-alpha3：**已经下好、还没装成**的那个包。
     *
     * 为什么不放内存：用户点系统确认框的「取消」、切走、进程被回收、手机重启，
     * 这些都会把内存里的 `pendingApk` 抹掉，而包其实还在盘上。
     * 状态存在这里，下次冷启动还能把「待安装」原样摆回设置页。
     */
    data class Pending(
        val versionName: String,
        val versionCode: Long,
        val file: String,
        val sha256: String,
        val uri: String?,
        val display: String?
    )

    var pending: Pending?
        get() {
            val name = prefs.getString(KEY_PENDING_VERSION, "").orEmpty()
            val file = prefs.getString(KEY_PENDING_FILE, "").orEmpty()
            if (name.isEmpty() || file.isEmpty()) return null
            return Pending(
                versionName = name,
                versionCode = prefs.getLong(KEY_PENDING_CODE, 0L),
                file = file,
                sha256 = prefs.getString(KEY_PENDING_SHA, "").orEmpty(),
                uri = prefs.getString(KEY_PENDING_URI, "")?.takeIf { it.isNotEmpty() },
                display = prefs.getString(KEY_PENDING_DISPLAY, "")?.takeIf { it.isNotEmpty() }
            )
        }
        set(value) {
            val editor = prefs.edit()
            if (value == null) {
                editor.remove(KEY_PENDING_VERSION)
                    .remove(KEY_PENDING_CODE)
                    .remove(KEY_PENDING_FILE)
                    .remove(KEY_PENDING_SHA)
                    .remove(KEY_PENDING_URI)
                    .remove(KEY_PENDING_DISPLAY)
            } else {
                editor.putString(KEY_PENDING_VERSION, value.versionName)
                    .putLong(KEY_PENDING_CODE, value.versionCode)
                    .putString(KEY_PENDING_FILE, value.file)
                    .putString(KEY_PENDING_SHA, value.sha256)
                    .putString(KEY_PENDING_URI, value.uri.orEmpty())
                    .putString(KEY_PENDING_DISPLAY, value.display.orEmpty())
            }
            editor.apply()
        }

    fun clearPending() {
        pending = null
    }

    private companion object {
        const val KEY_URL = "manifest_url"
        const val KEY_CHANNEL = "selected_channel"
        const val KEY_RESOLVED = "resolved_channel"
        const val KEY_MIRROR = "mirror_id"
        const val KEY_LATENCY = "mirror_ms_"
        const val KEY_LATENCY_AT = "mirror_ms_at"
        const val KEY_ETAG = "manifest_etag"
        const val KEY_AT = "last_checked_at"
        const val KEY_PENDING_VERSION = "pending_version"
        const val KEY_PENDING_CODE = "pending_version_code"
        const val KEY_PENDING_FILE = "pending_file"
        const val KEY_PENDING_SHA = "pending_sha256"
        const val KEY_PENDING_URI = "pending_uri"
        const val KEY_PENDING_DISPLAY = "pending_display"
    }
}

/**
 * 2.5.0：内置分发地址与镜像前缀。
 *
 * 为什么默认地址带 `latest` 而不是版本号：版本号会变，链接不能变。
 * 写死 `v2.5.0-alpha3` 的话，下一版发了以后老客户端还在问旧的清单，
 * 而这种 bug 只有“没人能更新”的时候才会被发现。
 *
 * 2.7.0：单条 `latest` 变成**每条通道一份滚动清单**。`latest` 只能指向一个版本，
 * 所以它天然只能服务一条通道——发了 rc，正式版用户就被顶到 rc 上。
 * 现在 alpha / beta / rc / release 各用自己的固定 tag，互不干扰；`latest` 留作兜底。
 *
 * 为什么镜像靠前缀拼接而不是写一串完整地址：GitHub 的 release 地址结构是固定的，
 * 前缀代理（ghfast / gh-proxy 这类）就是把原始 URL 原样接在域名后面。
 * 这样清单地址和包地址共用同一套镜像规则，不需要维护两份。
 */
object UpdateSources {

    /** 四条通道，顺序＝从最旧到最正式。和 UpdateGate.CHANNEL_RANK 同一张表。 */
    val CHANNELS = listOf("alpha", "beta", "rc", "release")

    const val MIRROR_AUTO = "auto"
    const val MIRROR_CUSTOM = "custom"

    /** 测不通的延迟标记：排序时永远排最后，界面上显示成「—」。 */
    const val LATENCY_FAIL = -1L

    /**
     * 界面上只有两档：测试版与正式版。
     *
     * 2.7.0-rc7：原来是 alpha / beta / rc / release 四段选，四个标签对用户没有可决策的差别
     * ——三条预发布线在发版时都指向同一份清单，选 alpha 还是 rc 拿到的是同一个包。
     * 通道标识（alpha/beta/rc/release）在清单和版本名里照旧保留，只是不再暴露成四选一。
     */
    const val GROUP_TEST = "test"
    const val GROUP_STABLE = "stable"

    /** 三条预发布线都算测试版。 */
    private val TEST_CHANNELS = listOf("alpha", "beta", "rc")

    fun groupOf(channel: String): String =
        if (channel in TEST_CHANNELS) GROUP_TEST else GROUP_STABLE

    /**
     * 测试版落到 **ch-alpha** 这条滚动清单。
     *
     * 2.7.0-rc7 收成两档时写的是 `rc`，理由是「三条预发布线在发版时都指向同一份清单」。
     * 这个前提在 2.7.1 就不成立了：`release.sh` 按阶梯只把 alpha 版写进 ch-alpha，
     * ch-beta / ch-rc / ch-release 只在发 beta / rc / 正式版时才动。而界面上没有
     * alpha 这一档，于是装 alpha 的人在应用内**永远**查不到下一版——日志里能直接看到
     * 选「测试版」去请求 ch-rc/manifest.json（2.7.0），回来一句「本机较新」。
     *
     * 改成 alpha 后，「测试版」＝最新那档预发布，这正是这个档位的含义；
     * ch-beta / ch-rc 仍然留着，服务还没升到 2.7.1 的老客户端。
     */
    fun channelOfGroup(group: String): String =
        if (group == GROUP_TEST) "alpha" else "release"

    fun labelOf(channel: String): String = when (groupOf(channel)) {
        GROUP_TEST -> "测试版"
        else -> "正式版"
    }

    /** 一条通道一份滚动清单，tag 固定，发版只换 asset。 */
    fun channelManifestUrl(channel: String): String {
        val safe = if (channel in CHANNELS) channel else "release"
        return "https://github.com/yunyu697/GazeReel/releases/download/ch-$safe/manifest.json"
    }

    /** 兜底清单：通道清单还没发出来时，至少还能问到最新的那一版。 */
    const val DEFAULT_MANIFEST_URL =
        "https://github.com/yunyu697/GazeReel/releases/latest/download/manifest.json"

    /**
     * 一个镜像。`prefix` 为空的是官方直连，它永远排第一（它是权威）。
     *
     * 只放 https：更新包是拿来装的，降级到 http 等于把验签之外的最后一层也拆了。
     */
    data class Mirror(val id: String, val label: String, val prefix: String)

    val MIRRORS = listOf(
        Mirror("direct", "官方直连", ""),
        Mirror("ghproxy", "gh-proxy.com", "https://gh-proxy.com/")
    )

    fun mirrorById(id: String): Mirror? = MIRRORS.firstOrNull { it.id == id }

    /** 只有这些 host 的地址才值得再套一层镜像前缀。 */
    private val MIRRORABLE_HOSTS = setOf("github.com", "objects.githubusercontent.com")

    private val MIRROR_PREFIXES = MIRRORS.mapNotNull { it.prefix.takeIf(String::isNotEmpty) }

    /** 默认顺序（直连 → 镜像），给不需要测速的调用点用。 */
    fun candidates(url: String): List<String> = candidates(url, MIRRORS)

    /**
     * 一个地址按给定顺序展开成一组候选。
     *
     * 不做「失败一次就记住坏镜像」的负缓存：镜像挂是临时的，
     * 记下来会让用户换个网络以后仍然连不上，而每次检查最多多花一次超时。
     */
    fun candidates(url: String, order: List<Mirror>): List<String> {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return emptyList()
        val host = hostOf(trimmed)
        val mirrorable = host in MIRRORABLE_HOSTS && trimmed.startsWith("https://")
        if (!mirrorable) return listOf(trimmed)
        val out = ArrayList<String>(order.size)
        order.forEach { mirror ->
            out += if (mirror.prefix.isEmpty()) trimmed else mirror.prefix + trimmed
        }
        return out.distinct()
    }

    /** 只取 host，解析失败按空处理——地址合法性由清单解析那一步报。 */
    fun hostOf(url: String): String = try {
        java.net.URI(url).host?.lowercase().orEmpty()
    } catch (error: Exception) {
        ""
    }
}
