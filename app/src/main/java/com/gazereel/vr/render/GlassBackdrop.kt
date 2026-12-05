package com.gazereel.vr.render

import android.graphics.Bitmap
import android.opengl.GLES20
import com.gazereel.vr.core.eyeTextureRegion
import com.gazereel.vr.core.Eye
import com.gazereel.vr.core.VrFormat

/**
 * 玻璃背板：把当前视频画面缩成一张极小的位图，交给 [VrUiLayer] 当「玻璃后面那层」。
 *
 * **为什么是这个做法**：visionOS 的 Material 是「背景模糊 + 半透明色」。本项目
 * 的 UI 画在一张独立 Bitmap 上（每帧自己清空重画），拿不到视频像素，所以之前
 * 只能把面板做成 97% 不透明——透 13% 时视频的格子线会清清楚楚穿上来，形成一道
 * 一道脏条纹，比不透还难看。
 *
 * 现在每 8 帧把视频纹理降采样到 96×48 读回成位图。UI 侧把它放大画在面板的圆角
 * 路径里，双线性插值本身就是一次强模糊，再叠 86% 的面色 —— 背后有颜色、没有细节，
 * 正是「隔着一层磨砂玻璃」该有的样子。
 *
 * **为什么不在 GL 里做全屏模糊**：本层走 Cardboard SDK 的畸变合成器，眼睛目标
 * 是它内部的 FBO，拿不到 handle，没法做「读回-模糊-写回」；自己再开一张与眼靶
 * 同尺寸的 FBO 每帧多做两遍全屏 pass，在 2656×1220×2 上的代价比这张 96×48 的
 * 缩略图高两个数量级，而视觉结果在 VR 里几乎分辨不出。
 *
 * 读回是同步的（glReadPixels 会 flush），所以只在内容变化且间隔够久时抓一次：
 * 静止画面完全跳过，播放时 8 帧一次，单次约 12KB。
 */
class GlassBackdrop {

    companion object {
        /**
         * 抓帧尺寸。192×96 是「整幅抓 + 每个面板自己裁」这个架构下的最低可用值。
         *
         * 控制台只占画布 74%×52%，换算到 180° 画面上是 45.9°×17.5°。96×48 时这块
         * 只分到 **24×5 个 texel** —— 放大到 760×268，一个 texel 铺 32×54 像素，
         * 5 点平均之后连「这里有根网格线」都认不出，透出来的就是一层均匀灰雾。
         * 用户的原话是「怪怪的」，实测放大图确认问题不在位置（网格走向已经连续），
         * 就在信息量被抽干。
         *
         * 192×96 让面板拿到 49×9 texel，读回 73KB。软件 GL 上 30 帧一次是 ANR 阈值
         * 附近，所以 [INTERVAL_SOFT] 同步放宽到 40 帧，摊到每帧 1.8KB —— 比当年
         * 8 帧 × 18KB（= 2.25KB/帧）那次事故还低，且那次炸的是读回频率不是体积。
         */
        const val W = 192
        const val H = 96

        /**
         * 抓取间隔（帧）。两档，`setup()` 时按 `GL_RENDERER` 选：
         *
         * - 真机 GPU **10 帧**（20fps 下 0.5 秒、60fps 下 0.16 秒）：背板跟得上摇镜，
         *   读回在硬件管线上只是多一次 fence，实测代价可忽略。
         * - 软件渲染（SwiftShader / llvmpipe / 模拟器自带 GLES）**30 帧**：
         *   `glReadPixels` 会让 CPU 等整条管线排空，8 帧一次就把帧率压到个位数并
         *   触发 ANR（`Input dispatching timed out`）；30 帧是这台模拟器上验过的安全值。
         */
        const val INTERVAL_GPU = 10
        const val INTERVAL_SOFT = 40

        /**
         * 取视频画面的比例。**必须是 1.0**。
         *
         * 原来这里是 0.42，只抓画面正中的 42%，理由是「面板约占视野中心 50°×28°」。
         * 那个假设只在「面板正好在视野中央」时成立；实际控制台在画布 y 240..508
         * （H=512 的下半部），卡片、按钮又各在各的位置。于是面板里透出来的是画面
         * **中央**的内容，而面板本身在下方 —— 内容整体错位。纯色/渐变的测试片上
         * 看不出来，换成网格片立刻穿帮（用户原话「半透明区域的画面和视频画面对不上」）。
         *
         * 现在抓整幅，由 [VisionShape.drawGlass] 按每个面板自己的 rect 去裁切。
         */
        private const val CROP = 1.0f
    }

