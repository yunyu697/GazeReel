package com.gazereel.vr.player

import android.content.ContentResolver
import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.gazereel.vr.core.MediaRef
import com.gazereel.vr.core.SourceType
import com.gazereel.vr.data.MediaAccess
import com.gazereel.vr.data.RandomAccessSourceFactory
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

data class SubtitleCue(val startMs: Long, val endMs: Long, val text: String)

/**
 * SRT / WebVTT 共用的轻量解析器。
 *
 * 不接入 Media3 的 SubtitleParser：1.5.1 的解析入口是「Format + 异步
 * Consumer<CuesWithTiming>」或 parseToLegacySubtitle，产出 androidx Cue /
 * CuesWithTiming，与本类对上层承诺的扁平 (startMs, endMs, text) 列表并不一致；
 * 工厂按 sampleMimeType 分派、需要从字节里嗅探 srt/vtt，且属于 @UnstableApi，
 * 又不能改动 PlayerController（本轮禁止）。接入收益低、牵动面大，故保留手写
 * 并增强健壮性（见下）。
 *
 * 覆盖：UTF-8 BOM、CRLF/CR、可选序号、时间轴含逗号或点号、WebVTT 无小时的
 * MM:SS.mmm、行尾 cue settings、<c>/<v>/<b> 等内联标签与 HTML 实体、以及
 * 「没空行分隔」的紧凑 cue。cueAt 对重叠时间轴合并同屏多行文本。
 */
object SubtitleParser {
    /** 时间戳：H:M:S,ms / H:M:S.ms 或 M:S.ms（可含 1~3 位毫秒）。 */
    private val TS = """\d{1,3}:\d{1,3}:\d{2}[,.]\d{1,3}|\d{1,3}:\d{2}[,.]\d{1,3}"""
    /** 时间轴行：允许行首空白、两端逗号/点号、行尾 cue settings（忽略）。 */
    private val TIME = Regex("""^\s*($TS)\s*-->\s*($TS)""")
    private val TAG = Regex("""<[^>]*>""")
    private val ENTITY = Regex(
        """&(nbsp|amp|lt|gt|quot|apos|lrm|rlm|#\d+|#x[0-9a-fA-F]+);""",
        RegexOption.IGNORE_CASE
    )

    fun parse(bytes: ByteArray): List<SubtitleCue> {
        val lines = decode(bytes).split('\n')
        val cues = mutableListOf<SubtitleCue>()
        var i = 0
        while (i < lines.size) {
            val match = TIME.find(lines[i].trim())
            if (match == null) {
                i++
                continue
            }
            val start = toMs(match.groupValues[1])
            val end = toMs(match.groupValues[2])
            val textLines = mutableListOf<String>()
            var j = i + 1
            while (j < lines.size) {
                val line = lines[j]
                if (line.isBlank() || TIME.find(line.trim()) != null) break
                textLines += cleanLine(line)
                j++
            }
            val text = textLines.joinToString("\n").trim()
            if (text.isNotEmpty() && end > start) {
                cues += SubtitleCue(start, end, text)
            }
            i = j
        }
        return cues.sortedWith(compareBy<SubtitleCue> { it.startMs }.thenBy { it.endMs })
    }

    /** 同一时刻命中多条 cue（重叠时间轴）时合并为多行文本，而不是只取第一条。 */
    fun cueAt(cues: List<SubtitleCue>, positionMs: Long): String? =
        cues.filter { positionMs >= it.startMs && positionMs < it.endMs }
            .map { it.text }
            .distinct()
            .joinToString("\n")
            .takeIf { it.isNotBlank() }

    private fun decode(bytes: ByteArray): String {
        val text = decodeToText(bytes)
        return text.trimStart('\uFEFF')
            .replace("\r\n", "\n")
            .replace('\r', '\n')
    }

