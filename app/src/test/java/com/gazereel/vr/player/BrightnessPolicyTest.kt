package com.gazereel.vr.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.9.10：亮度「跟随系统」与「App 接管」三条判据的回归用例。
 *
 * 为什么必须钉住：判据错一个，用户看到的就是「系统开着自动亮度，一打开设置屏幕突然变亮、
 * 而且再不跟着环境光走」，或者「滑块写着 70%、屏幕根本不是这个亮度」。真机排一次要戴镜、
 * 样机、暗室，而这里几条条件的组合一次就能穷举。
 */
class BrightnessPolicyTest {

    @Test
    fun `自动亮度下不采纳系统种子值`() {
        // 暗室里种子常是 255，面板实际只有 40 —— 采纳就是把屏幕钉到 100%。
        assertFalse(BrightnessPolicy.adoptsSystemValue(autoMode = true, systemPercent = 100))
        assertFalse(BrightnessPolicy.adoptsSystemValue(autoMode = true, systemPercent = 40))
    }

    @Test
    fun `手动亮度下照旧同步系统值`() {
        assertTrue(BrightnessPolicy.adoptsSystemValue(autoMode = false, systemPercent = 40))
        assertTrue(BrightnessPolicy.adoptsSystemValue(autoMode = false, systemPercent = 0))
    }

    @Test
    fun `系统读不到亮度时谁都不采纳`() {
        assertFalse(BrightnessPolicy.adoptsSystemValue(autoMode = false, systemPercent = -1))
        assertFalse(BrightnessPolicy.adoptsSystemValue(autoMode = false, systemPercent = 101))
    }

    @Test
    fun `跟随系统时不写窗口亮度`() {
        assertFalse(BrightnessPolicy.overridesWindow(followSystem = true))
    }

    @Test
    fun `关掉跟随后由 App 接管`() {
        assertTrue(BrightnessPolicy.overridesWindow(followSystem = false))
    }

    @Test
    fun `跟随时读数不显示百分数`() {
        // 自动亮度下 SCREEN_BRIGHTNESS 是种子值，把它当「此刻亮度」写出来就是假数字。
        assertTrue(BrightnessPolicy.showsFollowLabel(followSystem = true))
        assertFalse(BrightnessPolicy.showsFollowLabel(followSystem = false))
    }
}
