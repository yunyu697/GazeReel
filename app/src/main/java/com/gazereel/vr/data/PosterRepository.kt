package com.gazereel.vr.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import com.gazereel.vr.core.MediaRef
import com.gazereel.vr.core.SourceType
import com.gazereel.vr.data.db.MediaItemEntity
import com.gazereel.vr.data.db.SourceEntity
import java.io.File
import java.io.FileOutputStream
import java.util.Calendar

/**
 * PRD FR-10 海报 / 预览图。
 *
 * ## V2.19：为什么重写（用户原话「片库的预览图真是难尽，也太敷衍了」）
 *
 * 上一版对**所有**没有同名图片的片子生成同一张渐变封面，中间放文件名首字母。
 * 而片库里绝大多数是 `VID_20260712_143022.mp4` 这种相机命名 —— 首字母全是 **V**。
 * 于是八格片库看起来是八张一模一样的「V」。
 *
 * 那不是「封面不好看」，是**没有信息**：八个格子长得一样就等于没有格子。
 *
 * 现在分两条路：
 *
 * 1. **本地视频真的抽一帧**（[fetchLocalFrame]）。手机视频在 MediaStore 里是
 *    `content://`，`MediaMetadataRetriever.setDataSource(context, uri)` 可以直接读，
 *    不需要 fd 也不需要把整个文件读进来。这才是「预览图」本来该有的样子。
 * 2. 抽不到（网络片源 / 私有目录无权限 / 损坏文件）时，生成**带身份信息**的封面：
 *    色相由文件名散列决定（相邻两条颜色不同），中间是**时刻**，上面是日期，
 *    下面是时长。仍然是「一眼能认出是哪一段」的信息，而不是一个字母。
 *
 * 网络片源为什么不抽帧：SMB / WebDAV 只有自定义 DataSource，没有可交给
 * MediaMetadataRetriever 的 fd；强行整段拉流会在前台播放时抢带宽。
 * 这条限制写在 [MediaIndexer] 的扫描流程里，不是遗漏。
 */
class PosterRepository(private val appContext: Context) {

    companion object {
        private const val POSTER_W = 320
        private const val POSTER_H = 180
        private const val MAX_FILES = 200
        private const val CACHE_KB = 6 * 1024

        /**
         * 封面版本。改生成规则时必须进位——文件名带版本号，旧文件自动失效重生成。
         * 否则用户手机上那批「一个 V」的旧封面会一直留在库里。
         *
         * g3（2.5.1-alpha18）：候选从「同名图片」扩到 `<名>-poster.jpg` 与单条目录的
         * `poster.jpg`。文件名的**选取规则**变了，旧封面必须作废重找，否则用户
         * 永远看不到新找到的那张。
         */
        /**
 * 2.5.3-alpha2：`g3` → `g4`。
 *
 * 光修「怎么找封面」不够：`isCurrent()` 只看文件名里有没有当前代号，旧库里那批
 * **同图或抽帧兜底**的封面带的是 `_g3c_` / `_g3r_`，会被判成「已经是新封面」而跳过 ——
 * 用户装完新版，看到的还是同一批错图，以为白改了。换代就是让旧封面整体作废重取。
 */
private const val GENERATION = "g5"
        /**
         * 2.5.5-alpha3：`g4` → `g5`。
         *
         * 这一版把 **SMB 片源接进封面链**（原来 `SourceType.SMB` 落在 `else` 分支里，
         * 永远只有生成图），并把目录级封面的判据从「数文件」改成「数视频」。
         * 已入库的 `_g4*` 会被 `isCurrent()` 判成「已经是新封面」而跳过 ——
         * 不换代，用户装完新版看到的还是同一批兜底图，等于白改。
         */

        /** 找封面时依次试的图片扩展名。 */
        private val IMAGE_EXTS = arrayOf("jpg", "jpeg", "png", "webp")

        /** 单条目录里认这三个文件名当封面（Jellyfin / Kodi / Infuse 的共同约定）。 */
        private val FOLDER_POSTERS = arrayOf("poster.jpg", "folder.jpg", "cover.jpg")

        /**
         * 文件名里的来源标记：`r` = 真画面（抽帧或同名图片），`c` = 生成的兜底封面。
         *
         * 绘制层要知道这件事：兜底封面**自己已经把日期和时刻画在身上了**，
         * 再压一条身份条就是同一句话写两遍。抽出来的真画面才需要补。
         */
        private const val MARK_FRAME = "_${GENERATION}r_"
        private const val MARK_COVER = "_${GENERATION}c_"

        /** 这个封面是不是「画出来的」而不是「拍出来的」。 */
        fun isGeneratedCover(path: String): Boolean = path.contains(MARK_COVER)

        /** 20260712_143022 这类相机 / 手机命名。 */
        private val COMPACT = Regex("(\\d{4})(\\d{2})(\\d{2})[_-](\\d{2})(\\d{2})(\\d{2})")

        /** 2026-07-12 14.30.22 / 2026-07-12 14:30 这类导出后改名。 */
        private val LOOSE =
            Regex("(\\d{4})-(\\d{2})-(\\d{2})[ _T](\\d{2})[:.](\\d{2})(?:[:.](\\d{2}))?")
    }