    /**
     * 字节 → 文本。**这是「字幕打不开 / 满屏乱码」最常见的现场**。
     *
     * 原来一律按 UTF-8 解。国内电影的外挂字幕大量是 GBK 编码（老字幕组遗留，
     * 或从 Windows 记事本另存的默认编码），用 UTF-8 硬解就是成片的 `锟斤拷`／
     * 问号方块 —— 用户看到的不是「编码不对」，而是「这播放器字幕是坏的」。
     *
     * 顺序：
     * 1. 有 BOM 就信 BOM（UTF-8 / UTF-16LE / UTF-16BE）；
     * 2. 无 BOM 先试 **严格** UTF-8：合法就一定是 UTF-8，纯 ASCII 也从这里过；
     * 3. UTF-8 严格解失败 → GB18030（GBK/GB2312 的超集，覆盖国内常见全部）；
     * 4. 仍失败 → 宽松 UTF-8 兜底，宁可出现替换符也不让整个字幕加载失败。
     *
     * 为什么用「严格解码是否抛异常」做判据，而不是猜编码或统计乱码率：
     * UTF-8 的字节结构约束极强，一段合法 GBK 中文几乎不可能同时是合法 UTF-8，
     * 这个判据几乎没有假阴性；反过来按乱码率猜，短字幕样本太少，判不准。
     */
    private fun decodeToText(bytes: ByteArray): String {
        if (bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xEF &&
            (bytes[1].toInt() and 0xFF) == 0xBB &&
            (bytes[2].toInt() and 0xFF) == 0xBF
        ) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0xFF && b1 == 0xFE) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            if (b0 == 0xFE && b1 == 0xFF) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        decodeStrict(bytes, 0, Charsets.UTF_8)?.let { return it }
        // GB18030 用宽松模式：个别非法字节只丢那一个字，不该让整条轨加载失败。
        runCatching { String(bytes, 0, bytes.size, Charset.forName("GB18030")) }
            .onSuccess { return it }
        return String(bytes, 0, bytes.size, Charsets.UTF_8)
    }

    /** 严格解码：遇到非法字节返回 null，而不是塞 U+FFFD。 */
    private fun decodeStrict(bytes: ByteArray, offset: Int, charset: Charset): String? =
        runCatching {
            charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset))
                .toString()
        }.getOrNull()

    private fun cleanLine(line: String): String =
        decodeEntities(TAG.replace(line, "")).trim()

    private fun decodeEntities(s: String): String = ENTITY.replace(s) { m ->
        when (val e = m.groupValues[1].lowercase()) {
            "nbsp" -> "\u00A0"
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            "lrm" -> "\u200E"
            "rlm" -> "\u200F"
            else -> {
                val n = when {
                    e.startsWith("#x") -> e.drop(2).toIntOrNull(16)
                    e.startsWith("#") -> e.drop(1).toIntOrNull()
                    else -> null
                }
                n?.takeIf { it in 1..0xFFFF }?.toChar()?.toString() ?: m.value
            }
        }
    }

    /** 同时接受 HH:MM:SS,mmm / HH:MM:SS.mmm 与 WebVTT 的 MM:SS.mmm。 */
    private fun toMs(ts: String): Long {
        val parts = ts.trim().split(Regex("""[:,.]"""))
        if (parts.size < 3) return 0L
        val millis = parts.last().padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        val sec = parts[parts.size - 2].toLongOrNull() ?: 0L
        val min = parts[parts.size - 3].toLongOrNull() ?: 0L
        val hour = if (parts.size >= 4) parts[parts.size - 4].toLongOrNull() ?: 0L else 0L
        return (hour * 3_600L + min * 60L + sec) * 1_000L + millis
    }
}

/**
 * PRD FR-12 字幕：优先同目录同名 .srt，其次 .vtt。
 * 复用 RandomAccessSourceFactory，因此 SMB / WebDAV / HTTP / DLNA / 本地
 * 都能用同一条链路读取字幕，不需要为字幕单独写一套网络访问代码。
 */
