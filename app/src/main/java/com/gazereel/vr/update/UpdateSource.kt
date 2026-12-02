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

    /** 实际要请求的清单地址：手填优先，否则内置默认。 */
    var manifestUrl: String
        get() = overrideUrl.ifEmpty { UpdateSources.DEFAULT_MANIFEST_URL }
        set(value) {
            // 换地址必须把 ETag 一起清掉：旧地址的缓存头套到新地址上，
            // 服务端会回 304，界面就一直停在“已是最新”，明明那儿有个新版。
            prefs.edit().putString(KEY_URL, value.trim()).remove(KEY_ETAG).apply()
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
 * 为什么镜像靠前缀拼接而不是写一串完整地址：GitHub 的 release 地址结构是固定的，
 * 前缀代理（ghfast / gh-proxy 这类）就是把原始 URL 原样接在域名后面。
 * 这样清单地址和包地址共用同一套镜像规则，不需要维护两份。
 */
object UpdateSources {

    /** 权威清单：GitHub Releases 的 latest 指针。 */
    const val DEFAULT_MANIFEST_URL =
        "https://github.com/yunyu697/GazeReel/releases/latest/download/manifest.json"

    /** 只有这些 host 的地址才值得再套一层镜像前缀。 */
    private val MIRRORABLE_HOSTS = setOf("github.com", "objects.githubusercontent.com")

    /**
     * 镜像前缀，按**实测**顺序排（2026-12-03 从国内网络 HEAD 实测）：
     * 直连 2.4s，ghfast 1.9s，gh-proxy 1.3s，ghproxy.net 15s（弃用）。
     * 只放 https：更新包是拿来装的，降级到 http 等于把验签之外的最后一层也拆了。
     */
    private val MIRROR_PREFIXES = listOf(
        "https://ghfast.top/",
        "https://gh-proxy.com/"
    )

    /**
     * 一个地址展开成一组候选：原地址永远排第一（它是权威），其后才是镜像。
     *
     * 不做「失败一次就记住坏镜像」的负缓存：镜像挂是临时的，
     * 记下来会让用户换个网络以后仍然连不上，而每次检查最多多花一次超时。
     */
    fun candidates(url: String): List<String> {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return emptyList()
        val host = hostOf(trimmed)
        val out = ArrayList<String>(MIRROR_PREFIXES.size + 1)
        out += trimmed
        if (host in MIRRORABLE_HOSTS && trimmed.startsWith("https://")) {
            MIRROR_PREFIXES.forEach { prefix -> out += prefix + trimmed }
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