    private val dir = File(appContext.filesDir, "posters").apply { mkdirs() }

    /** 2.5.5-alpha4：兜底封面的退避重试账本（见 [PosterRetryStore]）。 */
    private val retry = PosterRetryStore(appContext)
    private val cache = object : LruCache<String, Bitmap>(CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    /** @return mediaId → 封面文件绝对路径；已是最新版本的条目不返回。 */
    fun refresh(
        items: List<MediaItemEntity>,
        source: SourceEntity,
        credentials: SmbCredentials,
        /**
         * 每处理一条之前问一次。抽帧是重活（每条几十毫秒），
         * 用户点「进入 VR」之后必须能立刻停下，否则会和播放抢 CPU。
         */
        shouldContinue: () -> Boolean = { true }
    ): Map<Long, String> {
        val type = runCatching { SourceType.valueOf(source.type) }.getOrDefault(SourceType.LOCAL)
        val out = HashMap<Long, String>()
        val now = System.currentTimeMillis()
        var retried = 0
        var rebuilt = 0
        for (item in items) {
            if (!shouldContinue()) break
            val current = isCurrent(item.posterPath)
            // 2.5.5-alpha4：**「有当前代号」不等于「已是最佳封面」**。
            //
            // 原来这里一句 `if (isCurrent(...)) continue` 就把 `_g5c_`（画出来的兜底图）
            // 和 `_g5r_`（真封面）一起当成终态 —— 网络抖一下、或者刮削晚一步写 poster.jpg，
            // 那张兜底图就永久留在库里，只能等下次换代。现在拆开：
            //   · 真封面（`r`）→ 终态，跳过；
            //   · 兜底图（`c`）→ 走 [PosterRetryStore] 的退避重试，拿到了就换掉。
            val generatedNow = current && isGeneratedCover(item.posterPath)
            if (current && !generatedNow) continue
            val retryKey = retry.keyOf(item.sourceId, item.path)
            val retryNow = generatedNow && retry.allow(retryKey, item.mtime, now)
            if (generatedNow && !retryNow) continue
            val attempt = if (generatedNow) retry.attemptNo(retryKey, item.mtime) else 0
            if (generatedNow) retried++
            val real = when (type) {
                // 2.5.5-alpha3：**SMB 原来落在 `else` 里**，于是网络片源的封面永远是生成图 ——
                // 「刮削了也读不到海报」的根因不是路径拼错，是这个分支根本没进去。
                // 现在 HTTP(S)/WebDAV/DLNA 与 SMB 走同一套候选，读取按协议分派。
                SourceType.WEBDAV, SourceType.HTTP, SourceType.DLNA, SourceType.SMB ->
                    runCatching { fetchNetworkPoster(item.path, credentials) }.getOrNull()
                SourceType.LOCAL ->
                    runCatching { fetchLocalSiblingImage(item) }.getOrNull()
                        ?: runCatching { fetchLocalFrame(item.path) }.getOrNull()
                else -> null
            }
            if (real != null && generatedNow) {
                retry.success(retryKey)
                RunLog.append("poster", "封面重试命中 ← ${item.path}（第 $attempt 次）")
            } else if (real == null && generatedNow) {
                // 还是没有：记一次账、排下一次，**别重画**那张兜底图（同名同内容，白烧 CPU）。
                val nextAt = retry.fail(retryKey, item.mtime, now)
                RunLog.append(
                    "poster",
                    "封面重试排期 ← ${item.path} 第 $attempt 次失败，${
                        ((nextAt - now) / 1000L)
                    }s 后再试"
                )
                continue
            }
            val bitmap = real ?: generateCover(item)
            if (real == null) rebuilt++

            val file = File(dir, fileNameOf(item, generated = real == null))
            val saved = runCatching {
                FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
            }.isSuccess
            if (saved) out[item.id] = file.absolutePath
        }
        retry.prune(now)
        if (retried > 0) {
            RunLog.append(
                "poster",
                "封面重试窗口 · ${source.displayName} 兜底待重试 $retried 部、新画 $rebuilt 张、待排期 ${retry.pendingCount(now)} 部"
            )
        }
        trimFiles()
        return out
    }