class SubtitleRepository(
    private val sourceFactory: RandomAccessSourceFactory,
    /** 手机视频是 content://，只有靠它才能顺着同名找字幕，见 [mediaSidecar]。 */
    private val resolver: ContentResolver? = null,
    /** 找字幕是一条「多层查询 + 每层都可能静默返回空」的路，必须能被诊断。 */
    private val log: (String) -> Unit = {}
) {
    companion object {
        private const val MAX_BYTES = 512 * 1024
    }

    fun load(ref: MediaRef): List<SubtitleCue> {
        for (ext in listOf("srt", "vtt")) {
            val target = sidecar(ref, ext) ?: continue
            val cues = runCatching { readCues(target) }.getOrDefault(emptyList())
            if (cues.isNotEmpty()) return cues
        }
        return emptyList()
    }

    /**
     * 2.5.0-alpha2：这一部**真的存在**哪些外挂轨。
     *
     * 控制台的「字幕轨」浮层用它决定列哪几项 —— 片子旁边没有 .srt 就不该画
     * 「外挂 SRT」，按下去什么都不发生的选项比没有更糟。
     * 只做存在性判断（解析一次拿到非空 cues 即算存在），不返回内容。
     */
    fun probe(ref: MediaRef): List<String> =
        listOf("srt", "vtt").filter { ext ->
            sidecar(ref, ext)?.let { target ->
                runCatching { readCues(target) }.getOrDefault(emptyList()).isNotEmpty()
            } ?: false
        }

    /**
     * 按选定的轨加载。[track] 传 `srt` / `vtt` 时**只读那一种**（用户明确选过），
     * 传其它值（`auto`）时退回「srt 优先、其次 vtt」的默认顺序。
     */
    fun load(ref: MediaRef, track: String): List<SubtitleCue> =
        if (track == "srt" || track == "vtt") {
            sidecar(ref, track)?.let { target ->
                runCatching { readCues(target) }.getOrDefault(emptyList())
            } ?: emptyList()
        } else {
            load(ref)
        }

    /**
     * 2.5.0-alpha9：读用户手挑的那一条字幕（SAF 单选的结果）。
     *
     * 与 [load] 的三点不同：
     * - 入口是 `content://`，用 `openInputStream` 读，**不经过** `RandomAccessSourceFactory`
     *   （它按 path/URL 工作，不认 SAF 的树 URI）；
     * - 不做同名匹配，名字对不上也能用 —— 这正是它存在的理由；
     * - 不需要任何存储权限：SAF 授权的那一次读权限足够。
     *
     * 返回 `(显示名, cues)`；读不出来或解析为空时返回 null，由调用方给提示。
     */
    fun loadFromUri(uri: Uri): Pair<String, List<SubtitleCue>>? {
        val r = resolver ?: run {
            log("手选字幕跳过：没有 ContentResolver")
            return null
        }
        val name = runCatching {
            r.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment ?: "字幕文件"
        val bytes = runCatching {
            r.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                while (out.size() < MAX_BYTES) {
                    val count = input.read(buffer)
                    if (count <= 0) break
                    out.write(buffer, 0, count)
                }
                out.toByteArray()
            }
        }.onFailure {
            log("手选字幕读失败：${it.javaClass.simpleName} ${it.message} · $uri")
        }.getOrNull() ?: return null
        val cues = runCatching { SubtitleParser.parse(bytes) }.getOrElse {
            log("手选字幕解析抛错：${it.javaClass.simpleName} ${it.message} · $name")
            emptyList()
        }
        if (cues.isEmpty()) {
            log("手选字幕 0 条（${bytes.size} B）· $name")
            return null
        }
        return name to cues
    }

    private fun readCues(ref: MediaRef): List<SubtitleCue> {        val source = sourceFactory.create(ref)
        try {
            source.open(ref)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            while (out.size() < MAX_BYTES) {
                val count = source.read(buffer, 0, buffer.size)
                if (count <= 0) break
                out.write(buffer, 0, count)
            }
            return SubtitleParser.parse(out.toByteArray())
        } finally {
            runCatching { source.close() }
        }
    }

    /**
     * 同目录同名的 sidecar **按来源分两种找法**，这是 2.5.0-alpha8 补上的洞。
     *
     * 以前只有下面那一支：把 path 的扩展名换掉就完事。它对 SMB / WebDAV / HTTP
     * 这类「path 就是真路径」的源成立，但对手机上的视频从来就没成立过 ——
     * 片库与外部打开拿到的都是 `content://media/external/video/media/<id>`，
     * 换扩展名得到的是 `<id>.srt`，一个不存在的 URI。结果是字幕功能在真机上
     * 形同虚设，只有从 NAS 播才碰得上。
     *
     * 手机视频走 [mediaSidecar]：先问媒体库这条视频的真实路径，再拿它去文件表里
     * 找同名同扩展的那一条，返回**文件自己的 content URI**。全程走 ContentResolver，
     * 不需要「所有文件访问」这种重权限，也不会被分区存储拦住。
     */
    private fun sidecar(ref: MediaRef, extension: String): MediaRef? {
        if (ref.path.startsWith("content://")) return mediaSidecar(ref, extension)
        val candidate = when (ref.type) {
            SourceType.WEBDAV, SourceType.HTTP, SourceType.DLNA ->
                ref.path.substringBefore('?').substringBefore('#')
                    .substringBeforeLast('.') + ".$extension"
            else -> ref.path.substringBeforeLast('.') + ".$extension"
        }
        return ref.copy(path = candidate)
    }

    /** content:// 视频 → 媒体库里同名字幕的 content://。查不到就当作没有字幕。 */
    private fun mediaSidecar(ref: MediaRef, extension: String): MediaRef? {
        val r = resolver ?: run {
            log("sidecar 跳过：没有 ContentResolver")
            return null
        }
        val files = MediaStore.Files.getContentUri("external")
        // 1) 视频自己的真实路径。查不到（不在媒体库里、或已被移除）就没有同名可比。
        val videoPath = runCatching {
            r.query(Uri.parse(ref.path), arrayOf(MediaStore.MediaColumns.DATA), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.onFailure { log("sidecar 查视频 _data 抛错：${it.javaClass.simpleName} ${it.message}") }
            .getOrNull()
        if (videoPath == null) {
            log("sidecar 查不到视频 _data（$ref.path）")
            return null
        }
        val target = videoPath.substringBeforeLast('.') + "." + extension
        // 0) 有「所有文件访问」就直接读文件 —— 这是最省事也最可靠的一条：
        //    不必依赖媒体库是否索引过 .srt（很多 ROM 压根不索引），
        //    也不受文件名里带空格、下划线等影响。
        if (MediaAccess.hasAllFiles()) {
            val file = java.io.File(target)
            if (file.isFile && file.canRead()) {
                log("sidecar 直读 $target")
                return ref.copy(path = target)
            }
            log("sidecar 有权限但文件不存在：$target")
            return null
        }
        // 1) 文件表里精确找这一条。用等值而不是 LIKE：把 `%` 和 `_` 都交给字面量，
        //    免得片名里带下划线时匹配到别人的字幕。
        val id = runCatching {
            r.query(
                files,
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DATA} = ?",
                arrayOf(target),
                null
            )?.use { if (it.moveToFirst()) it.getLong(0) else null }
        }.onFailure { log("sidecar 查文件表抛错：${it.javaClass.simpleName} ${it.message}") }
            .getOrNull()
        if (id == null) {
            log("sidecar 文件表无此路径：$target")
            return null
        }
        log("sidecar 命中 $target → id=$id")
        return ref.copy(path = ContentUris.withAppendedId(files, id).toString())
    }
}
