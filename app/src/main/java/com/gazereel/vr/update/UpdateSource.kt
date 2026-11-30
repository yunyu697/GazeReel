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

    private companion object {
        const val KEY_URL = "manifest_url"
        const val KEY_ETAG = "manifest_etag"
        const val KEY_AT = "last_checked_at"
    }
}