    fun load(path: String): Bitmap? {
        if (path.isEmpty()) return null
        cache.get(path)?.let { return it }
        val bitmap = runCatching { BitmapFactory.decodeFile(path) }.getOrNull() ?: return null
        cache.put(path, bitmap)
        return bitmap
    }

    /** 路径里带当前代号的才算「已经是新封面」，否则重新生成。 */
    private fun isCurrent(path: String): Boolean =
        path.isNotEmpty() && path.contains("_$GENERATION") && File(path).isFile

    private fun fileNameOf(item: MediaItemEntity, generated: Boolean): String {
        val mark = if (generated) MARK_COVER else MARK_FRAME
        return "${item.sourceId}$mark%08x".format(item.path.hashCode()) + ".png"
    }

    // ── 本地：逐条命名的封面 → 同名图片 → 单条目录的 poster.jpg → 真实抽帧 ──

    /**
     * 2.5.1-alpha18：按 Jellyfin / Kodi 那套目录约定找封面。
     *
     * 优先级（先命中先返回）：
     * 1. `<名字>-poster.jpg` / `<名字>.poster.jpg` —— 一个文件夹里多部片时唯一不歧义的写法；
     * 2. `<名字>.jpg` 等同名图片 —— V2.19 起就在用的约定；
     * 3. **该目录只有这一条视频时**的 `poster.jpg` / `folder.jpg` / `cover.jpg`；
     * 4. 都不命中 → 调用方去抽帧。
     *
     * 第 3 条为什么要加「只有这一条视频」这个条件：相机目录（`DCIM/Camera`）里几十条
     * `VID_*.mp4` 平铺着，目录级 `poster.jpg` 会变成**几十个格子同一张封面** ——
     * 那正是 V2.19 修掉的「八个格子长一样等于没有格子」。而电影目录（一个文件夹一部片）
     * 恰恰就是这条约定的主场，所以按「目录里同扩展名文件数 == 1」放行。
     */
    private fun fetchLocalSiblingImage(item: MediaItemEntity): Bitmap? {
        // 2.5.3-alpha2：**这一行原来直接 `if (path.startsWith("content://")) return null`**，
        // 而本地条目的 path 恰恰全是 content:// —— 于是刮削图永远被跳过。
        // 现在改用扫描时带回来的真实路径（localPath）来谈「目录」。
        val path = realPathOf(item)
        if (path.startsWith("content://") || path.isBlank()) return null
        val base = path.substringBeforeLast('.')
        val slash = maxOf(base.lastIndexOf('/'), base.lastIndexOf('\\'))
        val dir = if (slash >= 0) base.substring(0, slash + 1) else ""
        val stem = base.substring(slash + 1)

        for (ext in IMAGE_EXTS) {
            for (name in arrayOf("$stem-poster.$ext", "$stem.poster.$ext", "$stem.$ext")) {
                val file = File(dir + name)
                if (!file.isFile) continue
                BitmapFactory.decodeFile(file.absolutePath)?.let { return centerCrop(it) }
            }
        }

        // 3. 电影目录的目录级封面：除了「目录里只有这一条视频」，再加一条
        //    「存在刮削标记」—— tinyMediaManager / Kodi 会在同一目录写 `<stem>.nfo`，
        //    此时目录就是这部电影的目录，`poster.jpg` 不会误伤相机目录里平铺的几十条。
        if (isOnlyVideoInFolder(path) || hasScraperMarker(dir, stem)) {
            for (name in FOLDER_POSTERS) {
                val file = File(dir + name)
                if (!file.isFile) continue
                BitmapFactory.decodeFile(file.absolutePath)?.let { return centerCrop(it) }
            }
        }

        // 4. `.nfo` 里写明了图名的情况（刮削器会把 poster 改成任意名字）。
        fetchNfoPoster(dir, stem)?.let { return it }
        return null
    }

