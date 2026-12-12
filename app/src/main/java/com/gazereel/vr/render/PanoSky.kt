package com.gazereel.vr.render

import android.content.res.AssetManager
import android.graphics.BitmapFactory
import android.opengl.GLES20
import android.opengl.GLUtils
import android.util.Log
import com.gazereel.vr.data.RunLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 2.5.2-alpha13：**环境 = 一张全景**。
 *
 * 之前三档房间是程序化几何（影院 / 暗室 / 天台由 SceneRoom 现搭）。2026-12-08
 * 实机反馈把这条路判死：「只有全景和起居室能看，其余的不是一片糊就是很丑，
 * 太假、没有沉浸感」。程序化房间没有贴图、没有实时间接光，墙面是解析出来的
 * 渐变色，贴着纸盒看只有塑料味；而同一台机器上两张摄影全景被用户直接认可。
 *
 * 所以四档全部改成**摄影全景**：每一档就是一张等距圆柱图，幕直接浮在图上。
 *
 * [pano] 是该档固定铺的图；`-1` = 不固定，用用户在「全景图」卡里选的那张
 * （只有「全景」档如此 —— 它本来就是给用户换图的那一档）。
 */
enum class Environment(val label: String, val pano: Int) {
    CINEMA("影院", 1),
    DARK_ROOM("暗室", 3),
    ROOFTOP("夜露天台", 2),
    PANO("全景", -1);

    companion object {
        fun of(index: Int): Environment = entries[index.coerceIn(0, entries.lastIndex)]

        /** 这一档实际铺哪张全景；`-1` 落到用户选的那张。 */
        fun panoFor(env: Environment, panoIndex: Int): Int =
            if (env.pano < 0) panoIndex else env.pano
    }
}

/**
 * 2.5.1-alpha28：**360° 全景环境底**。
 *
 * 环境原来是三套程序化几何（影院 / 暗室 / 天台），都在「搭一个房间」。这一档不再
 * 搭房间，改成在相机中心套一个半径 6 m 的内翻球，把一张等距圆柱投影（equirect）
 * 的全景图贴上去 —— 用户转到哪儿，看到的就是那张图对应的方位。
 *
 * ## 为什么是球、不是全屏四边形
 *
 * 全屏四边形要拿 `inverse(viewProjection)` 反算视线方向，投影矩阵一改（每只眼不同），
 * 反算矩阵就得跟着重算，还要处理透视除法。球体走的是「顶点位置本身就是方向」，
 * 只用同一份 mvp，眼位差（IPD）与投影参数变化都不用另写一版。半径 6 m 仍在幕（70° 时约 2.8 m）之后，
 * 又落在 SDK 每眼投影的远平面之内。
 *
 * ## 采样约定（改之前先看这条，方向错了会整体转 90°）
 *
 * 相机默认朝 -Z。等距圆柱图的中心（u=0.5）必须落在正前方，于是
 * `u = atan(z, x) / 2π + 0.75`（正前方 (0,0,-1) → atan2 = -π/2 → u = 0.5），
 * `v = 0.5 - asin(y) / π`（图的上沿是天顶）。
 *
 * ## 状态
 *
 * 只画一层底：不开深度测试、不写深度、关背面剔除（球是内翻的，剔除会把整张图剔没），
 * 画完立刻把状态还回去，别让后面的场景/视频/UI 继承。
 */
class PanoSky(private val assets: AssetManager) {

    private var program: GlProgram? = null
    private var mesh: FloatBuffer? = null
    private var vertexCount = 0
    private var textureId = 0
    private var textureTried = false
    /** 当前贴图对应的 [PANOS] 序号；换图时整张重建，不做双纹理缓存（一张 2048×1024 约 8 MB）。 */
    private var textureIndex = -1
    /** 亮暗两版各自一张贴图：切外观就是换图，不是给同一张图调参数。 */
    private var textureLight = false
    /** 首帧提交只写一条日志：每帧写会把 run_log 刷爆。 */
    private var logged = false
    /** 首帧：确认「pano 到底有没有在画、取的是哪张图」。之前日志埋在 ensureTexture 里，看不到这条。 */
    private var firstFrameLogged = false

