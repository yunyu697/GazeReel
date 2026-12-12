package com.gazereel.vr.render

import android.graphics.Bitmap
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.util.Log

/** GLSL ES 3.0 着色器。视频帧经 [VideoFrame] 拷成普通 2D 纹理后采样，采样器一律 `sampler2D`。 */
object Shaders {
    // `#version 300 es` 必须是着色器源码的**第一行**：Kotlin 三引号会在开头留下一个
    // 换行和缩进，严格一点的 GLES 驱动（模拟器 ANGLE/SwiftShader、部分 Adreno）
    // 会直接报 "must occur on the first line"，随后把 in/out 当成 ES 1.00 语法再报一串错。
    // 所有着色器统一 trimIndent()，这是 GL 规范层面的硬要求，不是驱动兼容兜底。
    val VIDEO_VERTEX = """
        #version 300 es
        in vec4 aPosition;
        in vec2 aTexCoord;
        uniform mat4 uMvp;
        uniform vec4 uEyeRegion;
        uniform float uContentZoom;
        out vec2 vUv;
        // 2.5.2-alpha11：圆角裁切要按**幕面**坐标算，不能按 vUv ——
        // vUv 已经被 uEyeRegion 切过一半，用它算等于左右眼各切一半的角。
        out vec2 vPlane;
        void main() {
            gl_Position = uMvp * aPosition;
            vPlane = aTexCoord;
            // 2.3.0：这里**不再有 uSTMatrix**。视频帧已经在上游被 [VideoFrame] 拷成普通纹理，
            // 且写进去的朝向就是画面坐标（v=0 底边）。几何 UV 因此可以逐位直接用：
            // 少一次矩阵就少一处「方向到底谁说了算」，真机上「上下反」正是这样来的。
            // 18:2x：内容远近感。围绕每半幅中心缩放采样范围（数字变焦）：
            // >1 拉近（少看一点、变大），<1 推远（多看一点、变小）。
            // 必须在 uEyeRegion 之前做，否则 SBS 会按整幅中心缩放、左右眼串幅。
            // clamp 到 0..1：片源没有「画面之外」的内容，越界采样会拉出条纹或黑边；
            // <1 档边缘会有极轻微拉伸，这是数字变焦的固有代价，别当成无损缩放。
            vec2 zoomed = clamp(
                (aTexCoord - vec2(0.5)) / uContentZoom + vec2(0.5),
                vec2(0.0), vec2(1.0)
            );
            vUv = vec2(zoomed.x * uEyeRegion.x + uEyeRegion.z,
                       zoomed.y * uEyeRegion.y + uEyeRegion.w);
        }
    """.trimIndent()

