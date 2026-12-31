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
        "sample", "trailer", "featurette", "extras", "behind", "interview", "teaser", "deleted",
        // 3.0.5（TODO-20）：中文刮削目录常见伴生视频。「预告片.mp4 / 花絮.mp4」以前被当成第二部正片，
        // 把目录正片数顶到 2，`poster.jpg` 当场被拦掉。只收 ≥2 个汉字的完整词，不碰 sp/pv 短子串。
        "预告", "片花", "花絮", "特典"
    )

    /** 海报图片扩展名（含老 Kodi/XBMC 的 `.tbn`）；查找一律小写比对，命中后用列表里的原始大小写回读。 */
    val POSTER_IMAGE_EXTS = listOf("jpg", "jpeg", "png", "webp", "tbn")

    val BAD_COVER = listOf(
        "fanart", "backdrop", "landscape", "logo", "clearart", "thumb", "banner", "disc"
    )

    /** 版本/剪辑标记后缀：用于把 `Film.Extended.mkv` 与 `Film.mkv` 归为同一部片，而不是第二部正片。 */
    private val EDITION_TAIL = Regex(
        """[.\s_-]+(extended(?:\.cut)?|extended cut|director'?s\.cut|director'?s cut|directors?\.cut|directors? cut|dc|unrated|theatrical|remastered|final\.cut|final cut|repack|proper)$""",
        RegexOption.IGNORE_CASE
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

    /** 同一目录里目录级 `poster.jpg` / `poster.png` 能否共享给本条：判据本体见 [allowFolderPoster]。 */
    fun networkDirIsMovie(fileNames: List<String>): Boolean =
        allowFolderPoster(fileNames, nfoPresent = false)

    /**
     * 把文件名剥成「同一部电影」的归组键：去掉扩展名与结尾的版本/剪辑标记
     * （`Extended` / `Director's Cut` / `Remastered` / `Unrated` 等）。
     * 于是 `FilmC.mkv` 与 `FilmC.Extended.mkv` 同键（一部片两个版本，可共用该目录海报），
     * 而 `MovieA.mkv` 与 `MovieB.mkv` 不同键（两部不同片，不把一张 `poster.jpg` 贴给两部片）。
     */
    fun editionGroupKey(fileName: String): String {
        val clean = fileName.substringBefore('?').substringBefore('#')
            .substringAfterLast('/').substringAfterLast('\\')
        var s = (if (clean.contains('.')) clean.substringBeforeLast('.') else clean).lowercase().trim()
        repeat(3) {
            val next = EDITION_TAIL.replace(s, "").trim()
            if (next == s) return s
            s = next
        }
        return s
    }

    /**
     * 3.0.5（TODO-20）：目录级海报放行判据（本地与网络同一套，入参是目录里的**文件名列表**）：
     * - 有 `.nfo` 刮削文件 → 放行；
     * - 正片（排 sample/trailer/中文预告花絮）只归成一个电影组 → 放行（含 1 部片 + 1 个中文预告、
     *   以及同一片的正片 + Extended 剪辑版）；
     * - 两个及以上不同电影组 → 拒绝（防平铺多片目录几十格共用一张 `poster.jpg`）；
     * - 正片数 0（目录里全是预告片、或视频列表查询为空/扩展名未识别）→ 看目录规模兜底：
     *   有 1..3 个视频且杂物外图片 ≤ 6 张放行；一个视频都没列出时，杂物外图片在 1..4 张之间才放行
     *   （典型单片目录 1 张 `poster.jpg` 会放行，20 张照片的相册不会放行）。
     */
    fun allowFolderPoster(fileNames: List<String>, nfoPresent: Boolean = false): Boolean {
        if (nfoPresent || fileNames.any { it.endsWith(".nfo", ignoreCase = true) }) return true
        val mainVideos = fileNames.filter { isMainVideoFile(it) }
        val groups = mainVideos.map { editionGroupKey(it) }.toSet()
        if (groups.size == 1) return true
        val nonJunkImages = fileNames.filter { isPosterImageFile(it) && !isBadCoverName(it) }
        if (groups.size >= 2) return false
        val allVideos = fileNames.count { hasMainVideoExt(it) }
        if (allVideos in 1..3) return nonJunkImages.size <= 6
        return nonJunkImages.size in 1..4
    }

    fun isPosterImageFile(name: String): Boolean {
        val clean = name.substringBefore('?').substringBefore('#')
        val ext = clean.substringAfterLast('.', "").lowercase()
        return ext.isNotEmpty() && ext in POSTER_IMAGE_EXTS
    }

    /**
     * 目录里该先读哪一个 `.nfo`（优先片名 `.nfo`，其次 `movie.nfo`，再其次 `<目录名>.nfo`）。
     * 返回 `fileNames` 里的原始大小写文件名；没有则 null。
     */
    fun pickNfoFileName(fileNames: List<String>, stems: List<String>, folderName: String): String? {
        val byLower = LinkedHashMap<String, String>()
        for (f in fileNames) byLower.putIfAbsent(f.lowercase(), f)
        for (s in stems) {
            if (s.isBlank()) continue
            byLower[("${s}.nfo").lowercase()]?.let { return it }
        }
        byLower["movie.nfo"]?.let { return it }
        if (folderName.isNotBlank()) {
            byLower[("${folderName}.nfo").lowercase()]?.let { return it }
        }
        return null
    }

    /** 从 `.nfo` 正文提取 `<poster>` 与 `<thumb ...>` 标签里的值（支持 tinyMediaManager 的 `aspect` 属性）。 */
    fun parseNfoPosterRefs(nfoText: String): List<String> {
        val out = LinkedHashSet<String>()
        for (tag in listOf("poster", "thumb")) {
            val re = Regex("<$tag(?:\\s[^>]*)?>\\s*([^<]+?)\\s*</$tag\\s*>", RegexOption.IGNORE_CASE)
            for (m in re.findAll(nfoText)) {
                val v = m.groupValues[1].trim()
                if (v.isNotEmpty()) out.add(v)
            }
        }
        return out.toList()
    }

    /**
     * 在**已列出的真实文件名**里挑出要试的海报文件名（按优先级、去重、保留服务端原始大小写）。
     * 因为返回的文件名都真实存在于目录列表里，命中的第一张几乎 1 次读取就拿到，不用逐扩展名盲猜 404。
     *
     * 顺序：① `<片名>-poster` / `<片名>`（不受目录门限制）→ ② `.nfo` 指向的本地图（不受目录门限制）
     * → ③（仅当 [allowFolderPoster] 放行）`<目录名>-poster` / `<目录名>` / `poster` / `folder` / `cover` / `movie`
     * 全扩展名与大小写变体 → ④ 目录里唯一一张非杂物图。
     */
    fun pickNetworkPosterFiles(
        fileNames: List<String>,
        stems: List<String>,
        folderName: String,
        nfoImageRefs: List<String> = emptyList(),
        nfoPresent: Boolean = false
    ): List<String> {
        val byLower = LinkedHashMap<String, String>()
        for (f in fileNames) byLower.putIfAbsent(f.lowercase(), f)
        val out = LinkedHashSet<String>()
        val usedBaseNames = mutableListOf<String>()

        fun addExactByBase(base: String) {
            if (base.isBlank()) return
            for (ext in POSTER_IMAGE_EXTS) {
                byLower[("$base.$ext").lowercase()]?.let { out.add(it) }
            }
        }

        for (stem in stems) {
            if (stem.isBlank()) continue
            addExactByBase("$stem-poster")
            addExactByBase("$stem.poster")
            addExactByBase(stem)
        }

        for (ref in nfoImageRefs) {
            if (ref.startsWith("http://", true) || ref.startsWith("https://", true)) continue
            val fname = ref.trim().replace('\\', '/').substringAfterLast('/')
            if (fname.isBlank()) continue
            // 优先按完整文件名精确匹配（大小写无关），匹配不到再按基名扩展名补配
            val exact = byLower[fname.lowercase()]
            if (exact != null) out.add(exact)
            else {
                val base = if (fname.contains('.')) fname.substringBeforeLast('.') else fname
                addExactByBase(base)
            }
            usedBaseNames.add(fname.lowercase())
        }

        if (allowFolderPoster(fileNames, nfoPresent)) {
            if (folderName.isNotBlank()) {
                addExactByBase("$folderName-poster")
                addExactByBase("$folderName.poster")
                addExactByBase(folderName)
            }
            for (b in listOf("poster", "folder", "cover", "movie")) addExactByBase(b)
            val only = fileNames.filter { isPosterImageFile(it) && !isBadCoverName(it) }
            if (only.size == 1) out.add(only[0])
        }
        return out.toList()
    }

    /**
     * 列目录不可用（403/405、无 autoindex、WebDAV 不支持 PROPFIND）或列表不含图名时的有界直探候选。
     * 片名候选在前；目录级 `poster/folder/cover` 只在 [allowFolderProbe]（地址本身是带扩展名的视频文件）时加，
     * 避免 DLNA `.../stream` 无扩展名流去服务器根目录乱探 `poster.jpg`。
     */
    fun networkFallbackCandidates(
        base: String,
        dir: String,
        allowFolderProbe: Boolean
    ): List<String> {
        val out = ArrayList<String>()
        for (ext in listOf("jpg", "jpeg", "png", "webp")) {
            out.add("$base-poster.$ext")
            out.add("$base.$ext")
        }
        if (allowFolderProbe && dir.isNotEmpty()) {
            for (name in listOf("poster", "folder", "cover")) {
                for (ext in listOf("jpg", "png", "webp", "jpeg")) {
                    out.add("$dir$name.$ext")
                }
            }
        }
        return out
    }

    /** 二次采样解码的 `inSampleSize`（2 的幂）：把超大海报长边先降到约 [targetLongEdge] 像素，避免整图解码撑爆内存。 */
    fun inSampleSizeFor(width: Int, height: Int, targetLongEdge: Int): Int {
        if (width <= 0 || height <= 0 || targetLongEdge <= 0) return 1
        var sample = 1
        while (maxOf(width, height) / (sample * 2) >= targetLongEdge && sample < 64) {
            sample *= 2
        }
        return sample
    }

    /**
     * 3.0.6（TODO-21）：有权威目录列表时盲探返回空清单（列表里没有的海报直探必 404）；
     * 列目录不可用或非权威时才给有界盲探清单。纯函数，供 JVM 单测直接验证「权威时不发盲探」。
     */
    fun fallbackCandidatesOrSkip(
        base: String,
        dir: String,
        allowFolderProbe: Boolean,
        authoritativeListing: Boolean
    ): List<String> {
        if (authoritativeListing) return emptyList()
        return networkFallbackCandidates(base, dir, allowFolderProbe)
    }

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
