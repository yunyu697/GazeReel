package com.gazereel.vr.player

import android.content.Context
import android.media.AudioManager
import android.media.Spatializer
import android.os.Build
import com.gazereel.vr.data.RunLog

/**
 * 2.5.1-alpha15：**固定声场的空间音频**（visionOS 功能清单第 4 条）。
 *
 * 范围口径（用户已接受）：只做固定声场 —— 把立体声摊到头部坐标系的正前方，
 * **不追头**。纸盒没有 6DoF，装假头追只会让声场跟着手机抖动一起晃；
 * 不接管解码、不改音轨、不做 HRTF 参数。
 *
 * ## 为什么不是「调 Spatializer.setEnabled」
 *
 * 这一轮先按直觉写了 `AudioManager.getSpatializer().setEnabled(true)`，编译直接红：
 * 公开 SDK（android-35 的 `android.jar`）里 `Spatializer` 只有
 * `isAvailable / isEnabled / isHeadTrackerAvailable / getImmersiveAudioLevel /
 * canBeSpatialized` 五个读接口与两个监听器，**没有 `setEnabled`，
 * 也没有 `getSupportedSpatializationModes`** —— 它们是 system API，
 * 普通应用不可调（`javap` 实测，见台账 alpha15 条）。
 *
 * 应用唯一能表达的是**这条音频要不要被空间化**：
 * `AudioAttributes.setSpatializationBehavior(AUTO | NEVER)`。
 * 系统再结合自身开关（`isEnabled()`）与输出设备决定最终有没有声场。
 * 所以本类的开关只改我们声明的行为，从不谎称「已经把系统打开了」。
 *
 * 生效前提（缺一不可，日志逐条写清）：
 * 1. Android 13（API 33）及以上；
 * 2. `isAvailable()` —— 模拟器恒为假；
 * 3. 用户没有把系统的空间音频开关关掉（`isEnabled()`，只读）；
 * 4. 音频属性是 `USAGE_MEDIA + CONTENT_TYPE_MOVIE`（见 [attributes]）。
 */
object SpatialAudio {

    /** 设备/系统是否具备空间化能力（`Spatializer.isAvailable()`）。 */
    @Volatile
    var available: Boolean = false
        private set

    /** 系统层面是否已开启空间音频（只读；应用改不了，只能读出来说实话）。 */
    @Volatile
    var systemEnabled: Boolean = false
        private set

    /** 系统的沉浸度（0=无 / 1=多声道 / 2=其他），仅用于日志与设置页副标题。 */
    @Volatile
    var immersiveLevel: Int = 0
        private set

    @Volatile
    private var logged = false

    private fun spatializer(context: Context): Spatializer? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        return runCatching { am.spatializer }.getOrNull()
    }

    /** 启动时读一次能力。只在主线程调用；失败一律按「不支持」处理，不抛。 */
    fun refresh(context: Context) {
        val sp = spatializer(context)
        available = sp?.isAvailable == true
        systemEnabled = runCatching { sp?.isEnabled == true }.getOrDefault(false)
        immersiveLevel = runCatching { sp?.immersiveAudioLevel ?: 0 }.getOrDefault(0)
        if (!logged) {
            logged = true
            RunLog.append(context, "audio", "空间音频能力 · " + describe())
        }
    }

    /**
     * 播放器要声明的音频属性。
     *
     * `want = true` → `AUTO`：告诉系统「这段音频可以空间化」；
     * `want = false` → `NEVER`：明确不要，避免用户关了开关、系统还在摊声场。
     *
     * `USAGE_MEDIA + CONTENT_TYPE_MOVIE` 不是可选项：系统只对「媒体 + 电影」这一组
     * 做空间化，属性不对时开了 AUTO 也不会生效。
     *
     * 必须用 **Media3 的** AudioAttributes（`ExoPlayer.setAudioAttributes` 只收它），
     * 不是平台那个同名类 —— 两个类都叫 AudioAttributes，弄混了是编译期报错，
     * 但注释里必须写清，否则下次又会顺手 import 错的。
     */
    fun attributes(want: Boolean): androidx.media3.common.AudioAttributes =
        androidx.media3.common.AudioAttributes.Builder()
            .setUsage(androidx.media3.common.C.USAGE_MEDIA)
            .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE)
            .setSpatializationBehavior(
                if (want) androidx.media3.common.C.SPATIALIZATION_BEHAVIOR_AUTO
                else androidx.media3.common.C.SPATIALIZATION_BEHAVIOR_NEVER
            )
            .build()

    /**
     * 设置页那张卡的副值：**按「现在到底有没有声场」回答**，不读设置里的意愿。
     * 三种「没有」必须分开说，否则灰掉的开关等于不给理由。
     */
    fun statusLabel(): String = when {
        !available -> "本机不支持"
        !systemEnabled -> "系统未开启"
        else -> "固定声场"
    }

    fun describe(): String = buildString {
        append(if (available) "可用" else "不可用")
        if (available) {
            append(" · 系统").append(if (systemEnabled) "已开启" else "未开启")
            append(" · 沉浸度 ").append(immersiveLevel)
        } else {
            append(" · ").append(reason())
        }
    }

    fun reason(): String = when {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> "系统低于 Android 13"
        else -> "Spatializer 不可用（模拟器或无支持的输出设备）"
    }
}