    /**
     * 找封面用的路径：本地真实路径优先，拿不到才退回 `path`（网络源 / 老数据）。
     */
    private fun realPathOf(item: MediaItemEntity): String =
        item.localPath.ifBlank { item.path }

    /** 目录里有没有刮削器留下的 `<stem>.nfo`（或 `movie.nfo`）。 */
    private fun hasScraperMarker(dir: String, stem: String): Boolean =
        File(dir + "$stem.nfo").isFile || File(dir + "movie.nfo").isFile

    /**
     * 读 `<stem>.nfo` 里的 `<poster>` / `<thumb>`，把文件名解析成同目录下的图。
     *
     * 只认同目录内的相对名（刮削器就是这么写的）；如果是 `http` 或绝对路径，跳过 ——
     * 这里不做联网取图，那是网络源分支的事。
     */
    private fun fetchNfoPoster(dir: String, stem: String): Bitmap? {
        val nfo = listOf(File(dir + "$stem.nfo"), File(dir + "movie.nfo"))
            .firstOrNull { it.isFile } ?: return null
        val text = runCatching { nfo.readText() }.getOrNull() ?: return null
        for (tag in arrayOf("poster", "thumb")) {
            val m = Regex("<$tag\\s*>(.*?)</$tag>", RegexOption.IGNORE_CASE).find(text) ?: continue
            val name = m.groupValues[1].trim()
            if (name.isEmpty() || name.startsWith("http") || name.startsWith("/")) continue
            val file = File(dir + name)
            if (!file.isFile) continue
            BitmapFactory.decodeFile(file.absolutePath)?.let { return centerCrop(it) }
        }
        return null
    }

    /** 目录里同扩展名的文件是不是只有这一条；读不到目录时按「不是」处理（宁可不套目录封面）。 */
    private fun isOnlyVideoInFolder(path: String): Boolean {
        val file = File(path)
        val parent = file.parentFile ?: return false
        val ext = file.extension.lowercase()
        if (ext.isEmpty()) return false
        val siblings = runCatching { parent.listFiles() }.getOrNull() ?: return false
        return siblings.count { it.isFile && it.extension.equals(ext, ignoreCase = true) } == 1
    }

