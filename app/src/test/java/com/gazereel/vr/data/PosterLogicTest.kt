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
    fun chineseCompanionAndExtendedCutStillAllowFolderPoster() {
        // L2：中文预告片以前不在 BAD_SIBLING，正片数被算成 2 → poster.jpg 被拦。
        assertTrue(PosterRules.allowFolderPoster(listOf("FilmB.mkv", "预告片.mp4", "poster.jpg")))
        assertTrue(PosterRules.allowFolderPoster(listOf("正片.1080p.mkv", "拍摄花絮.mp4", "片花.mkv", "poster.png")))
        // L3：同一部片的 Extended 剪辑版不算第二部不同电影。
        assertTrue(PosterRules.allowFolderPoster(listOf("FilmC.mkv", "FilmC.Extended.mkv", "poster.jpg")))
        assertTrue(PosterRules.allowFolderPoster(listOf("Movie (2010).mp4", "Movie (2010) Director's Cut.mp4", "poster.jpg")))
        assertEquals(PosterRules.editionGroupKey("FilmC.mkv"), PosterRules.editionGroupKey("FilmC.Extended.mkv"))
        // 真正两部不同片平铺仍不放行，防止几十格贴同一张图。
        assertFalse(PosterRules.allowFolderPoster(listOf("MovieA.mkv", "MovieB.mp4", "poster.jpg")))
        // 有 .nfo 时直接放行。
        assertTrue(PosterRules.allowFolderPoster(listOf("A.mkv", "B.mkv", "movie.nfo", "poster.jpg")))
    }

    @Test
    fun folderPosterFallbackWorksWhenVideoListQueryEmpty() {
        // 本地无所有文件权限且 MediaStore 视频查询没返回时，1 张海报图的小目录仍放行；相册多图不放行。
        assertTrue(PosterRules.allowFolderPoster(listOf("poster.jpg", "fanart.jpg")))
        assertFalse(PosterRules.allowFolderPoster(List(20) { "IMG_2026$it.jpg" }))
        // 只有预告片 + poster（1..3 个视频）也放行。
        assertTrue(PosterRules.allowFolderPoster(listOf("trailer1.mp4", "trailer2.mp4", "poster.jpg")))
    }

    @Test
    fun networkPicksPosterPngFolderNameAndNfoThumbInPriorityOrder() {
        // N1：poster.png（非 jpg）必须被挑中，且保留原始大小写。
        val pngPick = PosterRules.pickNetworkPosterFiles(
            listOf("FilmP.mkv", "poster.png"), listOf("FilmP"), "dav-png"
        )
        assertTrue(pngPick.contains("poster.png"))
        assertEquals("poster.png", pngPick.firstOrNull())

        // N3：目录名命名的 `Movie D (2024)-poster.jpg`（视频名完全不同）要被挑中。
        val folderPick = PosterRules.pickNetworkPosterFiles(
            listOf("Release.2024.2160p.mkv", "Movie D (2024)-poster.jpg", "Movie D (2024).nfo"),
            listOf("Release.2024.2160p"), "Movie D (2024)",
            nfoPresent = true
        )
        assertTrue(folderPick.contains("Movie D (2024)-poster.jpg"))

        // N4：movie.nfo 里 <thumb aspect="poster"> 指定的自定义海报名优先于通用目录图。
        val nfoPick = PosterRules.pickNetworkPosterFiles(
            listOf("ReleaseX.2024.mkv", "custom-banner-art.jpg", "poster.jpg"),
            listOf("ReleaseX.2024"), "dav-nfo",
            nfoImageRefs = listOf("custom-banner-art.jpg"), nfoPresent = true
        )
        assertEquals("custom-banner-art.jpg", nfoPick.firstOrNull())

        // 大写扩展名与大小写文件名原样返回。
        val upperPick = PosterRules.pickNetworkPosterFiles(
            listOf("FilmX.mkv", "Poster.JPG"), listOf("FilmX"), "FolderX"
        )
        assertEquals(listOf("Poster.JPG"), upperPick)
    }

    @Test
    fun nfoPickingAndParsingHandleAttributesAndFolderNfo() {
        val names = listOf("movie.nfo", "Movie D (2024).nfo", "poster.jpg")
        assertEquals("Movie D (2024).nfo", PosterRules.pickNfoFileName(names, listOf("Movie D (2024)"), "Movie D (2024)"))
        assertEquals("movie.nfo", PosterRules.pickNfoFileName(names, listOf("Release.2024"), "Movie D (2024)"))
        val xml = """<movie><thumb aspect="poster"> art/p1.jpg </thumb><poster>p2.png</poster><thumb>https://example.com/p3.jpg</thumb></movie>"""
        assertEquals(listOf("p2.png", "art/p1.jpg", "https://example.com/p3.jpg"), PosterRules.parseNfoPosterRefs(xml))
    }

    @Test
    fun fallbackCandidatesAndSampleSizeAreBoundedAndSafe() {
        val probes = PosterRules.networkFallbackCandidates(
            "http://10.0.2.2:18766/a/b/Film", "http://10.0.2.2:18766/a/b/", allowFolderProbe = true
        )
        assertTrue(probes.first() == "http://10.0.2.2:18766/a/b/Film-poster.jpg")
        assertTrue(probes.contains("http://10.0.2.2:18766/a/b/poster.png"))
        // 无扩展名流不往服务器根目录探 poster.*。
        val streamProbes = PosterRules.networkFallbackCandidates(
            "http://192.168.1.5:8096/Videos/abc/stream", "http://192.168.1.5:8096/Videos/abc/", allowFolderProbe = false
        )
        assertFalse(streamProbes.any { it.endsWith("/poster.jpg") })

        assertEquals(1, PosterRules.inSampleSizeFor(400, 600, 1200))
        assertEquals(4, PosterRules.inSampleSizeFor(6000, 9000, 1200))
        assertEquals(1, PosterRules.inSampleSizeFor(0, 0, 1200))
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

    @Test
    fun authoritativeListingSkipsBlindFallbackProbes() {
        val base = "http://10.0.2.2:18770/dav/movies/Film01"
        val dir = "http://10.0.2.2:18770/dav/movies/"
        // 权威目录列表已给出：列表里没有的海报直探必 404，候选必须为空（不再每部 20 个盲探）。
        assertTrue(
            PosterRules.fallbackCandidatesOrSkip(base, dir, allowFolderProbe = true, authoritativeListing = true)
                .isEmpty()
        )
        // 列目录拿不到（非权威）：仍走完整有界直探，保证不支持 PROPFIND 的目录仍能刮到 poster.jpg。
        val nonAuth = PosterRules.fallbackCandidatesOrSkip(
            base, dir, allowFolderProbe = true, authoritativeListing = false
        )
        assertEquals(PosterRules.networkFallbackCandidates(base, dir, true), nonAuth)
        assertTrue(nonAuth.isNotEmpty())
    }
}
