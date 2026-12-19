package com.gazereel.vr.update

import android.content.Context
import com.gazereel.vr.data.RunLog
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 2.7.0：镜像测速。
 *
 * 为什么用 HEAD 而不是下几 KB：清单只有几百字节，真正要测的是「这条路通不通、握手快不快」，
 * 把正文一起拉下来只是多花流量，排序结论不会变。
 *
 * 为什么每条都要测、不提前退出：并列的镜像必须放在**同一时刻、同一网络**下比较，
 * 测到第一条通就停，剩下的只能靠默认顺序猜，等于没测。
 */
object UpdateMirrors {

    /** 一次完整测速。结果直接写回 [UpdateSource]，返回值同步给界面。 */
    fun measure(
        context: Context,
        source: UpdateSource,
        timeoutSeconds: Long = 5
    ): Map<String, Long> {
        val http = OkHttpClient.Builder()
            .connectTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .readTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .callTimeout(timeoutSeconds + 2, TimeUnit.SECONDS)
            .build()
        val manifest = source.manifestUrl
        val readings = LinkedHashMap<String, Long>()
        UpdateSources.MIRRORS.forEach { mirror ->
            val target = UpdateSources.candidates(manifest, listOf(mirror)).firstOrNull()
            readings[mirror.id] = if (target.isNullOrEmpty()) {
                UpdateSources.LATENCY_FAIL
            } else {
                probe(http, target)
            }
        }
        source.saveLatencies(readings)
        RunLog.append(
            context,
            "update",
            "镜像测速 · " + readings.entries.joinToString(" · ") { (id, ms) ->
                "$id=" + if (ms > 0L) "${ms}ms" else "失败"
            }
        )
        return readings
    }

    /** 单个地址一次 HEAD 的墙钟耗时；非 2xx/3xx 与异常一律按「测不通」计。 */
    private fun probe(http: OkHttpClient, url: String): Long {
        val start = System.nanoTime()
        return try {
            http.newCall(Request.Builder().url(url).head().build()).execute().use { response ->
                val elapsed = (System.nanoTime() - start) / 1_000_000
                if (response.isSuccessful || response.code in 300..399) {
                    elapsed.coerceAtLeast(1L)
                } else {
                    UpdateSources.LATENCY_FAIL
                }
            }
        } catch (error: Exception) {
            UpdateSources.LATENCY_FAIL
        }
    }
}
