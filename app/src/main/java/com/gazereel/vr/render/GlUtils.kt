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

    /**
     * alpha3 / 15:0x 场景层：带法线的 Lambert。
     *
     * 顶点只有世界坐标里的 pos / normal / color，没有模型矩阵 —— 房间就是世界本身，
     * 所以 mvp 只负责 view × projection。法线因此也不需要法线矩阵（单位变换）。
     * 同样的理由：`uLightDir` 是**世界空间**方向，不随头动，光才「钉在房间里」。
     */
    val SCENE_VERTEX = """
        #version 300 es
        in vec4 aPosition;
        in vec3 aNormal;
        in float aMat;
        uniform mat4 uMvp;
        out vec3 vNormal;
        out vec3 vWorld;
        out float vMat;
        void main() {
            gl_Position = uMvp * aPosition;
            vNormal = aNormal;
            vWorld = aPosition.xyz;
            vMat = aMat;
        }
    """.trimIndent()

    /**
     * 16:5x 影院的场景片元：程序化材质 + Cook-Torrance。
     *
     * 三条约束写在前面：
     * 1. **不采任何贴图**。木纹、布纹、丝绒全部用 hash 噪声现场生成，所以没有
     *    资产、没有 mipmap、没有采样器，GL 侧只有两个 uniform。
     * 2. **不做伽马转换**。视频层是外部纹理（sRGB 直接采样），场景若再转一次就会
     *    比画面亮一截，两者拼在一起会看出「房间比电影亮」这种假。
     * 3. 噪声只叠 3 个 octave。每眼 1328×1220，房间占屏幕比例不小，fbm 的开销是
     *    这条链路里最贵的一项，4 个 octave 在中端机就会掉帧。
     */
    val SCENE_FRAGMENT = """
        #version 300 es
        precision highp float;

        in vec3 vNormal;
        in vec3 vWorld;
        in float vMat;

        uniform vec3 uLightDir;
        uniform float uLuma;
        /** alpha14：播放时的环境压暗系数（1.0 不压，0.40 压暗）。 */
        uniform float uDim;

        out vec4 fragColor;

        const float PI = 3.14159265;

        float hash21(vec2 p) {
            p = fract(p * vec2(123.34, 456.21));
            p += dot(p, p + 45.32);
            return fract(p.x * p.y);
        }

        float vnoise(vec2 p) {
            vec2 i = floor(p);
            vec2 f = fract(p);
            f = f * f * (3.0 - 2.0 * f);
            float a = hash21(i);
            float b = hash21(i + vec2(1.0, 0.0));
            float c = hash21(i + vec2(0.0, 1.0));
            float d = hash21(i + vec2(1.0, 1.0));
            return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
        }

        float fbm(vec2 p) {
            float s = 0.0;
            float a = 0.5;
            for (int i = 0; i < 3; i++) {
                s += a * vnoise(p);
                p *= 2.03;
                a *= 0.5;
            }
            return s;
        }

        float dGGX(float NoH, float a) {
            float a2 = a * a;
            float d = NoH * NoH * (a2 - 1.0) + 1.0;
            return a2 / (PI * d * d + 1e-6);
        }

        float gSmith(float NoV, float NoL, float k) {
            float gv = NoV / (NoV * (1.0 - k) + k);
            float gl = NoL / (NoL * (1.0 - k) + k);
            return gv * gl;
        }

        vec3 fresnel(float VoH, vec3 f0) {
            return f0 + (1.0 - f0) * pow(1.0 - VoH, 5.0);
        }

        void main() {
            vec3 N = normalize(vNormal);
            vec3 V = normalize(-vWorld);
            vec3 L = normalize(uLightDir);
            vec3 H = normalize(L + V);

            vec3 albedo;
            float rough;
            float metal = 0.0;

            if (vMat < 0.5) {
                // 木地板：0.5 米宽的板条 + 纵向年轮 + 板缝压暗 + 每块板轻微色差
                float plankIdx = floor(vWorld.x * 2.0 + 0.5);
                float seam = smoothstep(0.0, 0.06, abs(fract(vWorld.x * 2.0 + 0.5) - 0.5));
                float grain = fbm(vec2(vWorld.x * 0.6, vWorld.z * 1.0));
                float streak = fbm(vec2(vWorld.x * 5.0, vWorld.z * 0.10));
                vec3 wood = mix(vec3(0.085, 0.048, 0.030), vec3(0.190, 0.115, 0.070), grain);
                wood *= 0.75 + 0.45 * streak;
                wood *= mix(0.55, 1.0, seam);
                wood *= 0.92 + 0.16 * hash21(vec2(plankIdx, 7.0));
                albedo = wood;
                rough = 0.42;
            } else if (vMat < 1.5) {
                // 墙面：深蓝灰吸音布，细密织纹 + 大块色斑
                float weave = vnoise(vec2(vWorld.x * 90.0 + vWorld.z * 90.0, vWorld.y * 90.0));
                float blotch = fbm(vec2(vWorld.x * 0.7 + vWorld.z * 0.7, vWorld.y * 0.7));
                albedo = vec3(0.058, 0.062, 0.072) * (0.86 + 0.28 * weave) * (0.90 + 0.20 * blotch);
                rough = 0.92;
            } else if (vMat < 2.5) {
                // 天花：更暗、更糙，几乎不反光
                float n2 = fbm(vec2(vWorld.x * 0.5, vWorld.z * 0.5));
                albedo = vec3(0.040, 0.040, 0.044) * (0.9 + 0.2 * n2);
                rough = 0.97;
            } else if (vMat < 3.5) {
                // 幕框丝绒：深红，绒面起伏；掠射时有一点点高光，正是丝绒的特征
                float nap = fbm(vec2(vWorld.x * 12.0, vWorld.y * 12.0));
                albedo = mix(vec3(0.085, 0.016, 0.020), vec3(0.150, 0.030, 0.036), nap);
                rough = 0.78;
            } else if (vMat < 6.5) {
                // ── alpha14：暗室（4 墙毡 / 5 地毯）与天台湿地面（6） ──────────
                // 暗室的设计意图是「除幕以外几乎没有东西」：墙与地都在近黑区间，
                // 只留一点粗糙起伏，靠幕的反射把轮廓勾出来。
                if (vMat < 4.5) {
                    float felt = fbm(vec2(vWorld.x * 3.0 + vWorld.z * 3.0, vWorld.y * 4.0));
                    // alpha14 实测修正：第一版给 0.026，叠上 0.40 的播放压暗后整间房
                    // 直接掉进纯黑（0.007 线性 ≈ 2/255），与曲面幕的暗场分不出来。
                    // 抬到 0.055 —— 静止时约 13/255，是一间「关灯的屋」，仍不是灰墙。
                    albedo = vec3(0.055, 0.056, 0.060) * (0.82 + 0.36 * felt);
                    rough = 0.97;
                } else if (vMat < 5.5) {
                    float pile = vnoise(vec2(vWorld.x * 40.0, vWorld.z * 40.0));
                    albedo = vec3(0.040, 0.038, 0.042) * (0.86 + 0.28 * pile);
                    rough = 0.99;
                } else {
                    // 湿混凝土：比干混凝土暗一档，粗糙度压到 0.34 —— 夜里的水膜
                    // 会把天空与城市灯反成一片很淡的光，这是天台「有室外感」的关键。
                    float pool = fbm(vec2(vWorld.x * 0.45, vWorld.z * 0.45));
                    float grain = vnoise(vec2(vWorld.x * 18.0, vWorld.z * 18.0));
                    albedo = vec3(0.075, 0.077, 0.085) * (0.80 + 0.30 * grain) * (0.85 + 0.30 * pool);
                    rough = mix(0.62, 0.26, smoothstep(0.35, 0.75, pool));
                }
            } else if (vMat < 7.5) {
                // ── 夜空：不参与光照，直接给色 ─────────────────────────────
                // 按视线方向的高度做三段渐变（天顶近黑 / 中段深蓝 / 地平线带城市光晕），
                // 再叠一层稀疏星点。星点用方向格 hash，转头时会跟着动，不是贴在屏幕上。
                vec3 dir = normalize(vWorld);
                float h = clamp(dir.y, -1.0, 1.0);
                vec3 zenith = vec3(0.006, 0.008, 0.016);
                vec3 mid = vec3(0.016, 0.022, 0.042);
                vec3 horizon = vec3(0.085, 0.062, 0.058);
                vec3 sky = mix(horizon, mid, smoothstep(-0.02, 0.28, h));
                sky = mix(sky, zenith, smoothstep(0.22, 0.85, h));
                // 星：只在 h > 0.12，格 220×220，四分之三的格为空
                vec2 sp = vec2(atan(dir.z, dir.x) * 220.0, h * 220.0);
                vec2 cell = floor(sp);
                float pick = hash21(cell);
                vec2 f = fract(sp);
                float star = 0.0;
                if (pick > 0.74) {
                    vec2 c = vec2(hash21(cell + 3.1), hash21(cell + 7.7)) * 0.7 + 0.15;
                    float d = length(f - c);
                    star = smoothstep(0.16, 0.0, d) * (0.35 + 0.65 * hash21(cell + 11.3));
                }
                vec3 col = sky + vec3(0.85, 0.88, 1.0) * star * smoothstep(0.12, 0.35, h) * 0.55;
                fragColor = vec4(col * uDim, 1.0);
                return;
            } else if (vMat < 8.5) {
                // ── 城市剪影：深色体块 + 稀疏暖窗 ──────────────────────────
                // 窗格按世界坐标量化到 1.4m × 1.1m，hash 决定亮不亮；
                // 只让一部分亮，整片才不会变成圣诞树。
                vec2 w = vec2(atan(vWorld.z, vWorld.x) * 34.0, vWorld.y * 1.6);
                vec2 wc = floor(w);
                vec2 wf = fract(w);
                float lit = step(0.72, hash21(wc));
                float inside = step(0.22, wf.x) * step(wf.x, 0.78) * step(0.34, wf.y) * step(wf.y, 0.86);
                vec3 base = vec3(0.010, 0.012, 0.020);
                vec3 win = vec3(0.62, 0.40, 0.18) * (0.5 + 0.5 * hash21(wc + 5.0));
                fragColor = vec4((base + win * lit * inside * 0.55) * uDim, 1.0);
                return;
            } else if (vMat < 9.5) {
                // 女儿墙：干混凝土，粗糙，比湿地面亮一点点
                float n3 = fbm(vec2(vWorld.x * 1.2 + vWorld.z * 1.2, vWorld.y * 1.2));
                albedo = vec3(0.055, 0.055, 0.058) * (0.82 + 0.34 * n3);
                rough = 0.88;
            } else {
                // 深色钢：幕架与立柱，金属感来自低 albedo + 低粗糙度
                albedo = vec3(0.030, 0.031, 0.034);
                rough = 0.38;
                metal = 0.55;
            }

            float NoL = max(dot(N, L), 0.0);
            float NoV = max(dot(N, V), 1e-4);
            float NoH = max(dot(N, H), 0.0);
            float VoH = max(dot(V, H), 0.0);

            float a = max(rough * rough, 0.002);
            float D = dGGX(NoH, a);
            float k = (rough + 1.0) * (rough + 1.0) / 8.0;
            float G = gSmith(NoV, NoL, k);
            vec3 F0 = mix(vec3(0.04), albedo, metal);
            vec3 F = fresnel(VoH, F0);

            vec3 spec = (D * G * F) / (4.0 * NoV * NoL + 1e-4);
            vec3 kd = (vec3(1.0) - F) * (1.0 - metal);
            vec3 direct = (kd * albedo / PI + spec) * NoL;

            // 银幕的间接光：强度跟着当前画面亮度走，面朝银幕的面吃得多。
            // 「画面亮整个厅跟着亮」是影院最直观的一条，也是用户能立刻察觉的细节。
            float facing = max(dot(N, normalize(vec3(0.0, 0.10, 1.0))), 0.0);
            vec3 bounce = albedo * uLuma * (0.55 + 0.45 * facing) * 0.90;

            // 环境光极暗：真实影院关灯后也不是纯黑，总有一点点。
            vec3 ambient = albedo * 0.055;

            // 距离衰减：房间跨度 17 米，不衰减的话所有墙一个亮度，又回到「纸盒」。
            float dist = length(vWorld);
            float atten = 1.0 / (1.0 + 0.012 * dist * dist);

            vec3 color = (direct + bounce) * atten + ambient;
            // alpha14：播放时把整个环境压暗（0.40），让幕自己发光；暂停/开控制台回到 1.0。
            fragColor = vec4(color * uDim, 1.0);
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
