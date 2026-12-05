package com.gazereel.vr.input

import com.gazereel.vr.core.ActionDispatcher
import com.gazereel.vr.core.InputChannel
import com.gazereel.vr.core.TriggerBinding
import com.gazereel.vr.core.TriggerEvent
import com.gazereel.vr.core.TriggerKind
import com.gazereel.vr.core.VrAction
import com.gazereel.vr.core.VrHeadsetProvider
import com.gazereel.vr.data.RunLog
import com.gazereel.vr.render.VrUiLayer
import com.gazereel.vr.ui.VrOverlay
import com.gazereel.vr.ui.VrScreen
import com.gazereel.vr.ui.VrUiState

/**
 * PRD 4.2 / 6.5：归一化单击、双击、长按，屏蔽 v2 导电触控片与 v1 磁铁差异。
 *
 * **alpha11 起这里只做「手势 → 动作」的映射，不再做手势识别。**
 * 三种手势的判定（含双击消歧）全部在 `VrActivity`：那里掌握 DOWN/UP 的真实时序，
 * 也只有它能取消一个已经挂起的单击。这个类拿到的一定是「已经判定完」的 [TriggerKind]。
 *
 * 映射来自用户设置（[SettingsRepository]）：单击 / 双击 / 长按各绑一个
 * [TriggerBinding]，默认是控制台 / 重定中心 / 返回。
 */