    /** 编译/贴图失败就不再每帧重试 —— 每帧失败一次会把主循环拖垮。 */
    @Volatile
    private var disabled = false

    /**
     * @param mvp 与场景共用那份（view * projection）。球的半径足够大，眼位平移可以忽略。
     * @param dim 环境压暗系数，与场景同一条：播放中 0.40、暂停 1.0。
     * @param index 选哪一张内置全景（[PANOS] 序号，越界夹回 0）。
     */
    fun draw(mvp: FloatArray, dim: Float = 1f, index: Int = 0, light: Boolean = false) {
        if (disabled) return
        val p = ensureProgram() ?: return
        val tex = ensureTexture(index, light)
        if (!firstFrameLogged) {
            firstFrameLogged = true
            android.util.Log.w("PANO", "draw index=$index light=$light asset=" + assetName(index, light) + " tex=$tex")
        }
        if (tex == 0) return
        val buf = mesh ?: buildMesh().also { mesh = it }

        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(false)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glDisable(GLES20.GL_BLEND)

        p.use()
        GLES20.glUniformMatrix4fv(p.uniform("uMvp"), 1, false, mvp, 0)
        GLES20.glUniform1f(p.uniform("uDim"), dim.coerceIn(0.05f, 1f))
        // 同一张图，两档调光：日间提亮 + 略暖，夜间压暗 + 略冷 + 提对比。
        // 不换图 —— 场景几何/视角完全一致，只有曝光与色温不同。
        GLES20.glUniform1f(p.uniform("uLookMix"), if (light) 1f else 0f)
        // 地平线偏移（弧度）：采样纬度整体平移，见 Pano.horizonPitchDeg。
        GLES20.glUniform1f(
            p.uniform("uHorizon"),
            Math.toRadians(PANOS[textureIndex.coerceIn(0, PANOS.lastIndex)].horizonPitchDeg.toDouble()).toFloat()
        )
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glUniform1i(p.uniform("uPano"), 0)

        val loc = p.attrib("aPosition")
        buf.position(0)
        GLES20.glEnableVertexAttribArray(loc)
        GLES20.glVertexAttribPointer(loc, 3, GLES20.GL_FLOAT, false, 12, buf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vertexCount)
        GLES20.glDisableVertexAttribArray(loc)
        if (!logged) {
            logged = true
            RunLog.append(
                "scene",
                "[全景] 首帧提交 · ${PANOS[textureIndex.coerceIn(0, PANOS.lastIndex)].label} " +
                    "tex=$tex 顶点=$vertexCount 半径=${R}m dim=$dim " +
                    "glErr=" + GLES20.glGetError()
            )
        }

        GLES20.glDepthMask(true)
    }

    fun release() {
        program = null
        mesh = null
        vertexCount = 0
        if (textureId != 0) {
            runCatching { GLES20.glDeleteTextures(1, intArrayOf(textureId), 0) }
            textureId = 0
        }
        textureTried = false
        textureIndex = -1
        disabled = false
    }

    private fun ensureProgram(): GlProgram? {
        program?.let { return it }
        return runCatching { GlProgram(VERTEX, FRAGMENT) }.getOrElse {
            disabled = true
            Log.w(TAG, "全景着色器编译失败", it)
            RunLog.append("scene", "[全景] 着色器编译失败：${it.message}")
            null
        }
    }

