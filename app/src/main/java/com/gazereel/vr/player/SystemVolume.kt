package com.gazereel.vr.player

import android.content.Context
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import kotlin.math.roundToInt

/**
 * 音量 = 系统媒体音量（STREAM_MUSIC），只有这一份真相。
 *
 * V2.14：以前音量是 app 自己存的一个 0–100 的整数，靠 `ExoPlayer.setVolume()` 生效，
 * 同时 `VrActivity.onKeyDown` 把 KEYCODE_VOLUME_UP/DOWN 消费掉了 —— 系统媒体音量
 * 因此永远不会变。两边一旦分叉就会出现真机反馈里的那一幕：
 * **打开视频是静音的（系统音量 0），调出来的音量条却是 5 格满（app 里存着 75）**。
 *
 * 现在侧键调的是它、我们调的也是它、读回来的还是它，不可能再对不上。
 * 播放器自身的 volume 固定 1.0，不再叠加第二层增益。
 */
class SystemVolume(context: Context) {

    private val audio = context.applicationContext
        .getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    /** 当前媒体音量 0–100；读不到返回 -1，调用方保持原值，不要当成 0。 */
    fun percent(): Int {
        val manager = audio ?: return -1
        val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max <= 0) return -1
        val current = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
        return (current * 100f / max).roundToInt().coerceIn(0, 100)
    }

    /** 按百分比设置媒体音量。flags 传 0：系统音量条不弹，我们自己有档位反馈。 */
    fun setPercent(percent: Int) {
        val manager = audio ?: return
        val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max <= 0) return
        val index = (percent.coerceIn(0, 100) / 100f * max).roundToInt().coerceIn(0, max)
        runCatching { manager.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0) }
    }

    /**
     * 2.5.0-alpha2：**系统侧的变化也要推到 UI**。
     *
     * 用户要求的「与系统音量同步」是双向的：侧键 / 耳机线控 / 别的 App 改了音量，
     * VR 里的档位必须跟着变，否则又回到「显示 4/5、系统是 33%」那种双真相。
     * 监听 `Settings.System.CONTENT_URI`（系统音量就是写在这个 provider 里的），
     * 用主线程 Handler 回调，调用方直接改 UI 状态即可。
     *
     * 不在这里去重：音量的合法值很少，调用方按「档号没变就返回」过滤更省。
     */
    fun observe(context: Context, onChange: () -> Unit) {
        val app = context.applicationContext
        val resolver = app.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = onChange()
        }
        runCatching {
            resolver.registerContentObserver(
                Settings.System.CONTENT_URI, true, observer
            )
        }
        this.observer = observer
    }

    /** 退出 VR 时注销，避免 Activity 结束后还被回调。 */
    fun stopObserving(context: Context) {
        val observer = this.observer ?: return
        runCatching { context.applicationContext.contentResolver.unregisterContentObserver(observer) }
        this.observer = null
    }

    private var observer: ContentObserver? = null
}
