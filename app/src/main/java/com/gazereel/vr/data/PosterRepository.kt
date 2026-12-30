package com.gazereel.vr.data

import android.content.ContentUris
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
import android.os.Build
import android.provider.MediaStore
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
        /** 真实图片海报最长边上限：保持原比例缩放，不再把 2:3 竖海报 centerCrop 成 16:9 一横条。 */
        private const val POSTER_MAX_SIDE = 480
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
private const val GENERATION = "g8"
        /**
         * 2.5.5-alpha7：`g5` → `g6`。
         *
         * `g5` 那一版以为「SMB 已经接进封面链」，实际到手的 `item.path` 是**共享内相对路径**
         * （`Movies\Film\Film.mkv`，见 MediaIndexer.expand），`isSmb()` 只认 `\\host\share`
         * 与 `smb:` 前缀 → 每一条候选都被当成 HTTP URL 丢给 OkHttp，SMB 片源的封面
         * 永远落空、只剩画出来的兜底图。SMB 用户装完 g5 看到的还是同一批兜底图。
         * 修好路径之后的封面与 g5 那张不同，必须换代重取，否则 `isCurrent()` 直接跳过。
         */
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

        /** 视频扩展名：判断「这个目录里还有几条别的片」用（本地与网络共用同一张宽表）。 */
        private val VIDEO_EXTS = PosterRules.VIDEO_EXTS.toTypedArray()

        /** 同目录里这些名字不是「另一部片」：刮削器的样片/预告/花絮。 */
        private val BAD_SIBLING = PosterRules.BAD_SIBLING.toTypedArray()

        /** 兜底取「目录里唯一一张图」时要跳过的杂物图（海报类名字不在此列）。 */
        private val BAD_COVER = PosterRules.BAD_COVER.toTypedArray()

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
        retry.syncGeneration(GENERATION)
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
                // 2.5.5-alpha3：**SMB 原来落在 `else` 里**，于是网络片源的封面永远是生成图。
                // 2.5.5-alpha7：更要命的是 alpha3 只把 SMB 挪进了这个分支，**没换路径**——
                // 索引层给的 `item.path` 是共享内相对路径（`Movies\Film\Film.mkv`），
                // `isSmb()` 认不出它，每条候选都被当成 HTTP URL，SMB 的封面一次都没发出去过。
                // 现在 SMB 先补成 `\\host\share\…` 的完整 UNC 再进同一条候选链。
                SourceType.SMB ->
                    runCatching {
                        fetchNetworkPoster(smbAbsolute(source.address, item.path), credentials, item.artUrl)
                    }.getOrNull()
                SourceType.WEBDAV, SourceType.HTTP, SourceType.DLNA ->
                    runCatching { fetchNetworkPoster(item.path, credentials, item.artUrl) }.getOrNull()
                SourceType.LOCAL ->
                    runCatching { fetchLocalSiblingImage(item) }.getOrNull()
                        ?: runCatching { fetchLocalFrame(item) }.getOrNull()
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
        if (retried > 0) {            RunLog.append(
                "poster",
                "封面重试窗口 · ${source.displayName} 兜底待重试 $retried 部、新画 $rebuilt 张、待排期 ${retry.pendingCount(now)} 部"
            )
        }
        // 孤儿清理移到 MediaIndexer.updatePosters 统一做（拿全库 DB 引用表），这里不删文件。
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

    // ── 本地：目录索引（MediaStore 优先 / File 兜底）→ 逐条命名 → 目录级 → .nfo → 抽帧 ──

    private class Folder(
        val abs: String,
        val rel: String,
        val stem: String,
        val volume: String = ""
    )

    /**
     * 2.5.5-alpha6：**「读不出海报」的根，在这段。**
     *
     * 之前整条「同目录找图」只用 `java.io.File`：`File(dir + "poster.jpg").isFile`。
     * 而 app 只申请了 `READ_MEDIA_VIDEO`，既没有 `READ_MEDIA_IMAGES`，运行期也不去要
     * `MANAGE_EXTERNAL_STORAGE` —— 分区存储下 MediaStore 能看见视频，`File` 却连
     * `/storage/emulated/0/Movies/…` 都 stat 不到，`isFile` 恒 false。
     *
     * 这也解释了我们自己的测试为什么一直「看起来是好的」：模拟器每次装完都手工
     * `adb shell appops set com.gazereel.vr MANAGE_EXTERNAL_STORAGE allow`，于是
     * File 能读、海报能出；真机没这一步，永远是生成封面。用户连着几轮问「读不出海报」，
     * 是**权限路径**的问题，不是候选文件名的问题。
     *
     * 现在：目录索引以 **MediaStore.Images** 为主（content://，只需 READ_MEDIA_IMAGES），
     * File 列表只在「已经拿到所有文件访问」时作为兜底。索引按**小写文件名**建，
     * `Poster.JPG` / `poster.JPG` 与 `poster.jpg` 等价 —— 刮削器写大写扩展名的以前全漏。
     */
    private fun openStream(uri: Uri): java.io.InputStream? =
        runCatching { appContext.contentResolver.openInputStream(uri) }.getOrNull()

    private fun decodeStream(open: () -> java.io.InputStream?): Bitmap? =
        runCatching { open()?.use { BitmapFactory.decodeStream(it) } }.getOrNull()

    /**
     * 小写文件名 → 打开方式。MediaStore 查不到（无图片权限 / 未入库）时退回目录列表。
     * 3.0.4：查询与拼 URI 都走**对应卷**的 content URI——外置 SD 卡上图片的 `_id`
     * 挂在 SD 卷下，拼到主卷 `EXTERNAL_CONTENT_URI` 上要么查不到、要么 open 报错。
     */
    private fun imageIndex(
        absDir: String,
        relDir: String,
        volume: String = ""
    ): Map<String, () -> java.io.InputStream?> {
        val out = HashMap<String, () -> java.io.InputStream?>()
        val relKey = relDir.trimEnd('/')
        if (relKey.isNotBlank()) {
            val imagesBase = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && volume.isNotBlank()) {
                MediaStore.Images.Media.getContentUri(volume)
            } else {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            }
            val proj = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME)
            runCatching {
                appContext.contentResolver.query(
                    imagesBase,
                    proj,
                    "${MediaStore.Images.Media.RELATIVE_PATH} IN (?, ?)",
                    arrayOf("$relKey/", relKey),
                    null
                )?.use { c ->
                    val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                    val nameCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                    while (c.moveToNext()) {
                        val name = c.getString(nameCol) ?: continue
                        val uri = ContentUris.withAppendedId(imagesBase, c.getLong(idCol))
                        val key = name.lowercase()
                        if (!out.containsKey(key)) out[key] = { openStream(uri) }
                    }
                }
            }
        }
        if (out.isEmpty() && absDir.isNotBlank()) {
            runCatching { File(absDir).listFiles() }.getOrNull()?.forEach { f ->
                if (f.isFile && f.extension.lowercase() in IMAGE_EXTS) {
                    val key = f.name.lowercase()
                    if (!out.containsKey(key)) {
                        out[key] = { runCatching { f.inputStream() }.getOrNull() }
                    }
                }
            }
        }
        return out
    }

    /** 按基名在索引里找图：扩展名大小写无关，`.tbn` 是老 XBMC 的约定。 */
    private fun fromIndex(index: Map<String, () -> java.io.InputStream?>, base: String): Bitmap? {
        for (ext in IMAGE_EXTS + "tbn") {
            val open = index[("$base.$ext").lowercase()] ?: continue
            decodeStream(open)?.let { return it }
        }
        return null
    }

    /** 绝对路径 → 外部存储相对路径（`Movies/Xxx/`）；不在外部存储根下才返回空串。 */
    private fun relDirOf(absDir: String): String {
        val root = android.os.Environment.getExternalStorageDirectory().absolutePath.trimEnd('/') + "/"
        return when {
            absDir.startsWith(root) -> absDir.substring(root.length)
            absDir.startsWith("/sdcard/") -> absDir.substring("/sdcard/".length)
            // 外置 SD 卡 /storage/XXXX-XXXX/...：剥掉卷根，别返回空串逼它退到 File.listFiles()。
            absDir.startsWith("/storage/") &&
                !absDir.startsWith("/storage/emulated/0/") -> {
                val afterStorage = absDir.removePrefix("/storage/")
                afterStorage.substringAfter('/', "")
            }
            else -> ""
        }
    }

    /**
     * 这条片子的目录：本地条目用 `localPath`；`localPath` 为空（老库 / 云端条目）
     * 就拿 `content://` 回 MediaStore 问它自己的 `RELATIVE_PATH` 与显示名。
     * 3.0.4：优先读 MediaStore 的 `RELATIVE_PATH`（SD 卡上它是相对**本卷根**的路径，
     * 与 MediaStore.Images 同一口径），同时带回 `VOLUME_NAME`；目录里带点（`Dr. Stone`）
     * 也不会再被 `substringBeforeLast('.')` 截错目录名。
     */
    private fun locateFolder(item: MediaItemEntity): Folder? {
        val local = item.localPath
        var msRel = ""
        var msName = ""
        var volume = ""
        val uri = runCatching { Uri.parse(item.path) }.getOrNull()
        if (uri != null && uri.scheme == "content") {
            val proj = ArrayList<String>().apply {
                add(MediaStore.Video.Media.RELATIVE_PATH)
                add(MediaStore.Video.Media.DISPLAY_NAME)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    add(MediaStore.Video.Media.VOLUME_NAME)
                }
            }.toTypedArray()
            runCatching {
                appContext.contentResolver.query(uri, proj, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        msRel = c.getString(0).orEmpty()
                        msName = c.getString(1).orEmpty()
                        if (proj.size > 2) volume = c.getString(2).orEmpty()
                    }
                }
            }
        }
        if (local.startsWith("/")) {
            val slash = local.lastIndexOf('/')
            if (slash < 0) return null
            val abs = local.substring(0, slash + 1)
            val stem = local.substring(slash + 1).substringBeforeLast('.')
            val rel = (msRel.ifBlank { relDirOf(abs) }).trimEnd('/') + "/"
            return Folder(abs, if (rel == "/") "" else rel, stem, volume)
        }
        if (msRel.isBlank() || msName.isBlank()) return null
        val root = android.os.Environment.getExternalStorageDirectory().absolutePath.trimEnd('/') + "/"
        return Folder(root + msRel, msRel, msName.substringBeforeLast('.'), volume)
    }

    /** 目录里有没有刮削器留下的 `<stem>.nfo`（或 `movie.nfo`）。无文件权限时会返回 false。 */
    private fun hasScraperMarker(dir: String, stem: String): Boolean =
        File(dir + "$stem.nfo").isFile || File(dir + "movie.nfo").isFile

    /** 正片还是花絮：`sample` / `trailer` / 花絮命名不算「这个目录里有几部片」。 */
    private fun isMainVideo(name: String): Boolean {
        val n = name.lowercase()
        return BAD_SIBLING.none { n.contains(it) }
    }

    /**
     * 这个目录是不是「一部电影一个文件夹」。
     *
     * 判据放宽了两处（都是真机常见布置）：
     * 1. 目录里除正片外还躺着 `sample.mkv` / `trailer.mp4` 时，老判据「同扩展名只有 1 条」
     *    直接判否 —— 于是这类刮削好的电影永远读不到 `poster.jpg`；
     * 2. 目录读不到（分区存储没给所有文件访问）时，改问 MediaStore 同一目录里有几条视频。
     */
    private fun isMovieFolder(folder: Folder): Boolean {
        if (hasScraperMarker(folder.abs, folder.stem)) return true
        val names = runCatching { File(folder.abs).list() }.getOrNull()
        if (names != null) {
            val videos = names.filter {
                it.substringAfterLast('.').lowercase() in VIDEO_EXTS && isMainVideo(it)
            }
            return videos.size <= 1
        }
        if (folder.rel.isBlank()) return false
        var count = 0
        var readable = false
        runCatching {
            appContext.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Video.Media.DISPLAY_NAME),
                "${MediaStore.Video.Media.RELATIVE_PATH} = ?",
                arrayOf(folder.rel),
                null
            )?.use { c ->
                readable = true
                while (c.moveToNext()) {
                    if (isMainVideo(c.getString(0).orEmpty())) count++
                }
            }
        }
        return readable && count == 1
    }

    /**
     * 按 Jellyfin / Kodi 那套目录约定找封面（先命中先返回）：
     * 1. `<名字>-poster` / `<名字>.poster` / `<名字>`；
     * 2. 电影目录再试 `poster` / `folder` / `cover` / `movie` / `<目录名>`；
     * 3. `.nfo` 里写明的图名（`<thumb aspect="poster">` 这种带属性的也要认）；
     * 4. 电影目录里只有一张「不像杂物」的图 → 就是它；
     * 5. 都不命中 → 调用方去抽帧。
     */
    private fun fetchLocalSiblingImage(item: MediaItemEntity): Bitmap? {
        val folder = locateFolder(item) ?: return null
        val index = imageIndex(folder.abs, folder.rel, folder.volume)
        if (index.isEmpty()) return null
        val stem = folder.stem
        val folderName = folder.abs.trimEnd('/').substringAfterLast('/')
        val movieFolder = isMovieFolder(folder)

        // 真海报保留原比例（竖版 2:3 不再裁成 16:9 横条），抽帧才 centerCrop。
        for (base in arrayOf("$stem-poster", "$stem.poster", stem)) {
            fromIndex(index, base)?.let { return fitPoster(it) }
        }
        if (movieFolder) {
            val folderBases = arrayOf(
                "poster", "folder", "cover", "movie", "$folderName-poster", folderName
            ).filter { it.isNotBlank() }
            for (base in folderBases) {
                fromIndex(index, base)?.let { return fitPoster(it) }
            }
        }
        fetchNfoPoster(folder, index)?.let { return fitPoster(it) }
        if (movieFolder) {
            val only = index.keys.filter { name ->
                IMAGE_EXTS.any { name.endsWith(".$it") } && BAD_COVER.none { name.contains(it) }
            }
            if (only.size == 1) {
                fromIndex(index, only[0].substringBeforeLast('.'))?.let { return fitPoster(it) }
            }
        }
        return null
    }

    /**
     * 读 `<stem>.nfo` / `movie.nfo` 里的 `<poster>` / `<thumb>`。
     *
     * 2.5.5-alpha6：正则原来写死 `<thumb>`，而 tinyMediaManager 写的是
     * `<thumb aspect="poster">poster.jpg</thumb>` —— 带属性一律不匹配，这一路等于不存在。
     * 现在允许标签带任意属性；名字交给 [fromIndex] 按扩展名与大小写重试。
     */
    private fun fetchNfoPoster(folder: Folder, index: Map<String, () -> java.io.InputStream?>): Bitmap? {
        val nfo = listOf(File(folder.abs + "${folder.stem}.nfo"), File(folder.abs + "movie.nfo"))
            .firstOrNull { it.isFile } ?: return null
        val text = runCatching { nfo.readText() }.getOrNull() ?: return null
        for (tag in arrayOf("poster", "thumb")) {
            val re = Regex("<$tag(?:\\s[^>]*)?>\\s*([^<]+?)\\s*</$tag>", RegexOption.IGNORE_CASE)
            for (m in re.findAll(text)) {
                val raw = m.groupValues[1].trim()
                if (raw.isEmpty() || raw.startsWith("http") || raw.startsWith("/")) continue
                fromIndex(index, raw.substringBeforeLast('.'))?.let { return it }
            }
        }
        return null
    }

    /**
     * 抽一帧真画面。
     *
     * 取 1 秒处而不是第 0 帧：相机片段的开头经常是黑场、转场或镜头盖。
     * `OPTION_CLOSEST_SYNC` 允许就近取关键帧，比逐帧解码快一个数量级。
     *
     * 2026-12-19：**两条早退**。实机截图里 `t` / `t2` / `test-180-sbs` 那几格的封面
     * 是一块纯黑 —— 抽帧确实成功了，成功的是一帧黑场，于是它被当成「真封面」存下来，
     * 此后 `isCurrent` 判定它是终态，永远不会被换掉。
     *
     * ① 沉浸格式（360 / 180 / 220 / 270 / 鱼眼，含 SBS / TAB 排布）不抽帧：
     *    抽出来是一帧等距柱状或双通道画面，居中裁到 320×180 之后只剩中间一块畸变内容，
     *    「这是哪一部」根本认不出来，比一张有时刻和色相的兜底图还差。
     *    判据直接读 `detectedFormat`，不靠宽高比 —— 2.39:1 的宽银幕电影也会踩到 2:1 附近，
     *    按比例判会误伤普通片子。
     * ② 抽出来的帧如果是黑场/纯色板，直接丢弃，交给 [generateCover] 画那张
     *    「时刻 + 色相」的兜底图。
     */
    private fun fetchLocalFrame(item: MediaItemEntity): Bitmap? {
        val fmt = item.detectedFormat.trim()
        // 3.0.4：原来写 `!fmt.startsWith("2D")`，而入库串是 `projection.name/...` =
        // `PLANE_2D/MONO/FLAT`——所有高置信度识别为 2D 的普通电影全被误判成非 2D 拒抽帧，
        // 只有 `detectedFormat == ""`（文件名没认出格式）的片子抽得出帧，所以同目录一半有一切二。
        if (!PosterRules.isFrameExtractable(fmt)) return null
        val retriever = MediaMetadataRetriever()
        return try {
            val uri = Uri.parse(item.path)
            if (uri.scheme == "content") {
                retriever.setDataSource(appContext, uri)
            } else {
                retriever.setDataSource(item.path)
            }
            val frame = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return null
            // 平面 3D（SBS 左右 / TAB 上下）取单目再裁，避免双眼并排或上下拼压成一条。
            val single = when (PosterRules.stereoLayoutOf(fmt)) {
                "SBS" -> if (frame.width >= 2) Bitmap.createBitmap(frame, 0, 0, frame.width / 2, frame.height) else frame
                "TAB" -> if (frame.height >= 2) Bitmap.createBitmap(frame, 0, 0, frame.width, frame.height / 2) else frame
                else -> frame
            }
            if (looksBlank(single)) return null
            centerCrop(single)
        } catch (t: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * 这一帧是不是「什么都看不出来」。
     *
     * 缩到 32×18 再算：整帧平均亮度 < 24 判为黑场（相机开头、VR 片头黑场、导出的黑底）；
     * 明暗跨度 < 14 且整体偏暗判为纯色板/镜头盖。两条都只否掉「不可能认得出」的帧，
     * 一张正常但昏暗的夜景（平均亮度三十几、有灯有影）仍然留得住。
     */
    private fun looksBlank(src: Bitmap): Boolean {
        if (src.width <= 0 || src.height <= 0) return true
        val w = 32
        val h = 18
        val small = Bitmap.createScaledBitmap(src, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== src) runCatching { small.recycle() }
        var sum = 0.0
        var minL = 255
        var maxL = 0
        for (p in px) {
            val l = (Color.red(p) * 299 + Color.green(p) * 587 + Color.blue(p) * 114) / 1000
            sum += l
            if (l < minL) minL = l
            if (l > maxL) maxL = l
        }
        val avg = sum / px.size
        return PosterRules.isBlankFrame(avg, minL, maxL)
    }

    /** 真实图片海报按原比例缩到长边 ≤ [POSTER_MAX_SIDE]，不放大也不改宽高比。 */
    private fun fitPoster(src: Bitmap): Bitmap {
        if (src.width <= 0 || src.height <= 0) return src
        val longest = maxOf(src.width, src.height)
        if (longest <= POSTER_MAX_SIDE) return src
        val scale = POSTER_MAX_SIDE.toFloat() / longest
        return Bitmap.createScaledBitmap(
            src,
            (src.width * scale).toInt().coerceAtLeast(1),
            (src.height * scale).toInt().coerceAtLeast(1),
            true
        )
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

    private fun fetchNetworkPoster(
        url: String,
        credentials: SmbCredentials,
        artUrl: String = ""
    ): Bitmap? {
        // 3.0.4：服务端自带封面（DLNA albumArtURI）优先——比文件名猜测准得多。
        if (artUrl.isNotBlank()) {
            val bytes = remoteBytes(artUrl, credentials)
            if (bytes != null) {
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (bitmap != null) return fitPoster(bitmap)
            }
        }
        // 3.0.4：只剥最后一个 `/` 或 `\` 之后的扩展名；无扩展名流地址不再把 base 截到 `http://192`。
        val base = PosterRules.baseWithoutExt(url)
        // 2.5.5-alpha1：目录级 poster.jpg / folder.jpg / cover.jpg 现在也认。
        // 电影目录（一个文件夹一部片、刮削器放一张 poster.jpg）正是这套约定的主场，
        // 不认它等于「刮削了也读不到封面」。
        // 现在只在**目录里只有这一条视频**、或目录里有刮削标记（`<stem>.nfo` / `movie.nfo`）
        // 时才去取目录级图，相机目录那种几十条平铺的相册不会变成「几十格同一张图」。
        val slash = maxOf(base.lastIndexOf('/'), base.lastIndexOf('\\'))
        val dir = if (slash >= 0) base.substring(0, slash + 1) else ""
        val stem = base.substring(slash + 1)
        // URL 里 stem 是百分号编码（%E7%94%B5…），而 remoteListing 返回的是解码后的文件名——
        // 比 nfo / 目录判定前必须先解码，否则中文电影目录的 `<片名>.nfo` 永远配不上。
        val stemName = fileNameOf(stem)
        // 2.5.1-alpha18：逐条命名的 `<名>-poster.jpg` 优先，其次同名图片。
        val candidates = ArrayList<String>(IMAGE_EXTS.size * 2 + FOLDER_POSTERS.size)
        for (ext in IMAGE_EXTS) {
            candidates += "$base-poster.$ext"
            candidates += "$base.$ext"
        }
        if (dir.isNotEmpty() && networkDirLooksLikeMovie(dir, stem, stemName, credentials)) {
            for (name in FOLDER_POSTERS) candidates += dir + name
        }
        for (candidate in candidates) {
            val bytes = remoteBytes(candidate, credentials) ?: continue
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: continue
            return fitPoster(bitmap)
        }
        // 一条都没读到：把「探测了哪条、按什么协议走」写进运行日志。上一版这里全静默，
        // 于是「SMB 的候选其实被当成 HTTP URL」这件事在日志里一个字都看不到。
        if (candidates.isNotEmpty()) {
            RunLog.append(
                "poster",
                "网络封面未命中 ← ${candidates.first()} · 共 ${candidates.size} 条 · " +
                    (if (isSmb(candidates.first())) "SMB" else "HTTP")
            )
        }
        return null
    }

    /** SMB 的目录/文件都是 UNC（`\\host\share\dir`）；其余按 URL 交给 OkHttp。 */
    private fun isSmb(path: String): Boolean =
        path.startsWith("\\\\") || path.startsWith("smb:", ignoreCase = true)

    /**
     * 2.5.5-alpha7：把 SMB 条目补成完整 UNC。
     *
     * `MediaIndexer.expand` 存进库里的是**共享内相对路径**（`Movies\Film\Film.mkv`），
     * 因为播放侧（`SmbRandomAccessSource`）自己带 host / share。封面链拿到的也是这个
     * 相对路径，而 [isSmb] 只认 `\\host\share`，于是每条候选都被当成 HTTP URL ——
     * SMB 片源的封面请求一次都没真正发到共享上，这就是「刮削好了还是没海报」的落点。
     */
    private fun smbAbsolute(address: String, path: String): String {
        if (isSmb(path)) return path
        val (host, share, _) = parseUncFull(address)
        if (host.isBlank() || share.isBlank()) return path
        val rel = path.trim().replace('/', '\\').trimStart('\\')
        if (rel.isBlank()) return path
        return "\\\\$host\\$share\\$rel"
    }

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
        stemName: String,
        credentials: SmbCredentials
    ): Boolean {
        val entries = runCatching { remoteListing(dir, credentials) }.getOrNull() ?: return false
        val files = entries.filter { !it.second }.map { it.first }
        if (files.any {
            it.equals("$stem.nfo", true) || it.equals("$stemName.nfo", true) || it.equals("movie.nfo", true)
        }) {
            return true
        }
        // 3.0.4：原来用全局 hasVideoExtension（只有 7 种后缀）且不排 sample/trailer——
        // 正片是 .mpg/.m2ts 或多一个 sample.mkv 都会让 `== 1` 不成立，旁边的 poster.jpg 被拦掉。
        return PosterRules.networkDirIsMovie(files)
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

    /**
     * 3.0.4：只删**数据库没有任何行引用**的孤儿 .png（给刚写出还没落库的文件留 60s 余量）。
     * 绝不按 200 张一刀切删仍被引用的海报：DB 里 `poster_path` 字符串没变，Room 不会发新值，
     * VR 侧 `posterLoader` 解码不到文件就直接掉回通用占位图——正是「有的显示、有的不显示」且时好时坏。
     */
    fun trimFiles(protectedPaths: Set<String>) {
        val now = System.currentTimeMillis()
        val orphans = dir.listFiles { file ->
            file.isFile && file.name.endsWith(".png") &&
                file.absolutePath !in protectedPaths && now - file.lastModified() > 60_000L
        }?.sortedBy { it.lastModified() } ?: return
        orphans.forEach { file ->
            cache.remove(file.absolutePath)
            runCatching { file.delete() }
        }
    }
}
