package com.gazereel.vr.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 亮度判据的回归用例（2.9.10 起，2.9.11 改口径）。
 *
 * 为什么必须钉住：判据错一个，用户看到的就是「系统开着自动亮度，一打开设置屏幕突然变亮、
 * 而且再不跟着环境光走」，或者「滑块写着 70%、屏幕根本不是这个亮度」。真机排一次要戴镜、
 * 样机、暗室，而这里几条条件的组合一次就能穷举。
 *
 * 2.9.11 的两处改口径：
 * - 关掉跟随时**自动亮度下也采纳**系统读数（用户要「保留此刻的亮度值」，且起点会立刻落窗口）；
 * - VR 用自己那一档 `vrBrightness`（默认满档），不走「跟随系统」这套。
 */
class BrightnessPolicyTest {

    @Test
    fun `自动亮度下也采纳系统读数作接管起点`() {
        // 2.9.11：起点必须停在眼前这块屏幕上，不能跳回很久以前存的旧档；
        // 采纳之后会立刻落到窗口，所以「滑块 = 屏幕」从那一刻起必然一致。
        assertTrue(BrightnessPolicy.adoptsSystemValue(systemPercent = 100))
        assertTrue(BrightnessPolicy.adoptsSystemValue(systemPercent = 40))
    }

    @Test
    fun `手动亮度下照旧采纳系统值`() {
        assertTrue(BrightnessPolicy.adoptsSystemValue(systemPercent = 40))
        assertTrue(BrightnessPolicy.adoptsSystemValue(systemPercent = 0))
    }

    @Test
    fun `系统读不到亮度时谁都不采纳`() {
        assertFalse(BrightnessPolicy.adoptsSystemValue(systemPercent = -1))
        assertFalse(BrightnessPolicy.adoptsSystemValue(systemPercent = 101))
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

    @Test
    fun `VR 亮度默认满档且落在档位表上`() {
        // 盒子里环境光被挡，系统自动亮度会把屏幕压很低；新装第一次戴上就得够亮。
        assertEquals(100, com.gazereel.vr.ui.VrSettings.VR_BRIGHTNESS_DEFAULT)
        assertTrue(
            com.gazereel.vr.ui.VrSettings.VR_BRIGHTNESS_DEFAULT in
                com.gazereel.vr.ui.VrSettings.BRIGHTNESS_STEPS
        )
    }

    @Test
    fun `VR 亮度与手机 App 亮度是两份值`() {
        // 改手机页的 App 亮度不该动 VR 那一档，反之亦然 —— 两处窗口的可见条件完全不同。
        val s = com.gazereel.vr.ui.VrSettings(brightness = 40, vrBrightness = 90)
        val phoneChanged = s.copy(brightness = 100)
        assertEquals(90, phoneChanged.vrBrightness)
        val vrChanged = s.copy(vrBrightness = 30)
        assertEquals(40, vrChanged.brightness)
    }
}
