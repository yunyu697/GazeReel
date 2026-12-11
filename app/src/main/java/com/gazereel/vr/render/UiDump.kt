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

    fun maybeSave(bitmap: Bitmap) {
        val file = target ?: return
        if (SystemClock.elapsedRealtime() < dueAt) return
        target = null
        val res = runCatching {
            file.parentFile?.mkdirs()
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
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
}
