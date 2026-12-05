package com.gazereel.vr.core

import android.os.SystemClock

/**
 * PRD 6.5 / 4.6：统一做去重、冷却与优先级仲裁，同一时刻只执行一个动作。
 * 凝视完成后进入 900ms 冷却，避免进度环走完后重复触发；
 * 播放类动作可在冷却期内抢占设置类动作。
 */
class ActionDispatcher(
    private val sink: (VrAction, InputChannel) -> Unit
) {
    companion object {
        const val GAZE_COOLDOWN_MS = 900L
        const val DEDUPE_MS = 300L
    }

    private val lock = Any()
    private var lastAction: VrAction? = null
    private var lastActionAt = 0L
    private var lastPriority = 0
    private var cooldownUntil = 0L

    /**
     * @param gazeCompleted 凝视进度环刚走完（触发键不需要额外冷却）。
     * @param repeatTick 由「按住连续推进」（`GazeRepeat`）按节拍补发的那一枪。
     *
     * 为什么要单独一个口子：下面的 900ms 冷却是为了挡住「一次凝视进度环走完后
     * 又自己来一次」。连续推进的每一枪都是新的、有意的动作，节拍 800ms 比冷却
     * 还短 —— 走同一条路会被**静默丢掉**，实拍表现是「按住只前进了一次」，
     * 而日志里连丢包都看不见（只在 sink 之后才记）。这条口子只对重复推进开，
     * 真实按键、普通凝视仍然受冷却保护。
     */
    fun dispatch(
        action: VrAction,
        channel: InputChannel,
        gazeCompleted: Boolean = false,
        repeatTick: Boolean = false
    ) {
        val now = SystemClock.elapsedRealtime()
        synchronized(lock) {
            if (!repeatTick) {
                if (action == lastAction && now - lastActionAt < DEDUPE_MS) return
                if (now < cooldownUntil) {
                    val canPreempt = action.isPlaybackRelated && action.priority > lastPriority
                    if (!canPreempt) return
                }
            }
            lastAction = action
            lastActionAt = now
            lastPriority = action.priority
            if (channel == InputChannel.GAZE || gazeCompleted) {
                // 推进期间也刷新冷却：万一准星在目标边缘抖出去再回来，
                // 那次「回来的确认」不该立刻再补一枪。
                cooldownUntil = now + GAZE_COOLDOWN_MS
            }
        }
        sink(action, channel)
    }

    fun reset() {
        synchronized(lock) {
            lastAction = null
            lastActionAt = 0L
            lastPriority = 0
            cooldownUntil = 0L
        }
    }
}