    val VIDEO_FRAGMENT = """
        #version 300 es
        precision mediump float;
        in vec2 vUv;
        in vec2 vPlane;
        uniform sampler2D uVideo;
        // PRD FR-12：戴镜状态下调节画面亮度，只作用于视频层，UI 文字保持原对比度。
        uniform float uBrightness;
        // 2.5.2-alpha11：幕面的圆角。稿 `GazeReel-界面.html` 第 98 行
        // `.win{...border-radius:46px}` 是 1280 宽窗口，46/1280 = 3.594%；
        // 这里换算成**米**再进来 —— 用米才能保证竖屏窄幕上也是正圆角，
        // 用 UV 比例会把角压成扁椭圆（弧长与半径不是一回事）。
        // uCornerR <= 0 表示不做裁切（球面 / 180 / 鱼眼没有幕面）。
        uniform float uCornerR;
        uniform vec2 uPlaneSize;
        // 2.5.2-alpha12：稿 `.win::after` 那条 1.6px 内描边
        // （`padding:1.6px` + 135deg 白色渐变 + 只留边框的 xor 蒙版）。
        // 同样按**米**进来：1.6 / 1280 = 0.125%，70° 16:9 幕宽时约 7.6 mm，
        // 屏上大约一个像素，靠 smoothstep 抗锯齿才不会断成虚线。
        uniform float uEdgeW;        // 描边宽度（米），0 表示不画
        uniform vec4 uEdgeStops;     // 四个停靠点的 alpha：0 / p1 / p2 / 1
        uniform vec2 uEdgePos;       // p1、p2 的位置（0..1）
        // 2.5.2-alpha13：稿 `.win::before` 顶部玻璃高光
        // （`height:140px` / 窗高 720 = 19.44%，暗 `.10 → .025 @46% → 透明`，
        //   亮 `.72 → .20 @46% → 透明`）。高度同样按**米**进来。
        // uGlowH = 0 表示不做；uGlowStops = (起点 alpha, 46% 处 alpha)。
        uniform float uGlowH;
        uniform vec2 uGlowStops;
        out vec4 fragColor;

        // 圆角矩形的有向距离（米，原点在幕心）。四角用同一半径，与稿一致。
        float roundDist(vec2 p, vec2 halfSize, float r) {
            vec2 q = abs(p) - (halfSize - vec2(r));
            return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
        }

        // 稿上的渐变只有四个停靠点，段内线性 —— 就按段内线性插，不做 gamma 修正：
        // CSS 的渐变也是按 sRGB 数值线性插的，这里跟着它。
        float edgeStop(float g, vec4 s, vec2 pos) {
            if (g <= pos.x) return mix(s.x, s.y, g / max(pos.x, 1e-4));
            if (g <= pos.y) return mix(s.y, s.z, (g - pos.x) / max(pos.y - pos.x, 1e-4));
            return mix(s.z, s.w, (g - pos.y) / max(1.0 - pos.y, 1e-4));
        }

        void main() {
            // PRD 6.1 第 4 条：每眼取对应半区。切半幅已经在顶点着色器里做完，
            // 这里直接采样，避免「在哪一层切」被写错两次。
            vec4 color = texture(uVideo, vUv);
            float a = 1.0;
            vec2 p = (vPlane - vec2(0.5)) * uPlaneSize;
            // alpha13：顶部玻璃高光。画在内描边之前 —— 稿里 `::before` 是 z-index35、
            // `::after` 是 40，描边压在高光之上，顺序反了会把边框那条亮线洗淡。
            if (uPlaneSize.x > 0.0 && uGlowH > 0.0) {
                float dy = uPlaneSize.y * 0.5 - p.y;   // 自幕顶向下的距离（米）
                float t = clamp(dy / uGlowH, 0.0, 1.0);
                // 停靠点 0 → 46% → 100%（透明），段内线性，与 CSS 同口径
                float ga = (t <= 0.46)
                    ? mix(uGlowStops.x, uGlowStops.y, t / 0.46)
                    : mix(uGlowStops.y, 0.0, (t - 0.46) / 0.54);
                color.rgb = mix(color.rgb, vec3(1.0), clamp(ga, 0.0, 1.0));
            }
            if (uPlaneSize.x > 0.0 && (uCornerR > 0.0 || uEdgeW > 0.0)) {
                float d = roundDist(p, uPlaneSize * 0.5, max(uCornerR, 0.0));
                if (uCornerR > 0.0) {
                    // 一个像素宽的过渡：VR 里这条边被放大 2 倍以上看过，硬切会出锯齿梯田。
                    float w = max(fwidth(d), 1e-5);
                    a = 1.0 - smoothstep(-w, w, d);
                }
                if (uEdgeW > 0.0) {
                    // 只在幕内侧一条 W 宽：d 从 0（正好在边上）到 -W（内界）。
                    // **不小于两个设备像素**：稿的 1.6px 是 1280 宽窗口里的，按比例落到
                    // 本机幕面（约 827 设备像素宽）只有 1.03 像素，正好压在圆角那层
                    // 一像素抗锯齿上 —— 实测那一行像素与内侧一像素**完全一致**（描边被吃掉）。
                    // 用 fwidth 把"一像素"换算成米，取两像素宽，既保住发丝观感，又不至于
                    // 在真机高 ppd 屏上粗成一道白框。
                    float px = max(fwidth(d), 1e-5);
                    float W = max(uEdgeW, px * 2.0);
                    float cover = smoothstep(0.0, 1.0, clamp(1.0 + d / W, 0.0, 1.0));
                    // 135deg：稿上是「左上暗 → 右下亮」，所以按 (x - y) 的对角投影推进。
                    // 注意不能直接写 0.5 + x/W + y/H —— 那样只在一条轴上变化，
                    // 左上角会停在中段，稿上最亮的那一头就丢了。
                    float g = clamp(0.5 + 0.5 * (p.x / uPlaneSize.x - p.y / uPlaneSize.y), 0.0, 1.0);
                    float s = edgeStop(g, uEdgeStops, uEdgePos) * cover;
                    color.rgb = mix(color.rgb, vec3(1.0), clamp(s, 0.0, 1.0));
                }
            }
            fragColor = vec4(color.rgb * uBrightness, color.a * a);
        }
    """.trimIndent()

