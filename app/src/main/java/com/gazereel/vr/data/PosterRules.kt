package com.gazereel.vr.data

/**
 * 3.0.4（TODO-19）：海报抽帧与网络候选的纯规则（不碰 Android / 网络 / 磁盘）。
 *
 * 抽成纯对象是为了让 JUnit 直接把「为什么有的片有封面、有的只有色块」的边界条件跑一遍：
 * `PLANE_2D` 被 `startsWith("2D")` 误拒、无扩展名 URL 的 `substringBeforeLast('.')` 截到 IP 点、
 * 目录里躺个 `sample.mp4` 或正片是 `.m2ts/.mpg` 就把目录级 `poster.jpg` 拦掉、编码后的 stem 对不上解码后的 `.nfo`。
 */
object PosterRules {

    /** 与 PosterRepository 正片扩展名表一致（含 mpg/mpeg/wmv/flv/m2ts/rmvb，比全局 7 种宽）。 */
    val VIDEO_EXTS = setOf(
        "mp4", "mkv", "avi", "mov", "wmv", "flv", "webm", "m4v", "ts", "m2ts",
        "mpg", "mpeg", "rmvb", "3gp"
    )

    val BAD_SIBLING = listOf(
        "sample", "trailer", "featurette", "extras", "behind", "interview", "teaser", "deleted"
    )

    val BAD_COVER = listOf(
        "fanart", "backdrop", "landscape", "logo", "clearart", "thumb", "banner", "disc"
    )

    /** 这条格式记录能不能直接抽帧？平面 2D（`PLANE_2D` 或历史 `"2D/..."`）与空串才抽，球面/鱼眼跳过。 */
    fun isFrameExtractable(detectedFormat: String): Boolean {
        val fmt = detectedFormat.trim()
        if (fmt.isEmpty()) return true
        val proj = fmt.substringBefore('/').trim().uppercase()
        return proj == "PLANE_2D" || proj == "2D"
    }

    /** 立体布局 token（`PLANE_2D/SBS/FLAT` → `SBS`）；SBS 取左目、TAB 取上目再裁 16:9。 */
    fun stereoLayoutOf(detectedFormat: String): String =
        detectedFormat.split('/').getOrNull(1)?.trim()?.uppercase().orEmpty()

    /**
     * 去掉扩展名时只剥最后一个 `/` 或 `\` **之后**的点。
     * 原来整条 URL `substringBeforeLast('.')` 对无扩展名地址（DLNA 常见
     * `http://192.168.1.5:8096/Videos/id/stream`）会把 base 截成 `http://192`，后续候选全废。
     */
    fun baseWithoutExt(pathOrUrl: String): String {
        val clean = pathOrUrl.substringBefore('?').substringBefore('#')
        val slash = clean.lastIndexOfAny(charArrayOf('/', '\\'))
        val dot = clean.lastIndexOf('.')
        return if (dot > slash + 1 && dot < clean.length - 1) clean.substring(0, dot) else clean
    }

    fun hasMainVideoExt(name: String): Boolean {
        val clean = name.substringBefore('?').substringBefore('#')
        return clean.substringAfterLast('.', "").lowercase() in VIDEO_EXTS
    }

    fun isMainVideoFile(name: String): Boolean {
        if (!hasMainVideoExt(name)) return false
        val low = name.lowercase()
        return BAD_SIBLING.none { low.contains(it) }
    }

    fun isBadCoverName(fileName: String): Boolean {
        val low = fileName.lowercase()
        return BAD_COVER.any { low.contains(it) }
    }

    /**
     * 网络目录级海报放行条件（在调用方已确认有 `<stem>.nfo` / `movie.nfo` 或同名 `<stem>` 图之后调用）：
     * 目录里**正片**恰好 1 条（排除 sample/trailer、扩展名走宽表）。
     */
    fun networkDirIsMovie(fileNames: List<String>): Boolean =
        fileNames.count { isMainVideoFile(it) } == 1

    /**
     * 这一帧是不是「什么都看不出来的黑场/纯色板」。
     * 3.0.4 修正：原来只看 `avg < 24` 就判黑场——黑底亮网格或夜景灯光 `avg≈23.9`、但 `maxL=230`
     * 有鲜明亮部，照样被当黑场扔掉。黑场必须「又暗、又没有亮部」（avg<24 且 maxL<48）。
     */
    fun isBlankFrame(avgLuma: Double, minLuma: Int, maxLuma: Int): Boolean {
        if (avgLuma < 24.0 && maxLuma < 48) return true
        if (maxLuma - minLuma < 14 && avgLuma < 40.0) return true
        return false
    }
}
