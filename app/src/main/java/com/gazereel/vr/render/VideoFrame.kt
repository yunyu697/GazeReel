package com.gazereel.vr.render

import android.opengl.GLES11Ext
import android.opengl.GLES20
import com.gazereel.vr.data.RunLog

/**
 * 2.3.0：把解码器给的**外部纹理**（`GL_TEXTURE_EXTERNAL_OES`）每帧拷进一张**普通 2D 纹理**，
 * 之后整条视频链路只认 `sampler2D`。
 *
 * ## 为什么值得多这一次拷贝
 *
 * 外部纹理不能 `glTexImage2D`、不能 mipmap、不能 `glReadPixels`，而且它的采样坐标要经过
 * `SurfaceTexture.getTransformMatrix()` 那个 4×4 —— 那张矩阵把「裁剪 + 缓冲行序」两件事
 * 混在一起，谁也说不出它的 v 到底朝哪。工程里只要还有第二处采样外部纹理，就得**各自**
 * 猜一次方向，历史上「真机上下反」正是这样来的：几何按 v 向上建，ST 矩阵又翻一次，
 * 两者对冲时看不出来，换一种片源（裁剪不同、行序不同）就翻过来。
 *
 * 现在方向只在一个地方定义：**本类写进 FBO 时，纹理的 v=0 就是画面底边、u=0 是左边**，
 * 与 `ProjectionMesh` 的几何 UV、`uiQuad` 的位图 UV 完全同一套约定。视频着色器里
 * 不再有矩阵、不再有翻转开关，采样点等于几何 UV 本身。
 *
 * ## 等价性（这条是这次改造的正确性依据）
 *
 * 旧路径：`texel = texture(uExternal, ST * uv)`，其中 `uv` 是几何 UV 经每眼区域裁切后的值。
 * 新路径：本类先把 `ST * uv` 的结果写进 2D 纹理（即 `frame(uv) = texture(uExternal, ST*uv)`），
 * 视频着色器再 `texture(frame, uv)`。两式逐点相同 —— 只多一次重采样，
 * 不改变任何一处 UV 的含义，所以「画面位置 / 每眼半幅 / 内容缩放 / 鱼眼反算」全部零回归。
 *
 * ## 代价（如实记录，不美化）
 *
 * 多一张 RGBA 纹理 + 每帧一次全屏绘制。8K SBS（7680×3840）就是 **118 MB**，
 * 4K SBS 是 29.5 MB。真机上这是内存与带宽的净支出，换来的是视频链路只剩一种纹理、
 * 一个坐标约定。超预算或超 `GL_MAX_TEXTURE_SIZE` 时**等比缩到上限**而不是放弃拷贝：
 * UV 是归一化的，缩尺寸只掉清晰度、不改几何，比「黑屏」和「另开一条旁路」都好。
 */
class VideoFrame {

    /** 供视频着色器采样的普通 2D 纹理；0 表示还没分配。 */
    var textureId = 0
        private set

    /** 实际分配的像素尺寸（可能小于片源，见类注释的缩放策略）。 */
    var allocWidth = 0
        private set
    var allocHeight = 0
        private set

    private var framebuffer = 0
    private var sourceWidth = 0
    private var sourceHeight = 0
    private var program: GlProgram? = null
    private var quad: ProjectionMesh.Geometry? = null
    private var loggedAlloc = false

    /**
     * 片源尺寸变了（换片 / 同一片子换了轨道）就按新尺寸重分配。
     * 必须在 GL 线程调用。
     */
    fun ensureSize(width: Int, height: Int): Boolean {
        if (width <= 0 || height <= 0) return false
        if (width == sourceWidth && height == sourceHeight && textureId != 0) return true
        release()
        val (w, h) = planAllocation(width, height)
        if (w <= 0 || h <= 0) return false

        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        // 裁到边缘而不是重复：越界采样宁可重复边缘像素，也不能把对面那条边卷回来。
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
        )
        textureId = ids[0]