    /**
     * 抽一帧真画面。
     *
     * 取 1 秒处而不是第 0 帧：相机片段的开头经常是黑场、转场或镜头盖。
     * `OPTION_CLOSEST_SYNC` 允许就近取关键帧，比逐帧解码快一个数量级。
     */
    private fun fetchLocalFrame(path: String): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            val uri = Uri.parse(path)
            if (uri.scheme == "content") {
                retriever.setDataSource(appContext, uri)
            } else {
                retriever.setDataSource(path)
            }
            val frame = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return null
            centerCrop(frame)
        } catch (t: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** 等比铺满再居中裁切——直接拉伸会把 16:9 拉成 320×180 之外的比例，人脸会变形。 */
    private fun centerCrop(src: Bitmap): Bitmap {
        if (src.width <= 0 || src.height <= 0) return src
        val scale = maxOf(POSTER_W.toFloat() / src.width, POSTER_H.toFloat() / src.height)
        val matrix = Matrix().apply { postScale(scale, scale) }
        val scaled = Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
        val x = ((scaled.width - POSTER_W) / 2).coerceAtLeast(0)
        val y = ((scaled.height - POSTER_H) / 2).coerceAtLeast(0)
        if (scaled.width <= POSTER_W || scaled.height <= POSTER_H) return scaled
        return Bitmap.createBitmap(scaled, x, y, POSTER_W, POSTER_H)
    }

    // ── 网络：同名图片 / 目录级 poster.jpg（HTTP(S) 与 SMB 同一套候选） ─────

    /**
     * 读封面用的 SMB 连接池。与播放的池分开：封面是「扫描期的小文件读」，
     * 复用播放池会让扫描时的失败连带影响正在播的片子。
     */
    private val smbPool by lazy { SmbSessionPool() }

    private fun fetchNetworkPoster(url: String, credentials: SmbCredentials): Bitmap? {
        val base = url.substringBefore('?').substringBefore('#').substringBeforeLast('.')
        // 2.5.5-alpha1：目录级 poster.jpg / folder.jpg / cover.jpg 现在也认。
        // 电影目录（一个文件夹一部片、刮削器放一张 poster.jpg）正是这套约定的主场，
        // 不认它等于「刮削了也读不到封面」。
        // 现在只在**目录里只有这一条视频**、或目录里有刮削标记（`<stem>.nfo` / `movie.nfo`）
        // 时才去取目录级图，相机目录那种几十条平铺的相册不会变成「几十格同一张图」。
        val slash = maxOf(base.lastIndexOf('/'), base.lastIndexOf('\\'))
        val dir = if (slash >= 0) base.substring(0, slash + 1) else ""
        val stem = base.substring(slash + 1)
        // 2.5.1-alpha18：逐条命名的 `<名>-poster.jpg` 优先，其次同名图片。
        val candidates = ArrayList<String>(IMAGE_EXTS.size * 2 + FOLDER_POSTERS.size)
        for (ext in IMAGE_EXTS) {
            candidates += "$base-poster.$ext"
            candidates += "$base.$ext"
        }
        if (dir.isNotEmpty() && networkDirLooksLikeMovie(dir, stem, credentials)) {
            for (name in FOLDER_POSTERS) candidates += dir + name
        }
        for (candidate in candidates) {
            val bytes = remoteBytes(candidate, credentials) ?: continue
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: continue
            return centerCrop(bitmap)
        }
        return null
    }

    /** SMB 的目录/文件都是 UNC（`\\host\share\dir`）；其余按 URL 交给 OkHttp。 */
    private fun isSmb(path: String): Boolean =
        path.startsWith("\\\\") || path.startsWith("smb:", ignoreCase = true)

    private fun remoteBytes(path: String, credentials: SmbCredentials): ByteArray? =
        if (isSmb(path)) smbBytes(path, credentials) else httpBytes(path, credentials)

    private fun httpBytes(url: String, credentials: SmbCredentials): ByteArray? {
        val response = runCatching { LanHttpClient(credentials).request("GET", url) }.getOrNull()
            ?: return null
        if (response.code !in 200..299 || response.body.isEmpty()) return null
        return response.body
    }

    private fun smbBytes(unc: String, credentials: SmbCredentials): ByteArray? {
        val (host, share, relative) = parseUncFull(unc)
        if (host.isBlank() || share.isBlank() || relative.isBlank()) return null
        val ref = MediaRef(0L, SourceType.SMB, host, share, path = relative)
        val file = runCatching { smbPool.openFile(ref, credentials) }.getOrNull() ?: return null
        return try {
            runCatching { file.inputStream.use { it.readBytes() } }.getOrNull()
        } finally {
            runCatching { file.close() }
        }
    }

    /**
     * 目录级封面允许放行的两种情形（与本地 `fetchLocalSiblingImage` 同一套判据）：
     * 目录内**视频**恰好一条，或存在刮削标记文件。判定失败一律返回 false ——
     * 宁可退到同名图/抽帧，也不要把一张目录图糊给几十条片子。
     *
     * 2.5.5-alpha3 修的两处：
     * 1. **列一次目录就够**。原来先逐条 GET 探 `.nfo`（每部片 2 次请求，很多服务器还只回 404），
     *    探不到再列目录 —— 目录一列，nfo 在与不在本来就在列表里，探针是纯浪费。
     * 2. **数视频，不数文件**。判定原先写的是「目录里非目录条目 == 1」，而典型的电影目录
     *    是 `Film.mkv + poster.jpg + movie.nfo + Film.srt` —— 4 个文件，判定 false，
     *    于是「刮削好的电影」永远拿不到目录图。这正是用户反复说的「刮削了还是没封面」。
     */
    private fun networkDirLooksLikeMovie(
        dir: String,
        stem: String,
        credentials: SmbCredentials
    ): Boolean {
        val entries = runCatching { remoteListing(dir, credentials) }.getOrNull() ?: return false
        if (entries.any { !it.second && (it.first.equals("$stem.nfo", true) || it.first.equals("movie.nfo", true)) }) {
            return true
        }
        return entries.count { !it.second && hasVideoExtension(it.first) } == 1
    }

    /** 目录里的条目（名字, 是否目录）。列不出来返回 null，调用方按「不放行」处理。 */
    private fun remoteListing(dir: String, credentials: SmbCredentials): List<Pair<String, Boolean>>? {
        if (isSmb(dir)) {
            val (host, share, folder) = parseUncFull(dir)
            if (host.isBlank() || share.isBlank()) return null
            val ref = MediaRef(0L, SourceType.SMB, host, share, path = "")
            return smbPool.list(ref, credentials, folder).map { it.name to it.isDirectory }
        }
        val base = dir.trimEnd('/') + "/"
        // WebDAV 优先（PROPFIND 一次拿全）；纯 HTTP 目录列表退回 html 索引。
        runCatching { WebDavScanner(credentials).listAll(base) }.getOrNull()?.let { list ->
            return list.map { fileNameOf(it.path) to it.isDirectory }
        }
        runCatching { HttpDirectoryScanner(credentials).list(base) }.getOrNull()?.let { list ->
            return list.map { fileNameOf(it.path) to it.isDirectory }
        }
        return null
    }

    /**
     * 从 URL / UNC 里取**带扩展名的文件名**。
     *
     * 不能用 `titleOf()`：它会把 `.nfo`、`.mkv` 一起当扩展名剥掉，于是判据里
     * `movie.nfo` 变成 `movie`、`Film.mkv` 变成 `Film` —— 视频数恒为 0、
     * 刮削标记永远匹配不上，目录级封面必然被拒。（这一条是 2.5.5-alpha3 实测抓到的：
     * 服务端 PROPFIND 明明白白回了四个条目，判定却一路 false。）
     */
    private fun fileNameOf(urlOrPath: String): String {
        val clean = urlOrPath.substringBefore('?').substringBefore('#')
            .trimEnd('/').substringAfterLast('/').substringAfterLast('\\')
        return runCatching {
            java.net.URLDecoder.decode(clean.replace("+", "%2B"), "UTF-8")
        }.getOrDefault(clean)
    }

    // ── 兜底封面：带身份信息，不是一个字母 ──────────────────────────────

    /**
     * 抽不到画面时画一张「能认出是哪一段」的封面。
     *
     * 三条信息按重要性排：**时刻**（用户记得住的是几点拍的）> 日期 > 时长。
     * 底色由文件名散列决定色相，所以同一批 `VID_...` 也不会是一片同色 ——
     * 片库里「能一眼分开」比「好看」更重要。
     */
    private fun generateCover(item: MediaItemEntity): Bitmap {
        val bitmap = Bitmap.createBitmap(POSTER_W, POSTER_H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val hue = (item.path.hashCode().let { if (it < 0) -it else it } % 360).toFloat()
        val top = Color.HSVToColor(floatArrayOf(hue, 0.42f, 0.30f))
        val bottom = Color.HSVToColor(floatArrayOf(hue, 0.55f, 0.11f))
        val background = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, POSTER_H.toFloat(), top, bottom, Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, POSTER_W.toFloat(), POSTER_H.toFloat(), background)

        // 左侧一道同色系的亮边，与片库格子的选中边框同一套视觉语言。
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.HSVToColor(floatArrayOf(hue, 0.55f, 0.95f))
        }
        canvas.drawRect(0f, 0f, 4f, POSTER_H.toFloat(), edge)

        val stamp = stampOf(item.title)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        if (stamp != null) {
            text.textSize = 20f
            text.alpha = 190
            canvas.drawText(stamp.first, POSTER_W / 2f, 64f, text)

            text.textSize = 58f
            text.alpha = 245
            canvas.drawText(stamp.second, POSTER_W / 2f, 124f, text)
        } else {
            // 名字本身就是线索（GOPR0231 / 导出后的中文名），截断成一行。
            text.textSize = 26f
            text.alpha = 240
            val name = item.title.substringBeforeLast('.').ifBlank { item.title }
            canvas.drawText(if (name.length > 12) name.take(11) + "…" else name, POSTER_W / 2f, 100f, text)
        }

        val footer = buildString {
            if (item.durationMs > 0L) append(formatTime(item.durationMs))
            if (item.width > 0 && item.height > 0) {
                if (isNotEmpty()) append(" · ")
                append("${item.width}×${item.height}")
            }
        }
        if (footer.isNotEmpty()) {
            text.textSize = 18f
            text.alpha = 175
            canvas.drawText(footer, POSTER_W / 2f, 158f, text)
        }

        // 右下角一个小播放三角：让「这是视频」这件事不用猜。
        val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            alpha = 120
        }
        canvas.drawPath(
            Path().apply {
                moveTo(POSTER_W - 30f, POSTER_H - 34f)
                lineTo(POSTER_W - 30f, POSTER_H - 14f)
                lineTo(POSTER_W - 13f, POSTER_H - 24f)
                close()
            },
            glyph
        )
        return bitmap
    }

    /** `VID_20260712_143022` → ("7月12日", "14:30:22")。抽不出来返回 null。 */
    private fun stampOf(raw: String): Pair<String, String>? {
        val base = raw.substringBeforeLast('.').ifBlank { raw }
        val groups = COMPACT.find(base)?.groupValues
            ?: LOOSE.find(base)?.groupValues
            ?: return null
        val year = groups[1].toIntOrNull() ?: return null
        val month = groups[2].toIntOrNull() ?: return null
        val day = groups[3].toIntOrNull() ?: return null
        val hour = groups[4].toIntOrNull() ?: return null
        val minute = groups[5].toIntOrNull() ?: return null
        if (month !in 1..12 || day !in 1..31 || hour !in 0..23 || minute !in 0..59) return null
        val second = groups.getOrNull(6)?.toIntOrNull()?.takeIf { it in 0..59 }
        val thisYear = Calendar.getInstance().get(Calendar.YEAR)
        val date = if (year == thisYear) "${month}月${day}日" else "${year}年${month}月${day}日"
        val time = if (second == null) "%02d:%02d".format(hour, minute)
        else "%02d:%02d:%02d".format(hour, minute, second)
        return date to time
    }

    private fun formatTime(ms: Long): String {
        val total = ms / 1_000L
        return "%02d:%02d".format(total / 60L, total % 60L)
    }

    /** V2.6：片库删掉后，别把属于它的封面留在私有目录里。 */
    fun deleteBySource(sourceId: Long) {
        val prefix = "${sourceId}_"
        dir.listFiles { file -> file.isFile && file.name.startsWith(prefix) }
            ?.forEach { file ->
                cache.remove(file.absolutePath)
                runCatching { file.delete() }
            }
    }

    private fun trimFiles() {
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".png") }
            ?.sortedBy { it.lastModified() } ?: return
        if (files.size <= MAX_FILES) return
        files.take(files.size - MAX_FILES).forEach { runCatching { it.delete() } }
    }
}