class TriggerDispatcher(
    private val uiLayer: VrUiLayer,
    private val headset: VrHeadsetProvider,
    private val dispatcher: ActionDispatcher,
    private val settings: SettingsRepository,
    private val stateProvider: () -> VrUiState,
    private val onActivity: () -> Unit
) {
    companion object {
        /** 按住多久算长按。 */
        const val LONG_PRESS_MS = 600L

        /**
         * alpha11：双击窗口，同时是「单击要等多久才敢确认自己是单击」。
         *
         * 取 300ms 对齐系统的 `ViewConfiguration.getDoubleTapTimeout()`：
         * 更短会让手慢的人双击失败、退化成两次单击（控制台开了又关）；
         * 更长则每次单击都明显发滞。300ms 是这两件事的平衡点。
         */
        const val DOUBLE_TAP_MS = 300L
    }

    fun onTrigger(event: TriggerEvent) {
        // 必须在 onActivity() 之前取：它会把控制台点亮，之后再看就已经是「显示中」了。
        val before = stateProvider()
        onActivity()

        // V2.9：还没上膛时，触发键只有一种含义 ——「我戴稳了，开始」。
        // 长按 / 双击在这里一律忽略：配戴过程中手指会蹭到触控片，
        // 那两下如果生效就是「突然弹出设置」或「突然退回配置页」。
        if (!before.gazeArmed) {
            if (event.kind == TriggerKind.CLICK) {
                dispatcher.dispatch(VrAction.ArmGaze, InputChannel.TRIGGER)
            }
            return
        }

        // V2.38：重定「正前方」的倒计时是独占的一层，输入语义也一起接管：
        // 长按 = 取消，单击 / 双击 = 「现在就定在这里」。此时不查凝视目标。
        if (before.alignCountdown != null) {
            dispatcher.dispatch(
                if (event.kind == TriggerKind.LONG_PRESS) VrAction.CancelAlign
                else VrAction.ConfirmAlign,
                InputChannel.TRIGGER
            )
            return
        }

        // V2.19c：姿态确认卡挂着时，单击 / 双击 = 确认。
        // 卡片摆在视线正前方，准星落在两个按钮中间那道缝里，所以不能往下走到
        // 「点目标」或用户绑定；否则按一下只想确认，结果叫出控制台或暂停。
        if (before.postureCandidate != null && event.kind != TriggerKind.LONG_PRESS) {
            dispatcher.dispatch(VrAction.ConfirmPosture, InputChannel.TRIGGER)
            return
        }

        // V2.33 / B13：调瞳距时控制台是故意收起的，单双击有专用语义，不套绑定；
        // 长按照常走绑定（默认返回，由 back() 先退出瞳距）。
        if (before.ipdTuning && event.kind != TriggerKind.LONG_PRESS) {
            if (event.kind == TriggerKind.DOUBLE_CLICK) {
                dispatcher.dispatch(VrAction.StopIpdTuning, InputChannel.TRIGGER)
                return
            }
            val rotation = headset.headRotation()
            val target = uiLayer.targetAt(rotation, before)
            if (target != null) {
                dispatcher.dispatch(
                    uiLayer.resolveAction(target.action, rotation, before),
                    InputChannel.TRIGGER
                )
            } else {
                dispatcher.dispatch(VrAction.ToggleIpdMode, InputChannel.TRIGGER)
            }
            return
        }

        val binding = when (event.kind) {
            TriggerKind.CLICK -> settings.current.clickBinding
            TriggerKind.DOUBLE_CLICK -> settings.current.doubleBinding
            TriggerKind.LONG_PRESS -> settings.current.longBinding
        }

        // 2.5.1-alpha8：片库页长按 = 回到正在看的那一部（零瞄准回程）。
        //
        // alpha5 给的出口是空库中栏那颗「回到播放」大按钮 —— 但它仍然要求**瞄得中**。
        // 纸盒里磁力计漂几度、头带歪一点，准星就可能压不到；这时按返回只会看到
        // 「再按一次退出 VR」，越按越危险。用户的原话是「入口有了，又没有返回的入口」。
        //
        // 长按是唯一不需要看屏幕的表达方式，且与短按是两种 TriggerKind，不抢义：
        // 短按仍按原样（片库首页 = 退出上膛），退出 VR 这条路一点没变窄。
        // 只认「片库 + 没浮层 + 真有在放的片」；片库空着或无当前片时仍走用户绑定。
        if (event.kind == TriggerKind.LONG_PRESS &&
            before.screen == VrScreen.LIBRARY &&
            before.overlay == VrOverlay.NONE &&
            before.currentItem() != null
        ) {
            RunLog.append("ui", "长按 → 回到播放（片库页零瞄准回程）")
            dispatcher.dispatch(VrAction.ResumePlayback, InputChannel.TRIGGER)
            return
        }

        // 准星落在某个按钮上时，单击永远是「点这个按钮」。
        // 这条优先于用户绑定：控制台、设置、片库里的按钮没有第二个入口，
        // 若被绑定抢走，整片界面就只剩「看一眼」的能力。
        if (event.kind == TriggerKind.CLICK) {
            val rotation = headset.headRotation()
            val target = uiLayer.targetAt(rotation, before)
            if (target != null) {
                dispatcher.dispatch(
                    uiLayer.resolveAction(target.action, rotation, before),
                    InputChannel.TRIGGER
                )
                return
            }
        }

        val action = when (binding) {
            // 带上「按之前可见吗」：onActivity() 已经把它点亮了，
            // 这里若不带过去，收件方只能读到「可见」。
            TriggerBinding.CONSOLE -> VrAction.ToggleConsole(before.consoleVisible)
            TriggerBinding.PLAY_PAUSE -> VrAction.TogglePlay
            TriggerBinding.RECENTER -> VrAction.RecenterNow
            TriggerBinding.SETTINGS -> VrAction.OpenSettings
            TriggerBinding.BACK -> VrAction.Back
            TriggerBinding.EXIT_VR -> VrAction.Exit
        }
        RunLog.append(
            "ui",
            "手势 ${kindLabel(event.kind)} → ${binding.label}（准星未命中目标）"
        )
        dispatcher.dispatch(action, InputChannel.TRIGGER)
    }

    private fun kindLabel(kind: TriggerKind): String = when (kind) {
        TriggerKind.CLICK -> "单击"
        TriggerKind.DOUBLE_CLICK -> "双击"
        TriggerKind.LONG_PRESS -> "长按"
    }
}
