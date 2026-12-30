package com.gazereel.vr.data

import android.content.Context

/**
 * 兜底封面的**重试账本**（2.5.5-alpha4）。
 *
 * 问题：`PosterRepository.refresh()` 原来只看「文件名里有没有当前代号」——
 * 生成兜底封面 `_g5c_` 一带代号，就被判成「已经是新封面」而永久跳过。
 * 于是网络抖一下 / 刮削晚一步写 `poster.jpg`，那张画出来的兜底图会**永远留在库里**，
 * 除非整代换代（g4→g5）才顺带重取 —— 等于把重试寄托在「下次换代」。
 *
 * 现在的规则：
 *   · 只有 `_g5c_`（画出来的）需要重试；`_g5r_`（抽帧/同名图/网络海报）是终态，不再碰。
 *   · 退避：首次给一次机会 → 失败后 30s → 2m → 10m → 30m → 2h → 6h → 24h（封顶后每 24h 一次）。
 *     不做「无限重试」：网络源每次重试是一次 PROPFIND，几十部片子一起无节制重试就是打服务器。
 *   · 成功（拿到真封面）清账；条目 `mtime` 变了（重刮、换文件、换源路径）也清账，允许立即重试。
 *   · 账本落在 SharedPreferences：跨进程重启不许「所有条目又重试一遍」。
 */
class PosterRetryStore(context: Context) {

    private val prefs = context.getSharedPreferences("poster_retry", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_GEN = "__gen__"
    }

    private val backoffMs = longArrayOf(
        30_000L,     // 第 1 次失败后：30s
        120_000L,    // 2m
        600_000L,    // 10m
        1_800_000L,  // 30m
        7_200_000L,  // 2h
        21_600_000L, // 6h
        86_400_000L  // 24h（封顶，之后一直 24h）
    )

    /** 账本里超过这么久没动过的条目直接丢掉，免得 prefs 无限长。 */
    private val forgetAfterMs = 30L * 24 * 3600 * 1000

    fun keyOf(sourceId: Long, path: String): String = "$sourceId:${path.hashCode()}"

    /**
     * 封面代号换代时清空上一代留下的退避账：旧代误判（如把 PLANE_2D 拒抽帧记到第 7 次、
     * 排 24h 后）不该带进新代——新找图规则上线第一次就该立刻给全部片子一次机会。
     */
    fun syncGeneration(generation: String) {
        if (prefs.getString(KEY_GEN, null) == generation) return
        prefs.edit().clear().putString(KEY_GEN, generation).apply()
    }

    /** 这次扫描能不能对这条试一次？ */
    fun allow(key: String, mtime: Long, now: Long): Boolean {
        val rec = read(key) ?: return true
        // 条目本身变了：重刮过、换了文件、换了路径 —— 旧账作废，立刻给一次机会。
        if (rec.mtime != mtime) return true
        return now >= rec.nextAt
    }

    /** 这次是第几次尝试（从 1 开始，给日志用）。 */
    fun attemptNo(key: String, mtime: Long): Int {
        val rec = read(key) ?: return 1
        return if (rec.mtime == mtime) rec.attempts + 1 else 1
    }

    fun success(key: String) {
        prefs.edit().remove(key).apply()
    }

    /** 记一次失败，排下一次的时间。@return 下一次允许尝试的时刻。 */
    fun fail(key: String, mtime: Long, now: Long): Long {
        val prev = read(key)
        val attempts = if (prev != null && prev.mtime == mtime) prev.attempts + 1 else 1
        val wait = backoffMs[(attempts - 1).coerceIn(0, backoffMs.size - 1)]
        val nextAt = now + wait
        prefs.edit().putString(key, "$attempts|$mtime|$nextAt").apply()
        return nextAt
    }

    /** 清理长期没动的账目（每次全量刷新跑一遍，代价可忽略）。 */
    fun prune(now: Long) {
        val all = prefs.all
        if (all.isEmpty()) return
        val edit = prefs.edit()
        var dropped = 0
        for ((k, v) in all) {
            if (k == KEY_GEN) continue
            val rec = parse(v as? String) ?: continue
            if (now - rec.nextAt > forgetAfterMs) {
                edit.remove(k)
                dropped++
            }
        }
        if (dropped > 0) edit.apply()
    }

    fun pendingCount(now: Long): Int = prefs.all.count { (_, v) ->
        val rec = parse(v as? String) ?: return@count false
        now < rec.nextAt
    }

    private data class Record(val attempts: Int, val mtime: Long, val nextAt: Long)

    private fun read(key: String): Record? = parse(prefs.getString(key, null))

    private fun parse(raw: String?): Record? {
        if (raw.isNullOrEmpty()) return null
        val parts = raw.split('|')
        if (parts.size != 3) return null
        val attempts = parts[0].toIntOrNull() ?: return null
        val mtime = parts[1].toLongOrNull() ?: return null
        val nextAt = parts[2].toLongOrNull() ?: return null
        return Record(attempts, mtime, nextAt)
    }
}