    /**
     * 2.3.0：外部纹理 → 普通 2D 纹理的拷贝通道（[VideoFrame] 用）。
     *
     * 全工程只剩这一处出现 `uSTMatrix` 与 `samplerExternalOES`。作用是把解码器缓冲的
     * 「裁剪 + 行序」一次性折进画面坐标，之后谁都不再关心 ST 矩阵。
     * 顶点就是裁剪空间的整屏四边形，`aTexCoord` 的 v=0 落在画面底边。
     */
    val BLIT_VERTEX = """
        #version 300 es
        in vec4 aPosition;
        in vec2 aTexCoord;
        out vec2 vUv;
        void main() {
            gl_Position = aPosition;
            vUv = aTexCoord;
        }
    """.trimIndent()

    val BLIT_FRAGMENT = """
        #version 300 es
        #extension GL_OES_EGL_image_external : require
        precision mediump float;
        in vec2 vUv;
        uniform samplerExternalOES uExternal;
        uniform mat4 uSTMatrix;
        out vec4 fragColor;
        void main() {
            // 唯一一次 ST 变换：把画面坐标映射到解码器缓冲坐标。
            vec2 st = (uSTMatrix * vec4(vUv, 0.0, 1.0)).xy;
            fragColor = texture(uExternal, st);
        }
    """.trimIndent()

    /**
     * 同一条拷贝片元着色器，只换 external 扩展的声明写法。
     *
     * GLSL ES 3.00 规范要求 `GL_OES_EGL_image_external_essl3`，但不少驱动也接受
     * 2.0 时代的 `GL_OES_EGL_image_external`；反过来也有只认前者的机型。
     * 两种都准备着，编译失败就换下一种——比让用户看到一页错误好。
     */
    val BLIT_FRAGMENT_VARIANTS: List<String> = listOf(
        BLIT_FRAGMENT.replace(
            "#extension GL_OES_EGL_image_external : require",
            "#extension GL_OES_EGL_image_external_essl3 : require"
        ),
        BLIT_FRAGMENT
    )

    /**
     * 全屏三角形。不带 VBO / 不带属性：三个顶点由 `gl_VertexID` 现算，
     * 只用来跑「读一张纹理、写一张小纹理」的后期 pass（模糊的 H / V 两趟）。
     */
    val FULLSCREEN_VERTEX = """
        #version 300 es
        out vec2 vUv;
        void main() {
            vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
            vUv = p;
            gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
        }
    """.trimIndent()

    /**
     * 可分离高斯的一趟（9 tap）。权重是 σ≈1.69·step 的离散高斯：
     * 0.227 / 0.1945 / 0.1218 / 0.0540 / 0.0162，和为 1。
     * 两趟（H、V）跑两次 = σ 再乘 √2 —— 用迭代换更大的核，比一次拉 15 tap 便宜。
     */
    val BLUR_FRAGMENT = """
        #version 300 es
        precision mediump float;
        in vec2 vUv;
        uniform sampler2D uSrc;
        uniform vec2 uStep;
        out vec4 fragColor;
        void main() {
            vec4 c = texture(uSrc, vUv) * 0.2270;
            c += (texture(uSrc, vUv + uStep) + texture(uSrc, vUv - uStep)) * 0.1945;
            vec2 s2 = uStep * 2.0;
            c += (texture(uSrc, vUv + s2) + texture(uSrc, vUv - s2)) * 0.1218;
            vec2 s3 = uStep * 3.0;
            c += (texture(uSrc, vUv + s3) + texture(uSrc, vUv - s3)) * 0.0540;
            vec2 s4 = uStep * 4.0;
            c += (texture(uSrc, vUv + s4) + texture(uSrc, vUv - s4)) * 0.0162;
            fragColor = c;
        }
    """.trimIndent()

