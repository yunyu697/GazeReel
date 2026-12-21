package com.gazereel.vr.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 更新链路的回归钉子。
 *
 * 每条用例都对应一次真实事故（见 [UpdateResolve] 的注释）。写这些用例不是为了覆盖率，
 * 是为了让「改坏就红」发生在发版门禁里，而不是发生在用户手机上。
 */
class UpdateResolveTest {

    // —— 事故四（alpha15）：装 alpha 选「正式版」被折回 alpha，按钮点了没反应 ——
    // 折回发生在偏好层，界面据此把「测试版」画成选中，用户看到一颗按不动的按钮。
    // 现在两个方向都照选的查；「这条线最新比我旧」由 CheckOutcome.Behind 说清，不再折回选择。

    @Test
    fun `装 alpha 时选定 release 照选的查`() {
        assertEquals("release", UpdateResolve.channel("2.7.1-alpha2", "release"))
        assertEquals("release", UpdateResolve.channelOfChannel("alpha", "release"))
        assertEquals("release", UpdateResolve.channelOfChannel("rc", "release"))
        assertEquals("beta", UpdateResolve.channelOfChannel("alpha", "beta"))
    }

    @Test
    fun `装 rc 时选定 release 照选的查`() {
        assertEquals("release", UpdateResolve.channelOfChannel("rc", "release"))
        assertEquals("release", UpdateResolve.channel("2.7.0-rc2", "release"))
    }

    @Test
    fun `正式版用户自愿进测试通道，允许`() {
        assertEquals("alpha", UpdateResolve.channel("2.7.0", "alpha"))
        assertEquals("rc", UpdateResolve.channel("2.7.0", "rc"))
    }

    @Test
    fun `没选过或选了脏值，都跟安装版本`() {
        assertEquals("alpha", UpdateResolve.channel("2.7.1-alpha2", null))
        assertEquals("alpha", UpdateResolve.channel("2.7.1-alpha2", ""))
        assertEquals("alpha", UpdateResolve.channel("2.7.1-alpha2", "  "))
        assertEquals("alpha", UpdateResolve.channel("2.7.1-alpha2", "nightly"))
    }

    @Test
    fun `版本名就是通道事实源`() {
        assertEquals("alpha", UpdateResolve.channelOf("2.7.1-alpha3"))
        assertEquals("beta", UpdateResolve.channelOf("2.7.0-beta1"))
        assertEquals("rc", UpdateResolve.channelOf("2.7.0-rc2"))
        assertEquals("release", UpdateResolve.channelOf("2.7.0"))
    }

    // —— 事故一：地址与通道必须同一份，且不带死镜像前缀 ——

    @Test
    fun `通道清单地址与通道一一对应`() {
        for (channel in UpdateResolve.CHANNELS) {
            assertTrue(
                "通道 $channel 的清单地址没有指向 ch-$channel",
                UpdateSources.channelManifestUrl(channel)
                    .endsWith("/releases/download/ch-$channel/manifest.json")
            )
        }
    }

    @Test
    fun `测试版落到 ch-alpha（alpha 版只进这一条清单）`() {
        assertEquals("alpha", UpdateSources.channelOfGroup(UpdateSources.GROUP_TEST))
        assertEquals("release", UpdateSources.channelOfGroup(UpdateSources.GROUP_STABLE))
        // 分组本身不变：alpha / beta / rc 都还在「测试版」里。
        for (channel in listOf("alpha", "beta", "rc")) {
            assertEquals(UpdateSources.GROUP_TEST, UpdateSources.groupOf(channel))
        }
        assertEquals(UpdateSources.GROUP_STABLE, UpdateSources.groupOf("release"))
    }

    @Test
    fun `镜像表里不许出现已知失效的前缀`() {
        val prefixes = UpdateSources.MIRRORS.map { it.prefix }.filter { it.isNotEmpty() }
        assertFalse("MIRRORS 里混进了 ghfast.top（2026-12-20 TLS 握手失败）", prefixes.any { it.contains("ghfast") })
        assertTrue("至少要有一条官方直连（prefix 为空）", UpdateSources.MIRRORS.any { it.prefix.isEmpty() })
    }

    // —— 判定闸门：升级要认，降级要拒 ——

    private fun local(versionName: String, code: Long, channel: String) = UpdateGate.Local(
        versionCode = code,
        versionName = versionName,
        channel = channel,
        sdkInt = 33
    )

    private fun manifest(versionName: String, code: Long, channel: String) = UpdateManifest(
        channel = channel,
        versionCode = code,
        versionName = versionName,
        sizeBytes = 36_186_620L,
        sha256 = "0".repeat(64),
        url = "https://github.com/yunyu697/GazeReel/releases/download/ch-$channel/GazeReel-$versionName.apk",
        minSdk = 21,
        notes = ""
    )

    @Test
    fun `alpha2 看到 alpha3 要给出可更新`() {
        val verdict = UpdateGate.offer(
            local("2.7.1-alpha2", 207_010_002L, "alpha"),
            manifest("2.7.1-alpha3", 207_010_003L, "alpha")
        ) as UpdateGate.Verdict.Offer
        assertEquals("2.7.1-alpha3", verdict.manifest.versionName)
    }

    @Test
    fun `装 alpha3 却被塞一份 2_7_0 正式版清单，必须判 downgrade`() {
        val verdict = UpdateGate.offer(
            local("2.7.1-alpha3", 207_010_003L, "alpha"),
            manifest("2.7.0", 207_000_000L, "release")
        ) as UpdateGate.Verdict.Refused
        assertEquals(Reasons.DOWNGRADE, verdict.reason)
    }

    @Test
    fun `同版本判已是最新，不重复弹`() {
        val verdict = UpdateGate.offer(
            local("2.7.1-alpha3", 207_010_003L, "alpha"),
            manifest("2.7.1-alpha3", 207_010_003L, "alpha")
        )
        assertEquals(UpdateGate.Verdict.UpToDate, verdict)
    }
}