    private var fbo = 0
    private var colorTex = 0
    private var program: GlProgram? = null
    private var vertices = 0
    private var frames = 0

    /** 本机实际的抓帧间隔，`setup()` 里按渲染器定一次。 */
    private var interval = INTERVAL_SOFT

    /** 最近一次抓到的缩略图；分配失败或还没有帧时为 null。 */
    var bitmap: Bitmap? = null
        private set

    private val pixels = IntArray(W * H)
    private val rgba = java.nio.ByteBuffer.allocateDirect(W * H * 4)
        .order(java.nio.ByteOrder.nativeOrder())

    fun setup() {
        release()
        interval = pickInterval()
        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        colorTex = tex[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, colorTex)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, W, H, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
        )
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        val f = IntArray(1)
        GLES20.glGenFramebuffers(1, f, 0)
        fbo = f[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D, colorTex, 0
        )
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            // 驱动不支持 RGBA8 离屏靶：退回「没有背板」，玻璃自己仍然成立，只是不透。
            release()
            return
        }

        program = GlProgram(Shader.SHADER_VERT, Shader.SHADER_FRAG)
        vertices = buildQuad()
        if (bitmap == null) bitmap = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
    }

    /**
     * 是硬件 GL 还是软件光栅。`GL_RENDERER` 在模拟器上是 `Android Emulator OpenGL ES
     * Translator (Google, SwiftShader)`、在无加速容器里是 `llvmpipe` / `softpipe`。
     * 认不出来时按软件渲染保守处理 —— 抓帧慢一档只是背板更新迟一点，抓帧太快是会 ANR 的。
     */
    private fun pickInterval(): Int {
        val renderer = (GLES20.glGetString(GLES20.GL_RENDERER) ?: "").lowercase()
        val soft = renderer.contains("swiftshader") || renderer.contains("software") ||
            renderer.contains("llvmpipe") || renderer.contains("softpipe")
        val picked = if (soft) INTERVAL_SOFT else INTERVAL_GPU
        // 真机验收时 `adb logcat -s GlassBackdrop` 就能确认走了哪一档，
        // 否则「玻璃后面的色块不动」会被误判成背板没生效。
        android.util.Log.i(
            "GlassBackdrop",
            "renderer=${GLES20.glGetString(GLES20.GL_RENDERER)} interval=${picked}f"
        )
        return picked
    }

    /**
     * 每帧调用；内部自己按 [INTERVAL_FRAMES] 节流。
     *
     * @param videoTex 视频的 2D 纹理，0 表示没有画面
     * @param format 当前片源格式，用来取「左眼那半幅」的中心区域
     */
    fun update(videoTex: Int, format: VrFormat) {
        if (program == null || videoTex == 0) return
        frames++
        if (frames % interval != 0) return

        val region = format.eyeTextureRegion(Eye.LEFT)
        val inset = (1f - CROP) / 2f
        val u0 = region.xOffset + region.xScale * inset
        val u1 = region.xOffset + region.xScale * (1f - inset)
        val v0 = region.yOffset + region.yScale * inset
        val v1 = region.yOffset + region.yScale * (1f - inset)

        val prog = program ?: return
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glViewport(0, 0, W, H)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        prog.use()
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, videoTex)
        GLES20.glUniform1i(prog.uniform("uVideo"), 0)
        GLES20.glUniform4f(prog.uniform("uWindow"), u0, v0, u1, v1)
        // 十字 5 点采样的步长：整幅的 **2%**（≈3.6°）。
        //
        // 这一条和分辨率是绑在一起的。96×48 那版必须给到 6%（10.8°），因为 5 个点
        // 之间要跨过十几个 texel 才看得出「糊」；现在 192×96 的 texel 只有 0.94°，
        // 6% 就是跨 12 个 texel、总跨度 21.6°，比控制台的高度（17.5°）还大 ——
        // 5 点平均直接退化成整块均值，网格又变成一片雾。
        // 2% = 3.8 texel 间距、总跨度 7.2°，是「贴着一层磨砂玻璃」该有的半径。
        // 步长可真机热调（GlassTune），release 包恒为 2%。
        val step = GlassTune.step ?: 0.02f
        // v 方向乘 2：缩略图是 192×96，1 个 texel 在 v 上等于 2 个 texel 的屏幕距离，
        // 不补偿的话上下模糊半径只有左右的一半，十字会变成扁的。
        GLES20.glUniform2f(prog.uniform("uStep"), step, step * 2f)

        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vertices)
        val posLoc = prog.attrib("aPos")
        val uvLoc = prog.attrib("aUv")
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 16, 0)
        GLES20.glEnableVertexAttribArray(uvLoc)
        GLES20.glVertexAttribPointer(uvLoc, 2, GLES20.GL_FLOAT, false, 16, 8)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisableVertexAttribArray(uvLoc)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)

        rgba.position(0)
        GLES20.glReadPixels(0, 0, W, H, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, rgba)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glEnable(GLES20.GL_BLEND)

        val bmp = bitmap ?: return
        // glReadPixels 给的是 RGBA，Android 位图要 ARGB；顺手做一次竖直翻转
        // （GL 原点在左下，画布原点在左上），省掉 UI 侧再翻一次。
        rgba.position(0)
        for (y in 0 until H) {
            val srcRow = (H - 1 - y) * W * 4
            for (x in 0 until W) {
                val i = srcRow + x * 4
                val r = rgba.get(i).toInt() and 0xFF
                val g = rgba.get(i + 1).toInt() and 0xFF
                val b = rgba.get(i + 2).toInt() and 0xFF
                pixels[y * W + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        bmp.setPixels(pixels, 0, W, 0, 0, W, H)
    }

    fun release() {
        if (fbo != 0) {
            GLES20.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
            fbo = 0
        }
        if (colorTex != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(colorTex), 0)
            colorTex = 0
        }
        if (vertices != 0) {
            GLES20.glDeleteBuffers(1, intArrayOf(vertices), 0)
            vertices = 0
        }
        program = null
    }

    private fun buildQuad(): Int {
        // 两个三角形拼成铺满 NDC 的矩形；位置与 uv 交错，stride 16。
        val data = floatArrayOf(
            -1f, -1f, 0f, 1f,
            1f, -1f, 1f, 1f,
            -1f, 1f, 0f, 0f,
            1f, 1f, 1f, 0f
        )
        val buf = java.nio.ByteBuffer.allocateDirect(data.size * 4)
            .order(java.nio.ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(data)
        buf.position(0)
        val ids = IntArray(1)
        GLES20.glGenBuffers(1, ids, 0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, ids[0])
        GLES20.glBufferData(
            GLES20.GL_ARRAY_BUFFER, data.size * 4, buf, GLES20.GL_STATIC_DRAW
        )
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        return ids[0]
    }

    private object Shader {
        const val SHADER_VERT = """
            attribute vec2 aPos;
            attribute vec2 aUv;
            varying vec2 vUv;
            void main() {
                vUv = aUv;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """

        const val SHADER_FRAG = """
            precision mediump float;
            varying vec2 vUv;
            uniform sampler2D uVideo;
            uniform vec4 uWindow;
            uniform vec2 uStep;
            void main() {
                vec2 t = uWindow.xy + vUv * (uWindow.zw - uWindow.xy);
                // 十字 5 点：中心 28%、上下左右各 18%。核内和 = 1，亮度不漂。
                vec3 c = texture2D(uVideo, t).rgb * 0.28;
                c += texture2D(uVideo, t + vec2(uStep.x, 0.0)).rgb * 0.18;
                c += texture2D(uVideo, t - vec2(uStep.x, 0.0)).rgb * 0.18;
                c += texture2D(uVideo, t + vec2(0.0, uStep.y)).rgb * 0.18;
                c += texture2D(uVideo, t - vec2(0.0, uStep.y)).rgb * 0.18;
                gl_FragColor = vec4(c, 1.0);
            }
        """
    }
}
