package com.gazereel.vr.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.0.4（TODO-19）：海报「有的显示、有的不显示」根因纯规则回归测试。
 * 每一条都对应一类真实片库里「这条行、旁边那条不行」的边界。
 */
class PosterLogicTest {

    @Test
    fun plane2dFormatStringMustExtractFrame() {
        // MediaIndexer.serializeFormat 写的是 projection.name/layout.name/fov.name，
        // 普通平面电影入库就是 PLANE_2D/MONO/FLAT，绝不能再被当成非 2D 拒掉。
        assertTrue(PosterRules.isFrameExtractable("PLANE_2D/MONO/FLAT"))
        assertTrue(PosterRules.isFrameExtractable("PLANE_2D/SBS/FLAT"))
        assertTrue(PosterRules.isFrameExtractable("PLANE_2D/TAB/FLAT"))
        assertTrue(PosterRules.isFrameExtractable("2D/MONO/FLAT"))
        assertTrue(PosterRules.isFrameExtractable(""))
    }

    @Test
    fun immersiveProjectionSkipsFrameButStereoEyeDetected() {
        assertFalse(PosterRules.isFrameExtractable("SPHERE_360/SBS/FOV_360"))
        assertFalse(PosterRules.isFrameExtractable("HALF_SPHERE_180/SBS/FOV_180"))
        assertFalse(PosterRules.isFrameExtractable("FISHEYE/MONO/FOV_FISHEYE"))
        assertEquals("SBS", PosterRules.stereoLayoutOf("PLANE_2D/SBS/FLAT"))
        assertEquals("TAB", PosterRules.stereoLayoutOf("PLANE_2D/TAB/FLAT"))
        assertEquals("MONO", PosterRules.stereoLayoutOf("PLANE_2D/MONO/FLAT"))
    }

    @Test
    fun baseStripsExtensionOnlyAfterLastSlash() {
        assertEquals(
            "http://192.168.1.50:8096/Videos/abc/stream",
            PosterRules.baseWithoutExt("http://192.168.1.50:8096/Videos/abc/stream")
        )
        assertEquals(
            "http://192.168.1.50:8096/Videos/abc",
            PosterRules.baseWithoutExt("http://192.168.1.50:8096/Videos/abc.mp4?token=xyz#t")
        )
        assertEquals(
            "http://192.168.1.50:8096/Movies/Dr. Stone/Film",
            PosterRules.baseWithoutExt("http://192.168.1.50:8096/Movies/Dr. Stone/Film.mkv")
        )
        assertEquals(
            "\\\\nas\\Movies\\Film.2024",
            PosterRules.baseWithoutExt("\\\\nas\\Movies\\Film.2024.mkv")
        )
    }

    @Test
    fun networkMovieFolderIgnoresSampleAndCountsWideExtensions() {
        // 正片是 .mpg/.m2ts 或目录里躺了 sample.mkv，原来 `hasVideoExtension==1` 判否 → poster.jpg 被拦。
        assertTrue(
            PosterRules.networkDirIsMovie(
                listOf("Film.mpg", "poster.jpg", "Film.srt")
            )
        )
        assertTrue(
            PosterRules.networkDirIsMovie(
                listOf("Film.m2ts", "sample.mkv", "poster.jpg")
            )
        )
        assertTrue(
            PosterRules.networkDirIsMovie(
                listOf("正片.1080p.mp4", "trailer.mp4", "poster.jpg")
            )
        )
        // 真正有两部正片平铺时仍然不放行目录级海报，避免几十格共用一张图。
        assertFalse(PosterRules.networkDirIsMovie(listOf("MovieA.mkv", "MovieB.mp4", "poster.jpg")))
    }

    @Test
    fun darkFrameWithBrightDetailIsNotBlank() {
        // test-2d-grid 实测 avg≈24.4、min=11、max=230：黑底亮线不是黑场。
        assertFalse(PosterRules.isBlankFrame(23.9, 11, 230))
        // 真黑场/镜头盖：又暗又没有亮部。
        assertTrue(PosterRules.isBlankFrame(6.0, 0, 20))
        // 昏暗纯色板：跨度极小且偏暗。
        assertTrue(PosterRules.isBlankFrame(30.0, 24, 34))
    }
}