    private fun ensureTexture(index: Int, light: Boolean = false): Int {
        val want = index.coerceIn(0, PANOS.lastIndex)
        // 缓存键必须是「序号 + 亮暗」两个维度。2.5.2-alpha21 这里只比序号，
        // 切档时 textureId 已存在就直接返回，于是「档位切了、图没换」——
        // 日志打的是目标资产名（assetName），贴图却是上一次那张，看着像换成功。
        if (textureId != 0 && textureIndex == want && textureLight == light) return textureId
        // 换图：旧纹理必须先删，否则每切一次就漏一张 8 MB 的贴图。
        if (textureId != 0) {
            runCatching { GLES20.glDeleteTextures(1, intArrayOf(textureId), 0) }
            textureId = 0
        }
        textureTried = false
        textureIndex = want
        // 漏这行就会每帧都判成「亮暗不一致」→ 每帧重解一张 2048 位图（卡顿且看不出切图）。
        textureLight = light
        textureTried = true
        // 换图后允许再写一条首帧日志：切图没有日志就只能靠肉眼，和 alpha28 的黑屏一样难查。
        logged = false
        // 关键：要解的是「这一档该用的那张」。此前写死 PANOS[want].asset，
        // 于是日间档也永远加载夜间图，只靠日志和档位状态骗过了所有判断。
        val asset = PANOS[want].assetFor(light)
        return runCatching {
            val bitmap = assets.open(asset).use { BitmapFactory.decodeStream(it) }
            if (bitmap == null) {
                RunLog.append("scene", "[全景] 资产 $asset 解码失败")
                return 0
            }
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            // REPEAT 横 / CLAMP 纵：u 是经度，接缝必须能回卷；v 过了两极就不该再取。
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
            GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
            bitmap.recycle()
            textureId = ids[0]
            RunLog.append("scene", "[全景] 资产就绪 ${ids[0]} · ${PANOS[want].label}（$asset）")
            android.util.Log.w("PANO", "load=$asset light=$light")
            ids[0]
        }.getOrElse {
            disabled = true
            RunLog.append("scene", "[全景] 贴图失败：${it.message}")
            0
        }
    }

    /** 经纬球：64 × 32 段已经够 —— 半径 6 m、贴图 2048 宽，段数再多也只是浪费顶点。 */
    private fun buildMesh(): FloatBuffer {
        val ring = 64
        val seg = 32
        val data = ArrayList<Float>(ring * seg * 18)
        fun at(ix: Int, iy: Int): FloatArray {
            val u = ix.toFloat() / ring * PI.toFloat() * 2f
            val v = iy.toFloat() / seg * PI.toFloat()
            val y = cos(v)
            val r = sin(v)
            return floatArrayOf(
                R * r * cos(u),
                R * y,
                R * r * sin(u)
            )
        }
        for (iy in 0 until seg) {
            for (ix in 0 until ring) {
                val a = at(ix, iy)
                val b = at(ix + 1, iy)
                val c = at(ix + 1, iy + 1)
                val d = at(ix, iy + 1)
                // 内翻：三角形绕序反过来，正面朝球心。
                data.addAll(a.toList()); data.addAll(c.toList()); data.addAll(b.toList())
                data.addAll(a.toList()); data.addAll(d.toList()); data.addAll(c.toList())
            }
        }
        vertexCount = data.size / 3
        val buffer = ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        data.forEach { buffer.put(it) }
        buffer.position(0)
        return buffer
    }

