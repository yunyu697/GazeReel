package com.gazereel.vr.update

import org.json.JSONObject
import java.net.URI

/**
 * 2.4.0：更新清单（`manifest.json`）的严格解析。
 *
 * 所有字段都是必填（`notes` 除外），少一个就整份作废——
 * 缺字段时给个默认 0 是最常见的事故来源：`sizeBytes` 默认 0，
 * 后面每一步“校验”都拿 0 去比，看起来全绿，装上去才发现是空壳。
 *
 * 解析只做“这份清单能不能信”，不判断“该不该更新”，后者在 [UpdateGate]。
 */
data class UpdateManifest(
    val channel: String,
    val versionCode: Long,
    val versionName: String,
    val sizeBytes: Long,
    val sha256: String,
    val url: String,
    val minSdk: Int,
    val notes: String
) {

    companion object {

        private val SHA256_HEX = Regex("^[0-9a-fA-F]{64}$")
        private val CHANNELS = setOf("alpha", "beta", "release")

        fun parse(json: String, manifestUrl: String): UpdateManifest {
            val root = try {
                JSONObject(json)
            } catch (error: Exception) {
                throw Refusal(Reasons.BAD_JSON)
            }

            fun text(key: String): String = try {
                if (!root.has(key) || root.isNull(key)) throw Refusal(Reasons.BAD_JSON)
                root.getString(key).trim()
            } catch (refusal: Refusal) {
                throw refusal
            } catch (error: Exception) {
                throw Refusal(Reasons.BAD_JSON)
            }

            fun number(key: String): Long = try {
                if (!root.has(key) || root.isNull(key)) throw Refusal(Reasons.BAD_JSON)
                root.getLong(key)
            } catch (refusal: Refusal) {
                throw refusal
            } catch (error: Exception) {
                throw Refusal(Reasons.BAD_JSON)
            }

            val channel = text("channel")
            val versionCode = number("versionCode")
            val versionName = text("versionName")
            val sizeBytes = number("sizeBytes")
            val sha256 = text("sha256")
            val rawUrl = text("url")
            val minSdk = number("minSdk")
            val notes = if (root.has("notes") && !root.isNull("notes")) root.optString("notes").trim() else ""

            if (channel !in CHANNELS) throw Refusal(Reasons.BAD_JSON)
            if (versionCode <= 0L || sizeBytes <= 0L) throw Refusal(Reasons.BAD_JSON)
            if (versionName.isEmpty()) throw Refusal(Reasons.BAD_JSON)
            // 0 不是合法 API 级别；夹在 1..35 之外的 minSdk 一定是写错了，别拿去判断。
            if (minSdk < 1L || minSdk > 35L) throw Refusal(Reasons.BAD_JSON)
            if (!SHA256_HEX.matches(sha256)) throw Refusal(Reasons.BAD_SHA256)

            return UpdateManifest(
                channel = channel,
                versionCode = versionCode,
                versionName = versionName,
                sizeBytes = sizeBytes,
                sha256 = sha256.lowercase(),
                url = resolve(manifestUrl, rawUrl),
                minSdk = minSdk.toInt(),
                notes = notes
            )
        }

        /**
         * 相对地址按清单所在目录解析；绝对地址必须与清单**同源**。
         *
         * 允许 http：GazeReel 的更新源多半就在局域网 NAS 上，强制 https 等于把这功能废掉。
         * 但同源不能松——否则一份被改过的清单就能把包指向任意主机，
         * 而“清单本身可信”这个前提只在同一个 host 上才成立。
         */
        fun resolve(manifestUrl: String, raw: String): String {
            val base = try {
                URI(manifestUrl.trim())
            } catch (error: Exception) {
                throw Refusal(Reasons.BAD_URL)
            }
            val baseScheme = base.scheme?.lowercase()
            if (baseScheme != "http" && baseScheme != "https") throw Refusal(Reasons.BAD_URL)
            if (base.host.isNullOrEmpty()) throw Refusal(Reasons.BAD_URL)

            val resolved = try {
                base.resolve(raw.trim())
            } catch (error: Exception) {
                throw Refusal(Reasons.BAD_URL)
            }
            val scheme = resolved.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") throw Refusal(Reasons.BAD_URL)
            if (resolved.host != base.host || resolved.port != base.port) throw Refusal(Reasons.BAD_URL)
            return resolved.toString()
        }
    }
}
