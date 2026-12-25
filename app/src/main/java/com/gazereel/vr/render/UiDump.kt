package com.gazereel.vr.render

import android.graphics.Bitmap
import android.os.SystemClock
import java.io.File
import java.io.FileOutputStream

/**
 * 调试开关：把 UI 画布（1024×512 逻辑 @2x，即 2048×1024 位图）原样落盘。
 *
 * 为什么要它：VR 截图经过 Cardboard 桶形预畸变，量出来的卡片边界会随位置外扩，
 * 拿它跟设计稿对数值永远对不准。设计稿是平面的，要逐像素核对只能比对"平面的
 * UI 画布"本身——本类就是那条通道。
 *
 * 只在 `am start … --ez dumpui true` 启动时生效，正常启动不碰磁盘。
 * 从启动起延后 [delayMs] 才落盘：上膛提示（"戴稳了？"）会独占整屏，
 * 太早落盘拍到的是那张卡而不是片库。
 */
object UiDump {

    @Volatile
    private var target: File? = null

    @Volatile
    private var dueAt = 0L

    fun arm(file: File, delayMs: Long = 15_000L) {
        target = file
        dueAt = SystemClock.elapsedRealtime() + delayMs
    }

    fun active(): Boolean = target != null

    // ---- 瞳距浮条专用通道 ----
    // 按时间落盘拍不到浮条：浮条的 alpha = fade(剩余时间) × revealK(出场进度)，
    // 早一秒是 revealK≈0、晚一秒是 fade=0，两头都是全透明帧（9 kB 的空 PNG）。
    // 所以改成「等浮条自己报可见」——由 drawIpdCapsule 每帧回传 alpha，够亮就落一次。
    @Volatile
    private var ipdFile: File? = null

    @Volatile
    private var awaitingIpd = false

    fun armIpdVisible(file: File) {
        ipdFile = file
        awaitingIpd = true
        target = null
    }

    fun onIpdAlpha(alpha: Int) {
        if (!awaitingIpd) return
        if (alpha < 200) return
        val f = ipdFile ?: return
        awaitingIpd = false
        target = f
        dueAt = 0L
    }

    /**
     * 落盘用的底。UI 位图是 `eraseColor(TRANSPARENT)` 的全透明层（[VrUiLayer.render] 972 行），
     * 真机上它是叠在 GL 场景（`glClearColor(0,0,0,1)`）上混合出来的。直接存透明 PNG 的话，
     * 看图器一律按白底预览，**60% 透明的面板会把白透成灰**，量出来的板色比真机亮三倍，
     * 菜单与板面的差也被压平——12-19 那轮就是照这个假读数把菜单面提到了 #4A4D54。
     * 所以落盘前先合成到影院暗部这一档，取的是眼镜里看到的观感。
     */
    private const val BACKING = 0xFF101216.toInt()

    /**
     * 落盘 PNG 的同时要写的命中区（**画布像素**，与 PNG 同一坐标系）。
     *
     * 2.9.3 起挂上：文字是否落在行中线上、行高/内距是不是真按令牌排的，只能拿设计坐标
     * 去量。截图上目测会反复出现「差 1–2px 算不算偏」的口水，而命中区是代码里的真值，
     * 换算到画布像素之后，一张 PNG + 一个 JSON 就能把每一行的矩形与墨迹对齐对上。
     */
    @Volatile
    var canvasRects: (() -> Map<String, android.graphics.RectF>)? = null

    fun maybeSave(bitmap: Bitmap) {
        val file = target ?: return
        if (SystemClock.elapsedRealtime() < dueAt) return
        target = null
        val res = runCatching {
            file.parentFile?.mkdirs()
            val flat = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(flat)
            canvas.drawColor(BACKING)
            canvas.drawBitmap(bitmap, 0f, 0f, null)
            FileOutputStream(file).use { out ->
                flat.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            flat.recycle()
            // 命中区快照：同一帧、同一坐标系的 JSON，给「居中/行高」这类读数用。
            val rects = canvasRects?.invoke()
            if (rects != null) {
                val json = File(file.parentFile, "ui-dump.json")
                FileOutputStream(json).use { out ->
                    out.write(rectsJson(rects).toByteArray(Charsets.UTF_8))
                }
            }
        }
        // 取证通道也要能被观测：落盘失败走 runCatching 静默，外面只会看到"文件没更新"。
        android.util.Log.w(
            "GZPROOF",
            "dump " + (if (res.isSuccess) "ok" else "FAIL " + res.exceptionOrNull()) +
                " " + file.absolutePath + " " + bitmap.width + "x" + bitmap.height +
                " len=" + file.length()
        )
    }

    /** 命中区 → JSON 数组（id + 四边，画布像素，保留 1 位小数）。 */
    private fun rectsJson(rects: Map<String, android.graphics.RectF>): String {
        val sb = StringBuilder("[")
        var first = true
        for ((id, r) in rects.toSortedMap()) {
            if (!first) sb.append(',')
            first = false
            sb.append("{\"id\":\"").append(id)
                .append("\",\"l\":").append(round1(r.left))
                .append(",\"t\":").append(round1(r.top))
                .append(",\"r\":").append(round1(r.right))
                .append(",\"b\":").append(round1(r.bottom))
                .append('}')
        }
        return sb.append(']').toString()
    }

    private fun round1(v: Float): String =
        java.lang.String.format(java.util.Locale.US, "%.1f", v)
}
