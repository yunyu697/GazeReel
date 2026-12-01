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

    var manifestUrl: String
        get() = prefs.getString(KEY_URL, "").orEmpty().trim()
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
