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
    val notes: String,
    /** 2.5.0：同一个包的镜像地址（绝对、https）。没有就是空表，只走 [url]。 */
    val mirrors: List<String> = emptyList()
) {

    /** 下载时的尝试顺序：主地址在前，镜像在后。 */
    val apkUrls: List<String>
        get() = (listOf(url) + mirrors).distinct()

    companion object {

        private val SHA256_HEX = Regex("^[0-9a-fA-F]{64}$")
        /** 2.6.0-rc2：补上 rc —— 预发布三档 alpha → beta → rc 都要能被清单声明。 */
        private val CHANNELS = setOf("alpha", "beta", "rc", "release")

        /**
         * 2.5.0：允许出现在 `mirrors` 里的 host。
         *
         * 白名单而不是「只要 https 就行」：镜像地址是清单带来的，
         * 清单本身经过代理转发，如果随便什么 host 都收，
         * 一个能改清单的中间人就能把包指向自己那台机器。
         * 白名单里的主机全是只读分发方，改不了包的内容（改了 sha256 就对不上）。
         */
        private val MIRROR_HOSTS = setOf(
            "github.com",
            "objects.githubusercontent.com",
            "ghfast.top",
            "gh-proxy.com",
            "cdn.jsdelivr.net",
            "raw.githubusercontent.com"
        )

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

            // 主地址仍然按「与清单同源」解析，镜像走单独的白名单，两边规则不混。
            val primary = resolve(manifestUrl, rawUrl)
            val mirrors = parseMirrors(root, primary)

            return UpdateManifest(
                channel = channel,
                versionCode = versionCode,
                versionName = versionName,
                sizeBytes = sizeBytes,
                sha256 = sha256.lowercase(),
                url = primary,
                minSdk = minSdk.toInt(),
                notes = notes,
                mirrors = mirrors
            )
        }

        /**
         * `mirrors` 是可选字段，但**一旦出现就整份严格校验**：
         * 有一条不合法，整份清单作废，不做「跳掉坏的那条」。
         *
         * 理由和「缺字段不给默认值」同源：宽容解析会让「清单被改过一点」
         * 看起来跟「清单本来就长这样」没有区别，而这两件事的安全含义完全相反。
         */
        fun parseMirrors(root: JSONObject, primaryUrl: String): List<String> {
            if (!root.has("mirrors") || root.isNull("mirrors")) return emptyList()
            val array = try {
                root.getJSONArray("mirrors")
            } catch (error: Exception) {
                throw Refusal(Reasons.BAD_URL)
            }
            val wantedName = primaryUrl.substringAfterLast('/')
            if (wantedName.isEmpty()) throw Refusal(Reasons.BAD_URL)

            val out = ArrayList<String>(array.length())
            for (index in 0 until array.length()) {
                val raw = try {
                    array.getString(index).trim()
                } catch (error: Exception) {
                    throw Refusal(Reasons.BAD_URL)
                }
                val uri = try {
                    URI(raw)
                } catch (error: Exception) {
                    throw Refusal(Reasons.BAD_URL)
                }
                if (uri.scheme?.lowercase() != "https") throw Refusal(Reasons.BAD_URL)
                if (uri.userInfo != null || uri.host.isNullOrEmpty()) throw Refusal(Reasons.BAD_URL)
                if (uri.host.lowercase() !in MIRROR_HOSTS) throw Refusal(Reasons.BAD_URL)
                // 镜像必须指向**同一个文件名**：名字不同就不是同一个包，没有试的必要。
                if (uri.path?.substringAfterLast('/') != wantedName) throw Refusal(Reasons.BAD_URL)
                out += uri.toString()
            }
            return out.distinct()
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