    companion object {
        private const val TAG = "PanoSky"

        /**
         * 一张内置全景：资产路径 + 设置页上给用户看的名字（名字只在这里写一份）。
         *
         * [horizonPitchDeg] 是**这张图自己**的「地平线偏移」，单位度，抬头为正：
         * 生成/实拍的等距圆柱图，相机地平线未必正好落在图心（v=0.5）。放映厅那张
         * 的墙底（地面与墙的交线）在图心**下方** 7.8°，照原样映射进 VR，就会
         * 出现「银幕看着像立在地上」—— 因为摄像机眼位比图心高。
         * 渲染时把采样纬度整体平移这个角度，地平线就回到视线高度，与
         * `ProjectionMesh.screenCenterY = 0`（画面以眼睛为心）对上。
         */
        data class Pano(
            val asset: String,
            val label: String,
            val assetLight: String = asset,
            val horizonPitchDeg: Float = 0f
        ) {
    /**
     * 亮/暗两版取哪一张。visionOS 的做法是同一处场景各画一张，切外观就换图；
     * 这里先把槽位留好：`assetDark` 缺省等于 `asset`，等真正的暗色版图落进 assets
     * 之后只改表里的第三个参数，切换逻辑不用再动。
     */
    fun assetFor(light: Boolean): String = if (light) assetLight else asset
}

        /**
         * 2.5.1-alpha29：**内置全景图清单**（不做用户上传）。
         *
         * 2.5.2-alpha13 起「放映厅」这一张换成 4096×2048 的实拍空场厅（老的 pano_360 太虚，
         * 实机被判「糊」）；四张都是等距圆柱 2:1，规格统一，只有分辨率不强制一致。
         * 一张是 alpha28 之前就生成过的起居厅（原图 4096×2048 在
         * `output/design-compare/GazeReel-环境全景-4096x2048.jpg`，这里按同一规格重采样）。
         * 序号即 `VrSettings.panoIndex` 的存档值，所以**顺序默认只往后加**。
         * 2.5.2-alpha2 例外一次：设计稿 `.env` 背景是**起居厅**（`output/parity/design-env-dark.jpg`
         * 就是从稿里解出来的那张 1920×1080），默认环境必须跟稿一致，于是把起居厅提到第 0 位。
         * 旧安装里存下的 `pano_index=0` 因此从「影院厅」变成「起居厅」—— 这是有意的：
         * 它跟的是「默认背景长什么样」，不是「第几张图」。
         */
        val PANOS = arrayOf(
            Pano("pano/pano_lounge_night.jpg", "起居厅", assetLight = "pano/pano_lounge_day.jpg"),
            // 2.5.2-alpha13：影院档换成实拍空场放映厅（4096×2048，已做水平接缝融合 + 两极羽化）。
            // 旧的 pano_360.jpg 是最早那张虚焦棕色厅，实机被判「糊」，只留档不铺。
            // 2.5.2-alpha27：放映厅那张的地平线比图心低 7.8°，声明出来由着色器
            // 平移采样纬度把它抬回去（否则银幕看着像立在地面/座椅上）。其余三张
            // 是程序化生成、地平线天然在图心，偏移留 0。
            Pano("pano/pano_cinema_dim.jpg", "放映厅", assetLight = "pano/pano_cinema_lit.jpg",
                horizonPitchDeg = 7.8f),
            Pano("pano/pano_rooftop_night.jpg", "天台", assetLight = "pano/pano_rooftop_day.jpg"),
            Pano("pano/pano_dark.jpg", "暗室")
        )

        /** 主用图；`ASSET` 保留给旧的引用点，指向清单第 0 张。 */
        const val ASSET = "pano/pano_lounge.jpg"

        /** 某档在某明暗下会用哪张资产（只读表，不碰 GL）。 */
        fun assetName(index: Int, light: Boolean): String =
            PANOS[index.coerceIn(0, PANOS.lastIndex)].assetFor(light)

        fun labelOf(index: Int): String = PANOS[index.coerceIn(0, PANOS.lastIndex)].label
        fun count(): Int = PANOS.size

        /**
         * 2.5.2-alpha13：**「全景图」卡能换的只有前两张**（起居厅 / 放映厅）。
         *
         * 后两张（夜露天台 / 暗室）是「影院 / 暗室 / 夜露天台」三档固定铺的图 ——
         * 让那两张也出现在「全景」档的轮换里，只会出现「全景档选到暗室、而暗室档
         * 又是同一张」这种自相矛盾的组合。换背景仍只有一处入口，集合不该混。
         */
        const val PICK_COUNT = 2

        fun pickIndexOf(index: Int): Int = index.coerceIn(0, PICK_COUNT - 1)

        /**
         * 2.5.2-alpha14：**背景选项表 —— 一次直选，不再「点一下换下一个」**。
         *
         * 用户的判断：「环境卡按档分本来就是个很蠢的设计，应该列出所有的让用户直接选
         * 想要的」。原设计里「环境」四档 + 「全景图」两张图各是一张循环卡，想回某一档
         * 要点 3~5 次，而且卡上只写当前值，用户不知道总共几档。
         *
         * 对用户来说这本来就是同一件事 ——「换背景」。所以合成一张表。
         *
         * **为什么只有四格、且没有「影院」**：alpha13 把影院档的固定图换成了
         * pano_cinema（放映厅那张实拍）。若两格都留，用户会看到「影院」和「放映厅」
         * 选了之后画面一模一样 —— 两个名字、一个结果，比原来循环卡更费解。
         * 所以影院档并入「放映厅」这一格（`backdropOf` 里把 CINEMA 映射过去），
         * 表里只留四种**看起来确实不同**的背景。`pano = -1` 表示不动用户选的图。
         */
        fun backdrops(): List<Triple<String, Environment, Int>> = listOf(
            Triple("起居厅", Environment.PANO, 0),
            Triple("放映厅", Environment.PANO, 1),
            Triple("夜露天台", Environment.ROOFTOP, -1),
            Triple("暗室", Environment.DARK_ROOM, -1)
        )

        /**
         * 当前背景在选项表里的下标；存档值落不到表里时退回 0（起居厅），不崩。
         *
         * 影院档固定铺的就是放映厅那张图，所以它落在「放映厅」格上 —— 用户从这里
         * 看到的画面与切之前完全一致，不会出现「点了没反应」的错觉。
         */
        fun backdropOf(env: Environment, panoIndex: Int): Int {
            val list = backdrops()
            val exact = when (env) {
                Environment.PANO -> list.indexOfFirst { it.second == env && it.third == pickIndexOf(panoIndex) }
                Environment.CINEMA -> list.indexOfFirst { it.second == Environment.PANO && it.third == 1 }
                else -> list.indexOfFirst { it.second == env }
            }
            return if (exact < 0) 0 else exact
        }

        /**
         * 球半径 6 m。**不能随手写 100**：官方 SDK 的每眼投影矩阵远平面没有 100 m，
         * 半径超出远平面时整颗球会被裁掉，画面表现是「什么都没画」，日志里一个错都没有
         * （alpha28 首版就是 100 m，白拍了两轮）。6 m 仍在 70° 幕（约 2.8 m）之后，
         * 又稳落在远平面之内。
         */
        private const val R = 6f

        private const val VERTEX = """
            uniform mat4 uMvp;
            attribute vec3 aPosition;
            varying vec3 vDir;
            void main() {
                vDir = aPosition;
                gl_Position = uMvp * vec4(aPosition, 1.0);
            }
        """

        private const val FRAGMENT = """
            precision mediump float;
            uniform sampler2D uPano;
            uniform float uDim;
            uniform float uLookMix;   // 0 = 夜间档，1 = 日间档
            uniform float uHorizon;   // 地平线偏移（弧度）：采样纬度整体平移
            varying vec3 vDir;
            void main() {
                vec3 d = normalize(vDir);
                // 正前方 -Z 必须落在图心 u=0.5，见类注释里的约定。
                float u = atan(d.z, d.x) * 0.15915494 + 0.75;
                // 纬度 = 视线仰角 + 这张图的地平线偏移；夹到 ±90° 免得过极点回卷。
                float lat = clamp(asin(clamp(d.y, -1.0, 1.0)) + uHorizon, -1.5707963, 1.5707963);
                float v = 0.5 - lat * 0.31830989;
                vec3 c = clamp(texture2D(uPano, vec2(u, v)).rgb, 0.0, 1.0);
                // 只改光，不改图：gamma 抬对比、expo 调亮度、tint 调色温。
                float gamma = mix(1.14, 0.94, uLookMix);
                float expo = mix(0.74, 1.20, uLookMix);
                vec3 tint = mix(vec3(0.93, 0.97, 1.10), vec3(1.07, 1.02, 0.95), uLookMix);
                vec3 g = pow(c, vec3(gamma)) * expo * tint;
                gl_FragColor = vec4(clamp(g, 0.0, 1.0) * uDim, 1.0);
            }
        """
    }
}









