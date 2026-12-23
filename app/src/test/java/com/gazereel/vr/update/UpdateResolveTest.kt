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
    // 现在两个方向都照选的查，且选定档位上更旧的版本也放行（见下面的闸门用例）。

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

    // —— 判定闸门（2.7.1 正式版的新契约）——
    //
    // 用户原话：「选择测试版或正式版时，应该检查这个通道的最新版本，并且能正常更新到这个版本，
    // 无论当前版本是不是更高。」所以这里钉的是三件事：
    // 1) 不比所选档位更不正式的清单都放行（更高、更低都一样）；
    // 2) 正式版收到预发布必须拒（latest 兜底会发生）；
    // 3) 同一个 versionCode 才算「已是最新」。

    private fun local(versionName: String, code: Long, channel: String) = UpdateGate.Local(
        versionCode = code,
        versionName = versionName,
        channel = channel,
        sdkInt = 33
    )

    private fun manifest(
        versionName: String,
        code: Long,
        channel: String,
        minSdk: Int = 21
    ) = UpdateManifest(
        channel = channel,
        versionCode = code,
        versionName = versionName,
        sizeBytes = 36_186_620L,
        sha256 = "0".repeat(64),
        url = "https://github.com/yunyu697/GazeReel/releases/download/ch-$channel/GazeReel-$versionName.apk",
        minSdk = minSdk,
        notes = ""
    )

    @Test
    fun `alpha2 看到 alpha3 要给出可更新`() {
        val verdict = UpdateGate.offer(
            local("2.7.1-alpha2", 207_010_002L, "alpha"),
            manifest("2.7.1-alpha3", 207_010_003L, "alpha"),
            target = "alpha"
        ) as UpdateGate.Verdict.Offer
        assertEquals("2.7.1-alpha3", verdict.manifest.versionName)
    }

    @Test
    fun `装 alpha 选正式版，正式版更高 → 放行（旧规则在这里把路封死）`() {
        val verdict = UpdateGate.offer(
            local("2.7.1-alpha23", 207_010_023L, "release"),
            manifest("2.7.1", 207_019_000L, "release"),
            target = "release"
        ) as UpdateGate.Verdict.Offer
        assertEquals("2.7.1", verdict.manifest.versionName)
    }

    @Test
    fun `测试版线最新更旧也要放行（检查照做，装不装由安装器判）`() {
        val verdict = UpdateGate.offer(
            local("2.7.1", 207_019_000L, "alpha"),
            manifest("2.7.1-alpha23", 207_010_023L, "alpha"),
            target = "alpha"
        ) as UpdateGate.Verdict.Offer
        assertEquals("2.7.1-alpha23", verdict.manifest.versionName)
    }

    @Test
    fun `同一个 versionCode 算已是最新，不管清单声明的通道`() {
        // 通道清单是累计的：ch-alpha 里的最新一版可能就是一版正式版，
        // 装在机上就等于「这条线我已经是最新的」，不该再让人下一遍。
        val verdict = UpdateGate.offer(
            local("2.7.1", 207_019_000L, "alpha"),
            manifest("2.7.1", 207_019_000L, "release"),
            target = "alpha"
        )
        assertEquals(UpdateGate.Verdict.UpToDate, verdict)
    }

    @Test
    fun `latest 兜底拿到预发布，选定正式版必须拒`() {
        val verdict = UpdateGate.offer(
            local("2.7.0", 207_009_000L, "release"),
            manifest("2.7.1-alpha3", 207_010_003L, "alpha"),
            target = "release"
        ) as UpdateGate.Verdict.Refused
        assertEquals(Reasons.CHANNEL, verdict.reason)
    }

    @Test
    fun `系统不够拒、且跨档优先于系统`() {
        val low = local("2.7.1", 207_019_000L, "release").copy(sdkInt = 26)
        val tooHigh = UpdateGate.offer(low, manifest("2.7.2", 207_020_000L, "release", minSdk = 31))
            as UpdateGate.Verdict.Refused
        assertEquals(Reasons.MIN_SDK, tooHigh.reason)

        val bothWrong = UpdateGate.offer(low, manifest("2.7.2-rc1", 207_020_001L, "rc", minSdk = 31))
            as UpdateGate.Verdict.Refused
        assertEquals(Reasons.CHANNEL, bothWrong.reason)
    }

    @Test
    fun `拒绝原因表里不再有「本机较新」这一条`() {
        // DOWNGRADE 被 DOWNGRADE_UNSUPPORTED 取代：后者说的是「这个 Android 装不了回退包」，
        // 不是「远端比本机旧所以不许装」——那是被 2.7.1 正式版删掉的规则。
        assertEquals("downgrade-unsupported", Reasons.DOWNGRADE_UNSUPPORTED)
    }
}