        val fbo = IntArray(1)
        GLES20.glGenFramebuffers(1, fbo, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[0])
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D, textureId, 0
        )
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            // 纹理尺寸超过驱动上限时就是这里失败 —— 失败要立刻拆干净，
            // 否则下一帧会拿着不完整的 FBO 继续画，屏幕上只剩黑。
            RunLog.append("gl", "帧纹理 FBO 不完整 0x${status.toString(16)}（${w}×$h）")
            release()
            return false
        }
        framebuffer = fbo[0]
        sourceWidth = width
        sourceHeight = height
        allocWidth = w
        allocHeight = h
        if (!loggedAlloc) {
            loggedAlloc = true
            val mb = "%.1f".format(java.util.Locale.US, w * h * 4f / 1024f / 1024f)
            RunLog.append(
                "gl",
                "帧纹理 ${w}×$h（片源 ${width}×$height，$mb MB）" +
                    if (w != width || h != height) " · 已等比缩到驱动上限" else ""
            )
        }
        return true
    }

    /**
     * 每帧一次：把外部纹理按 ST 矩阵写进 [textureId]。必须在 GL 线程、`updateTexImage` 之后调用。
     *
     * 写进去的朝向就是画面坐标（v=0 底边），与几何 UV 同一套约定 —— 这是本类存在的全部理由。
     */
    fun blit(externalTextureId: Int, stMatrix: FloatArray) {
        if (textureId == 0 || framebuffer == 0) return
        val prog = program ?: GlProgram.blit().also { program = it }
        val geometry = quad ?: ProjectionMesh().screenQuad().also { quad = it }

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffer)
        GLES20.glViewport(0, 0, allocWidth, allocHeight)
        // 拷贝是覆盖写：混合开着会让新帧和上一帧的半透明边缘叠在一起，时间一长边缘发灰。
        GLES20.glDisable(GLES20.GL_BLEND)
        prog.use()
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, externalTextureId)
        GLES20.glUniform1i(prog.uniform("uExternal"), 0)
        GLES20.glUniformMatrix4fv(prog.uniform("uSTMatrix"), 1, false, stMatrix, 0)

        val posLoc = prog.attrib("aPosition")
        val uvLoc = prog.attrib("aTexCoord")
        val buffer = geometry.vertices
        buffer.position(0)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 3, GLES20.GL_FLOAT, false, STRIDE, buffer)
        buffer.position(3)
        GLES20.glEnableVertexAttribArray(uvLoc)
        GLES20.glVertexAttribPointer(uvLoc, 2, GLES20.GL_FLOAT, false, STRIDE, buffer)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, geometry.vertexCount)
        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisableVertexAttribArray(uvLoc)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glEnable(GLES20.GL_BLEND)
    }

    /**
     * 分配尺寸。两条硬约束（任一超出都会让 `glTexImage2D`/FBO 直接失败）：
     * 单边不超过 `GL_MAX_TEXTURE_SIZE`，总量不超过 [BUDGET_BYTES]。
     * 按同一比例缩，长宽比保持不变，所以 UV 的含义一点没动。
     */
    private fun planAllocation(width: Int, height: Int): Pair<Int, Int> {
        val maxTex = maxTextureSize()
        var scale = 1.0
        if (width > maxTex || height > maxTex) {
            scale = minOf(scale, maxTex.toDouble() / maxOf(width, height))
        }
        val bytes = width.toDouble() * height * 4
        if (bytes > BUDGET_BYTES) scale = minOf(scale, Math.sqrt(BUDGET_BYTES / bytes))
        val w = (width * scale).toInt().coerceAtLeast(2)
        val h = (height * scale).toInt().coerceAtLeast(2)
        return w to h
    }

    private fun maxTextureSize(): Int {
        val max = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, max, 0)
        return if (max[0] in 1024..16384) max[0] else 4096
    }

    /**
     * GL 上下文重建时用：**不发任何 GL 调用**，只把 id 忘掉。
     * 旧上下文里的 FBO / 纹理随上下文一起没了，拿旧 id 去 delete 只会得到一堆 GL 错误，
     * 下一帧按新尺寸重新分配即可。
     */
    fun forget() {
        framebuffer = 0
        textureId = 0
        sourceWidth = 0
        sourceHeight = 0
        allocWidth = 0
        allocHeight = 0
        loggedAlloc = false
    }

    /** GL 线程上释放；GL 上下文重建时也必须调（旧 id 已随上下文失效）。 */
    fun release() {
        if (framebuffer != 0) {
            runCatching { GLES20.glDeleteFramebuffers(1, intArrayOf(framebuffer), 0) }
            framebuffer = 0
        }
        if (textureId != 0) {
            runCatching { GLES20.glDeleteTextures(1, intArrayOf(textureId), 0) }
            textureId = 0
        }
        sourceWidth = 0
        sourceHeight = 0
        allocWidth = 0
        allocHeight = 0
        loggedAlloc = false
    }

    private companion object {
        const val STRIDE = 5 * 4

        /**
         * 单张帧纹理的上限。8K SBS 是 118 MB，留够；再往上（16K）就不该在手机上解，
         * 真解出来也该先缩 —— 与其 OOM 崩掉，不如降一档清晰度把片子放出来。
         */
        const val BUDGET_BYTES = 160.0 * 1024 * 1024
    }
}
