package com.gazereel.vr.input

/**
 * visionOS 26「Look to Scroll」的纸盒版：**视线停在目标上就从「选一次」变成「连续推进」**。
 *
 * Apple 那条功能的前提是眼动追踪：眼睛滚到边缘就一直滚，滚多快由「看多远」决定。
 * 纸盒只有 3DoF 视线，而且 `VrActivity` 的凝视本来就有「确认一次必须移开再看」
 * 这条闸门（V2.46，见 [GazeDetector]）—— 那条闸门挡住的是误触，代价是
 * 「翻 20 页要抬头 20 次、每次重新等 1.2 秒」。
 *
 * 这里给出的折中：**只对「可重复」的动作生效**（翻页、快进快退），按住不放就按
 * 固定节拍继续触发，视线一离开立刻停；普通按钮（打开一部片、切开关）仍然一次一确认，
 * 不会因为多停两秒就连续点两次。
 *
 * 三条设计值都有来历：
 * - `settleMs = 350`：确认那一帧到第一次重复之间留的空档。没有它，`mustLeave`
 *   刚被清掉就再来一下，看起来像「一次凝视打了两枪」，而用户其实只想翻一页。
 * - `cadenceMs = 800`：比默认停留时长（1200ms）短 —— 已经确认过意图之后，
 *   重复的节拍该比「选择」快。**它比 `ActionDispatcher` 的 900ms 凝视冷却短，
 *   所以推进的每一枪必须走 `repeatTick = true` 的口子**（alpha12 实拍踩过：
 *   走普通路径时第一枪之后全被静默丢掉，日志里只剩一次 SeekBy）。
 * - 不再叠「必须离开」：离开即停由 [due] 的 `stillOn` 一路保证，比时间窗可靠。
 *
 * 抽成纯类是为了能直接跑 JVM 单测（`GazeRepeatTest`）—— 节拍与停止条件里
 * 只要错一条，表现都是「按一秒翻了五页」或「按不动」，在模拟器上根本看不出来。
 */
class GazeRepeat(
    private val cadenceMs: Long = CADENCE_MS,
    private val settleMs: Long = SETTLE_MS
) {
    companion object {
        const val CADENCE_MS = 800L
        const val SETTLE_MS = 350L
    }

    /** 正在连续推进的目标 id；null 表示没有在推进。 */
    var activeId: String? = null
        private set

    private var dueAt = 0L

    /** 一次凝视确认之后开始推进。`now` 用 `SystemClock.elapsedRealtime()`。 */
    fun begin(id: String, now: Long) {
        activeId = id
        dueAt = now + settleMs
    }

    /**
     * 每帧调用。返回 true 表示「这一帧该再发一次」。
     *
     * @param stillOn 准星还压在同一目标上，且该动作此刻仍然可执行（例如没翻到末页）。
     *   为 false 会立刻取消推进 —— 离开、换屏、翻到边界，三种情况共用这一条出口。
     */
    fun due(stillOn: Boolean, now: Long): Boolean {
        if (activeId == null) return false
        if (!stillOn) {
            cancel()
            return false
        }
        if (now < dueAt) return false
        dueAt = now + cadenceMs
        return true
    }

    fun cancel() {
        activeId = null
        dueAt = 0L
    }
}
