package com.gazereel.vr.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.9.1：亮度「读数」与「接管」两条判据的回归用例。
 *
 * 为什么必须钉住：这两个判断错一个，用户看到的就是「系统开着自动亮度，
 * 一打开设置屏幕突然变亮、而且再不跟着环境光走」。真机排一次要戴镜、样机、暗室，
 * 而这里两条条件的四种组合一次就能穷举。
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
    fun `自动亮度下打开页面不接管窗口`() {
        assertFalse(BrightnessPolicy.overridesWindow(autoMode = true, userAdjusted = false))
    }

    @Test
    fun `自动亮度下用户自己拖了滑块就接管`() {
        assertTrue(BrightnessPolicy.overridesWindow(autoMode = true, userAdjusted = true))
    }

    @Test
    fun `手动亮度下始终接管`() {
        assertTrue(BrightnessPolicy.overridesWindow(autoMode = false, userAdjusted = false))
        assertTrue(BrightnessPolicy.overridesWindow(autoMode = false, userAdjusted = true))
    }

    @Test
    fun `自动且未拖动时读数只显示自动`() {
        assertTrue(BrightnessPolicy.showsAutoLabel(autoMode = true, userAdjusted = false))
        assertFalse(BrightnessPolicy.showsAutoLabel(autoMode = true, userAdjusted = true))
        assertFalse(BrightnessPolicy.showsAutoLabel(autoMode = false, userAdjusted = false))
    }
}