    /**
     * 玻璃背板：把模糊后的帧缓冲按**面板圆角矩形**贴回去（CSS `backdrop-filter` 语义）。
     *
     * 为什么在 GL 里做而不是在 Canvas 里：面板背后的东西是三维场景（厅 / 全景 / 视频），
     * 位图阶段根本拿不到它。之前 `GlassBackdrop` 用视频缩略图放大来「假装模糊」，
     * 片库和设置页背后是全景，没有视频帧，于是那两页照样是清晰背景透上来。
     *
     * 遮罩用画布像素空间算（`uRect` 就是面板在 1024×512 画布里的 l/t/r/b），
     * 边缘 1px 内做 0.5-δ 的软过渡，避免圆角一圈出现阶梯。
     */
    val PANEL_BLUR_FRAGMENT = """
        #version 300 es
        precision mediump float;
        in vec2 vUv;
        uniform sampler2D uBlur;
        uniform vec2 uEyeOrigin;
        uniform vec2 uEyeSize;
        uniform vec2 uCanvas;
        uniform vec4 uRect;
        uniform float uRadius;
        uniform float uAlpha;
        uniform float uSaturate;
        uniform float uDiagTint;
        out vec4 fragColor;

        // 2.5.2-alpha23：**遮罩与面板用同一个半径的正圆弧**。
        //   面板的形状是 `VisionShape.path`：切点距边缘 r、角是半径 r 的圆弧。
        //   这里就按圆角矩形的 SDF 算，r 直接取 uRadius（= 面板 radius × 画布缩放），
        //   两边几何完全一致，遮罩不会盖到弧线外面 —— 之前用 1.28 外扩的超椭圆时，
        //   遮罩比面板大一圈，被模糊的暗部从圆角外侧透出来，就是「圆角外的黑直角」。
        float sdRoundRect(vec2 p, vec4 r, float rad) {
            vec2 halfSize = (r.zw - r.xy) * 0.5;
            vec2 c = r.xy + halfSize;
            vec2 d = abs(p - c) - halfSize + vec2(rad);
            return length(max(d, 0.0)) + min(max(d.x, d.y), 0.0) - rad;
        }

        void main() {
            vec2 px = vUv * uCanvas;
            float s = sdRoundRect(px, uRect, uRadius);
            float m = clamp(0.5 - s, 0.0, 1.0);
            if (m <= 0.001) discard;
            vec2 uv = (gl_FragCoord.xy - uEyeOrigin) / uEyeSize;
            vec4 b = texture(uBlur, uv);
            // uDiagTint=1 时整块遮罩涂成品红：只为证明「遮罩画到了哪儿」，
            // 用来区分「pass 没画」和「模糊纹理是空的」这两种都表现为「没变化」的故障。
            if (uDiagTint > 0.5) { fragColor = vec4(1.0, 0.0, 1.0, 1.0); return; }
            // 设计稿是 `blur(34px) saturate(1.45)`：模糊之后还要把背景的饱和度抬一档，
            // 少了这一步玻璃会偏灰（背板本身是中性色，压过之后整个面板发闷）。
            float l = dot(b.rgb, vec3(0.2126, 0.7152, 0.0722));
            b.rgb = clamp(mix(vec3(l), b.rgb, uSaturate), 0.0, 1.0);
            fragColor = vec4(b.rgb, m * uAlpha);
        }
    """.trimIndent()

    /**
     * 2.5.2-alpha23：**等视角直出**（取证专用）。
     *
     * SDK 的桶形畸变网格是给镜片做预补偿的：屏幕上那圈「弯」是**预变形**，
     * 透过镜片看回来才是直的。也就是说 `screencap` 拿到的帧天生就是弯的 ——
     * 拿它判断「圆角圆不圆、底边平不平」在物理上就不成立。
     *
     * 这条通道跳过畸变网格，把两眼画面按原样各贴到半屏。出来的就是**透过镜片
     * 应该看到的样子**，也才是可以拿去和稿面对图的画面。只作为取证开关存在，
     * 发版默认关闭（关闭时仍走 SDK 畸变，真机体验不变）。
     */
    val FLAT_FRAGMENT = """
        #version 300 es
        precision mediump float;
        in vec2 vUv;
        uniform sampler2D uSrc;
        uniform vec4 uRect;
        out vec4 fragColor;
        void main() {
            vec2 uv = uRect.xy + vUv * (uRect.zw - uRect.xy);
            fragColor = texture(uSrc, uv);
        }
    """.trimIndent()

    val UI_VERTEX = """
        #version 300 es
        in vec4 aPosition;
        in vec2 aTexCoord;
        uniform mat4 uMvp;
        out vec2 vUv;
        void main() {
            gl_Position = uMvp * aPosition;
            vUv = aTexCoord;
        }
    """.trimIndent()

    val UI_FRAGMENT = """
        #version 300 es
        precision mediump float;
        in vec2 vUv;
        uniform sampler2D uUi;
        out vec4 fragColor;
        void main() {
            // UI 四边形顶部顶点使用 v=0，Bitmap 首行对应 t=0，方向一致无需翻转。
            vec4 color = texture(uUi, vUv);
            if (color.a < 0.01) discard;
            fragColor = color;
        }
    """.trimIndent()

}

class GlProgram(vertexSource: String, fragmentSource: String) {
    val id: Int = GlUtils.createProgram(vertexSource, fragmentSource)
    fun use() = GLES20.glUseProgram(id)
    fun attrib(name: String): Int = GLES20.glGetAttribLocation(id, name)
    fun uniform(name: String): Int = GLES20.glGetUniformLocation(id, name)

    companion object {
        /** 视频程序：2.3.0 起是纯 `sampler2D`，没有扩展变体，编译不过就是真错。 */
        fun video(): GlProgram = GlProgram(Shaders.VIDEO_VERTEX, Shaders.VIDEO_FRAGMENT)

        /** 拷贝程序：片元着色器按扩展名写法逐个试，第一个能编译链接的就用它。 */
        fun blit(): GlProgram {
            var last: Throwable? = null
            for (fragment in Shaders.BLIT_FRAGMENT_VARIANTS) {
                try {
                    return GlProgram(Shaders.BLIT_VERTEX, fragment)
                } catch (t: Throwable) {
                    last = t
                }
            }
            throw last ?: IllegalStateException("拷贝着色器编译失败")
        }

        /** 可分离高斯的一趟（全屏三角形，无顶点缓冲）。 */
        fun blur(): GlProgram = GlProgram(Shaders.FULLSCREEN_VERTEX, Shaders.BLUR_FRAGMENT)

        /** 玻璃背板：模糊纹理 + 面板圆角遮罩。 */
        fun panelBlur(): GlProgram =
            GlProgram(Shaders.UI_VERTEX, Shaders.PANEL_BLUR_FRAGMENT)

        /** 取证用等视角直出：全屏三角形 + 原样采样（跳过畸变）。 */
        fun flat(): GlProgram = GlProgram(Shaders.FULLSCREEN_VERTEX, Shaders.FLAT_FRAGMENT)
    }
}

object GlUtils {
    private const val TAG = "CardboardVr.GL"

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "shader compile: ${GLES20.glGetShaderInfoLog(shader)}")
            GLES20.glDeleteShader(shader)
            error("Shader 编译失败")
        }
        return shader
    }

    fun createProgram(vertexSource: String, fragmentSource: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vs)
        GLES20.glAttachShader(program, fs)
        GLES20.glLinkProgram(program)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "program link: ${GLES20.glGetProgramInfoLog(program)}")
            error("GL 程序链接失败")
        }
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        return program
    }

    fun createExternalTexture(): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, ids[0])
        GLES20.glTexParameterf(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR.toFloat()
        )
        GLES20.glTexParameterf(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR.toFloat()
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE
        )
        return ids[0]
    }

    fun createUiTexture(width: Int, height: Int): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
        )
        return ids[0]
    }

    fun uploadBitmap(textureId: Int, bitmap: Bitmap) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bitmap)
    }

    fun checkError(tag: String) {
        val error = GLES20.glGetError()
        if (error != GLES20.GL_NO_ERROR) Log.e(TAG, "$tag: GL error 0x${error.toString(16)}")
    }
}
