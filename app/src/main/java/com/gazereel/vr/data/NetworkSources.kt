package com.gazereel.vr.data

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Xml
import com.gazereel.vr.core.MediaRef
import com.gazereel.vr.core.RandomAccessSource
import org.jsoup.Jsoup
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLDecoder
import kotlin.math.min

/** 片库扫描的统一条目：网络源的 path 是完整 URL，SMB/本地的 path 是相对路径。 */
data class IndexEntry(
    val path: String,
    val title: String,
    val sizeBytes: Long = 0L,
    val isDirectory: Boolean = false,
    /**
     * 2.5.1-alpha18：扫描期就能拿到的时长。MediaStore 直接给这一列，
     * SMB / WebDAV 要额外读文件头才能拿到，所以那里保持 0 = **未知**。
     * 「未知」不等于「短片」——筛选层不许把未知的片子藏起来（见 `LibraryFilter`）。
     */
    val durationMs: Long = 0L,
    /**
     * 2.5.3-alpha2：本地条目的**真实文件路径**（`MediaStore.Video.Media.DATA`）。
     *
     * `path` 对本地来说是 `content://...`，没有目录、没有文件名，找刮削封面与按文件夹
     * 分叠都要靠这一列（见 `MediaItemEntity.localPath` 的说明）。网络源没有这个概念，
     * 保持空串。
     */
    val localPath: String = "",
    /** 2.5.1-alpha18：文件修改时间（毫秒）。0 = 未知，入库时退回「现在」。 */
    val mtimeMs: Long = 0L,
    /**
     * 3.0.4（TODO-19）：服务端自带的封面地址（DLNA `<upnp:albumArtURI>`）。
     * 原来没读这一栏，DLNA 只能靠猜 `<res>` 同名 `.jpg`，而服务端真实封面常放在独立路径，
     * 结果整台 DLNA 服务器全是兜底色块、只有个别恰好有同名图的能显示。
     */
    val artUrl: String = ""
)

internal val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "mov", "webm", "m4v", "ts", "avi")

internal fun hasVideoExtension(value: String): Boolean {
    val clean = value.substringBefore('?').substringBefore('#')
    return clean.substringAfterLast('.', "").lowercase() in VIDEO_EXTENSIONS
}

internal fun titleOf(urlOrPath: String): String {
    val clean = urlOrPath.substringBefore('?').substringBefore('#')
        .trimEnd('/').substringAfterLast('/')
    // V2.29：URLDecoder 是 application/x-www-form-urlencoded 语义，会把 '+'
    // 解成空格；但 URL path 里的 '+' 是字面量（"A+B.mp4" 不能变成 "A B"）。
    // 先把 '+' 保护成 %2B 再解码：%XX（含中文 %E4%B8%AD）仍正确还原，
    // '+' 保持原样，中文可读不丢。只改函数体，HTTP 客户端调用一律不碰。
    val decoded = runCatching {
        URLDecoder.decode(clean.replace("+", "%2B"), "UTF-8")
    }.getOrDefault(clean)
    return decoded.substringBeforeLast('.').ifBlank { clean }
}

/**
 * MediaRef 对网络协议的地址约定（PRD 5.1）：
 * - host = 配置页填写的 base URL（用于推导同名海报/字幕）；
 * - path = 可直接访问的完整 URL（WebDAV href、HTTP 目录项、DLNA res）。
 * SMB 仍沿用 host/share/path 三段式，互不影响。
 */
fun MediaRef.networkUrl(): String {
    val p = path
    return if (p.startsWith("http://", true) || p.startsWith("https://", true)) {
        p
    } else {
        host.trimEnd('/') + "/" + p.trimStart('/')
    }
}

/** 同名附属文件的 URL：a.mp4 → a.srt / a.jpg。 */
fun MediaRef.sidecarUrl(extension: String): String {
    val url = networkUrl()
    val base = url.substringBefore('?').substringBefore('#').substringBeforeLast('.')
    return "$base.$extension"
}

/**
 * PRD 6.3 / FR-09：HTTP / WebDAV / DLNA 共用一条随机读链路。
 * 每次以 1 MB 窗口发 Range 请求，窗口内的连续读零网络开销；seek 出窗才重新取。
 * 服务器忽略 Range 时返回 200 + 全文，此时按 windowStart=0 处理，避免错位解码。
 */
class HttpRandomAccessSource(
    private val credentials: SmbCredentials
) : RandomAccessSource {
    companion object {
        const val WINDOW_BYTES = 1 shl 20
    }

    private val client = LanHttpClient(credentials)
    private var url: String = ""
    private var total: Long = -1L
    private var position: Long = 0L
    private var window: ByteArray = ByteArray(0)
    private var windowStart: Long = -1L

    override fun open(ref: MediaRef): Long {
        url = ref.networkUrl()
        position = 0L
        window = ByteArray(0)
        windowStart = -1L
        total = probeLength()
        return total
    }

    private fun probeLength(): Long {
        val head = runCatching {
            client.request("HEAD", url, mapOf("Range" to "bytes=0-0"))
        }.getOrNull()
        head?.header("Content-Range")
            ?.substringAfterLast('/', "")?.trim()?.toLongOrNull()
            ?.takeIf { it > 0 }?.let { return it }
        head?.header("Content-Length")?.trim()?.toLongOrNull()
            ?.takeIf { it > 0 }?.let { return it }

        // 部分轻量 HTTP 服务器不允许 HEAD，退化为 Range GET 探测总长与 Range 支持情况。
        val get = runCatching {
            client.request("GET", url, mapOf("Range" to "bytes=0-0"))
        }.getOrElse { throw IOException("片源不可达：${it.message}", it) }
        if (get.code !in 200..299) throw IOException("片源返回 HTTP ${get.code}：$url")
        get.header("Content-Range")
            ?.substringAfterLast('/', "")?.trim()?.toLongOrNull()
            ?.takeIf { it > 0 }?.let { return it }
        return get.header("Content-Length")?.trim()?.toLongOrNull() ?: -1L
    }

    override fun read(out: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (total >= 0L && position >= total) return -1

        val inside = position - windowStart
        if (windowStart < 0L || inside < 0L || inside >= window.size) {
            val end = if (total > 0L) {
                min(total - 1, position + WINDOW_BYTES - 1)
            } else {
                position + WINDOW_BYTES - 1
            }
            val response = client.request(
                "GET", url, mapOf("Range" to "bytes=$position-$end")
            )
            if (response.code !in 200..299) {
                throw IOException("Range 读取失败 HTTP ${response.code}：$url")
            }
            if (response.body.isEmpty()) return -1
            // 206 表示服务器按 Range 返回；200 表示忽略 Range 返回了完整实体。
            windowStart = if (response.code == 206) position else 0L
            window = response.body
        }
        val index = (position - windowStart).toInt()
        if (index < 0 || index >= window.size) return -1
        val count = min(length, window.size - index)
        System.arraycopy(window, index, out, offset, count)
        position += count
        return count
    }

    override fun seekTo(position: Long) {
        this.position = position.coerceAtLeast(0L)
        // 仍在窗口内则保留预读数据，顺序读与小幅回拖不需要重新请求。
        if (windowStart >= 0L &&
            (this.position < windowStart || this.position >= windowStart + window.size)
        ) {
            window = ByteArray(0)
            windowStart = -1L
        }
    }

    override fun close() {
        window = ByteArray(0)
        windowStart = -1L
    }
}

/** WebDAV 目录列举：PROPFIND Depth:1 → 207 Multi-Status → href + getcontentlength。 */
class WebDavScanner(private val credentials: SmbCredentials) {
    private val client = LanHttpClient(credentials)

    fun list(baseUrl: String): List<IndexEntry> = listing(baseUrl, keepAll = false)

    /**
     * 2.5.5-alpha3：目录里的**全部**条目（含 `poster.jpg` / `.nfo` / `.srt`）。
     *
     * 只有封面判据用它 —— 片库列举必须继续走 [list]，否则字幕、nfo 会被当成片子。
     * 分开两个入口，比给 [list] 加开关安全：谁调用错，片库立刻就能看出来。
     */
    fun listAll(baseUrl: String): List<IndexEntry> = listing(baseUrl, keepAll = true)

    private fun listing(baseUrl: String, keepAll: Boolean): List<IndexEntry> {
        val body = """<?xml version="1.0" encoding="utf-8"?>""" +
            """<d:propfind xmlns:d="DAV:"><d:prop>""" +
            """<d:displayname/><d:getcontentlength/><d:resourcetype/>""" +
            """</d:prop></d:propfind>"""
        val response = client.request(
            "PROPFIND", baseUrl,
            mapOf("Depth" to "1", "Content-Type" to "application/xml; charset=utf-8"),
            body.toByteArray(Charsets.UTF_8)
        )
        if (response.code !in 200..299) {
            throw IOException("WebDAV PROPFIND 返回 HTTP ${response.code}（检查地址与账号）")
        }
        return parseMultiStatus(baseUrl, String(response.body, Charsets.UTF_8), keepAll)
    }

    private fun parseMultiStatus(baseUrl: String, xml: String, keepAll: Boolean): List<IndexEntry> {
        val parser = Xml.newPullParser()
        parser.setInput(StringReader(xml))
        val result = mutableListOf<IndexEntry>()
        var inResponse = false
        var href = ""
        var size = 0L
        var isDirectory = false
        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT) break
            val name = parser.name?.substringAfterLast(':') ?: ""
            when {
                event == XmlPullParser.START_TAG && name == "response" -> {
                    inResponse = true; href = ""; size = 0L; isDirectory = false
                }
                event == XmlPullParser.START_TAG && name == "collection" -> {
                    if (inResponse) isDirectory = true
                }
                event == XmlPullParser.START_TAG && name == "href" -> {
                    if (inResponse) href = parser.nextText().trim()
                }
                event == XmlPullParser.START_TAG && name == "getcontentlength" -> {
                    if (inResponse) size = parser.nextText().trim().toLongOrNull() ?: 0L
                }
                event == XmlPullParser.END_TAG && name == "response" -> {
                    val absolute = runCatching { URL(URL(baseUrl), href).toString() }
                        .getOrDefault(href)
                    val self = absolute.trimEnd('/').equals(baseUrl.trimEnd('/'), true)
                    // 有些服务会把父集合也回进来，别让浏览层出现「往回跳到站外」的项。
                    val ancestor = baseUrl.trimEnd('/')
                        .startsWith(absolute.trimEnd('/'), ignoreCase = true)
                    if (inResponse && !self && !ancestor) {
                        if (isDirectory) {
                            // V2.6：目录也要返回，FolderBrowser 才能让用户点选文件夹。
                            val dirUrl = absolute.trimEnd('/') + "/"
                            result += IndexEntry(dirUrl, titleOf(dirUrl), 0L, true)
                        } else if (keepAll || hasVideoExtension(absolute)) {
                            result += IndexEntry(absolute, titleOf(absolute), size)
                        }
                    }
                    inResponse = false
                }
            }
        }
        return result.distinctBy { it.path }
    }
}

/**
 * 普通 HTTP 目录（nginx autoindex / python -m http.server 等）的列举。
 *
 * E6 / V2.32：把 `href` 正则换成 jsoup 的 DOM 解析。正则只对「恰好写成
 * `href="..."` 的规范 HTML」有效，遇到无引号属性、单双引号混用、HTML 实体
 * （`&amp;`）、畸形标签或中文 GBK 目录页就会整批漏项；jsoup 按浏览器规则解析，
 * 这些情况都能拿到链接。**其余判断一条没改**：排序参数 / 脚本 / 父目录过滤、
 * 同源校验、扩展名、目录判定、[titleOf]、去重，全部照旧，保证同一批目录页
 * 替换前后 `IndexEntry` 逐条一致。
 */
class HttpDirectoryScanner(private val credentials: SmbCredentials) {
    private val client = LanHttpClient(credentials)

    fun list(baseUrl: String, includeExtras: Boolean = false): List<IndexEntry> {
        val base = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
        val response = client.request("GET", base)
        if (response.code !in 200..299) {
            throw IOException("HTTP 目录返回 HTTP ${response.code}（检查地址与账号）")
        }

        // 编码优先级：HTTP Content-Type 的 charset > <meta charset> / BOM（jsoup 自探）> UTF-8。
        // 旧版写死 UTF-8，中文 GBK 目录页的文件名会整批变乱码，也就拿不到可读标题。
        // charsetName 传 null 时 jsoup 会读 meta / BOM；声明了非法名字则退回自探。
        val declared = charsetOf(response.header("Content-Type"))
        val doc = runCatching {
            Jsoup.parse(ByteArrayInputStream(response.body), declared, base)
        }.getOrElse {
            Jsoup.parse(ByteArrayInputStream(response.body), null, base)
        }

        // <base href> 决定相对链接的解析基准。只在与请求地址同源时采纳：
        // 站外 <base> 会把所有相对链接解析到站外、被同源校验整批挡掉，
        // 反而让本来能用的目录页变空。不采纳时行为与替换前完全一致。
        val baseHost = runCatching { URL(base).host }.getOrNull()
        val declaredBase = doc.selectFirst("base[href]")?.attr("href")?.trim()
        val effectiveBase = declaredBase?.let { tag ->
            runCatching { URL(URL(base), tag).toString() }.getOrNull()
                ?.takeIf { baseHost == null || it.hostOf() == baseHost }
        } ?: base
        if (effectiveBase != base) {
            RunLog.append("net", "HTTP 目录采纳 <base> · $declaredBase")
        }

        // 用 [href] 而不是 a[href]：旧正则匹配的是**任意** href 属性，
        // 收窄成 <a> 会让某些目录页悄悄少几条。只排除 <base> 本身，
        // 因为它是基准声明、不是可浏览对象（旧正则会误收，属修正）。
        return doc.select("[href]").mapNotNull { link ->
            if (link.tagName().equals("base", ignoreCase = true)) return@mapNotNull null
            val href = link.attr("href").trim().substringBefore('#')
            // 排序参数、脚本、父目录链接都不是可浏览对象。
            if (href.isEmpty() || href.startsWith("?") || href.startsWith("#") ||
                href.startsWith("javascript:", true) || href.startsWith("../") ||
                href == "/" || href == "./" || href == "../"
            ) return@mapNotNull null
            val absolute = runCatching { URL(URL(effectiveBase), href).toString() }
                .getOrNull() ?: return@mapNotNull null
            val resolved = runCatching { URL(absolute) }.getOrNull() ?: return@mapNotNull null
            if (baseHost != null && !resolved.host.equals(baseHost, true)) return@mapNotNull null
            val clean = absolute.substringBefore('?').substringBefore('#')
            if (clean.trimEnd('/') == base.trimEnd('/')) return@mapNotNull null
            val isDir = href.endsWith("/") || clean.endsWith("/")
            when {
                // V2.6：目录也要返回，FolderBrowser 才能让用户点选文件夹。
                isDir -> IndexEntry(
                    clean.trimEnd('/') + "/", titleOf(clean), 0L, true
                )
                hasVideoExtension(clean) -> IndexEntry(absolute, titleOf(absolute))
                // 3.0.6（TODO-21）：海报候选专用列表连同海报图与 .nfo 一起返回，让调用方拿到完整目录清单。
                includeExtras && isPosterExtraFile(clean) -> IndexEntry(absolute, titleOf(absolute))
                else -> null
            }
        }.distinctBy { it.path }.toList()
    }

    private fun isPosterExtraFile(clean: String): Boolean {
        val ext = clean.substringAfterLast('/', "").substringAfterLast('.', "").lowercase()
        return ext in setOf("jpg", "jpeg", "png", "webp", "tbn", "nfo")
    }

    /** 从 `Content-Type: text/html; charset=GBK` 里取 charset；没有就交给 jsoup 自探。 */
    private fun charsetOf(contentType: String?): String? = contentType?.let { value ->
        Regex("""charset\s*=\s*["']?([\w-]+)""", RegexOption.IGNORE_CASE)
            .find(value)?.groupValues?.get(1)
    }

    private fun String.hostOf(): String? = runCatching { URL(this).host }.getOrNull()
}

/**
 * DLNA / UPnP：SSDP M-SEARCH 发现 ContentDirectory 服务，
 * 再以 SOAP Browse(BrowseDirectChildren) 取 DIDL-LITE 的 item 与 res URL。
 * 播放阶段 res URL 直接交给 HttpRandomAccessSource，无需 DLNA 专属解码链路。
 */
class DlnaScanner(private val context: Context) {
    data class Server(val label: String, val controlUrl: String)

    /**
     * 一次发现的完整结果。
     * - responders：这个 Wi-Fi 下有多少台设备回了 SSDP；
     * - withoutService：回了 SSDP、但没开媒体共享的台数。
     * 两者分开，界面才能说清「没找到设备」到底是网络不通，还是 NAS 只开了 SMB。
     */
    data class Discovery(
        val servers: List<Server>,
        val responders: Int,
        val withoutService: Int
    )

    private val http = LanHttpClient()

    companion object {
        private const val SSDP_GROUP = "239.255.255.250"
        private const val SSDP_PORT = 1900
        private val LOCATION = Regex(
            """LOCATION:\s*(.+)""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE)
        )
        /** ContentDirectory:1 / :2 / :3 都认；只认 1 会把只广播 v2 的新 NAS 漏掉。 */
        private val CONTENT_DIRECTORY = Regex(
            """urn:schemas-upnp-org:service:ContentDirectory:\d+""",
            RegexOption.IGNORE_CASE
        )
        private val FRIENDLY_NAME = Regex(
            """<friendlyName>\s*(.*?)\s*</friendlyName>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
    }

    fun discover(timeoutMs: Int = 4_000): List<Server> = discoverDetailed(timeoutMs).servers

    /**
     * V2.12：原来的实现只发一次 M-SEARCH、只认 ContentDirectory:1、只等 2.5 秒，
     * UDP 丢一个包就整轮白跑。现在同时发 ContentDirectory:1 与 ssdp:all、
     * 每 900ms 重发一次、窗口拉到 4 秒，并尽量把组播从 Wi-Fi 网卡发出去。
     */
    fun discoverDetailed(timeoutMs: Int = 4_000): Discovery {
        val wifi = context.applicationContext
            .getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = wifi?.createMulticastLock("cardboardvr-ssdp")
        runCatching { multicastLock?.acquire() }

        val locations = LinkedHashSet<String>()
        val responders = LinkedHashSet<String>()
        try {
            openSocket().use { socket ->
                socket.soTimeout = 400
                val group = InetAddress.getByName(SSDP_GROUP)
                val searches = listOf(
                    "urn:schemas-upnp-org:service:ContentDirectory:1",
                    "ssdp:all"
                )
                val deadline = System.currentTimeMillis() + timeoutMs
                var nextProbeAt = 0L
                val buffer = ByteArray(4096)
                while (System.currentTimeMillis() < deadline) {
                    val now = System.currentTimeMillis()
                    if (now >= nextProbeAt) {
                        for (search in searches) {
                            val probe = searchPacket(search).toByteArray(Charsets.US_ASCII)
                            runCatching {
                                socket.send(DatagramPacket(probe, probe.size, group, SSDP_PORT))
                            }
                        }
                        nextProbeAt = now + 900
                    }
                    try {
                        val packet = DatagramPacket(buffer, buffer.size)
                        socket.receive(packet)
                        val text = String(packet.data, 0, packet.length, Charsets.US_ASCII)
                        if (!text.startsWith("HTTP/1.1", ignoreCase = true)) continue
                        val location = LOCATION.find(text)?.groupValues?.get(1)?.trim()
                        if (!location.isNullOrEmpty()) {
                            locations += location
                            packet.address?.hostAddress?.let { responders += it }
                        }
                    } catch (ignored: SocketTimeoutException) {
                        // 单次等待超时不代表发现结束，继续等到总时限。
                    }
                }
            }
        } finally {
            runCatching { multicastLock?.release() }
        }

        val found = mutableListOf<Server>()
        val seenHosts = HashSet<String>()
        for (location in locations) {
            val server = runCatching { contentDirectory(location) }.getOrNull() ?: continue
            if (seenHosts.add(hostOf(server.controlUrl))) found += server
        }
        // 两台 NAS 都叫「NAS」时，光看名字分不出是哪一台。
        val duplicated = found.groupingBy { it.label }.eachCount()
        val servers = found.map { server ->
            if ((duplicated[server.label] ?: 0) > 1) {
                server.copy(label = "${server.label} · ${hostOf(server.controlUrl)}")
            } else server
        }
        return Discovery(
            servers = servers,
            responders = responders.size,
            withoutService = responders.count { it !in seenHosts }
        )
    }

    /**
     * 尽量把组播从 Wi-Fi 网卡发出去。
     * 手机同时开着移动数据时，默认路由可能落在蜂窝上，M-SEARCH 就发不进局域网。
     * 指定出口网卡是 MulticastSocket 的能力，普通 DatagramSocket 没有。
     */
    private fun openSocket(): DatagramSocket {
        val wifi = wifiInterface()
        if (wifi != null) {
            val bound = runCatching {
                MulticastSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(wifi.second, 0))
                    networkInterface = wifi.first
                }
            }.getOrNull()
            if (bound != null) return bound
        }
        return DatagramSocket()
    }

    private fun wifiInterface(): Pair<NetworkInterface, Inet4Address>? = runCatching {
        val candidates = NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
        // wlan / wifi 优先，避免选到热点或 VPN。
        val ordered = candidates.sortedBy { if (it.name.startsWith("wlan", true)) 0 else 1 }
        ordered.firstNotNullOfOrNull { nif ->
            nif.inetAddresses.toList()
                .filterIsInstance<Inet4Address>()
                .firstOrNull { it.isSiteLocalAddress }
                ?.let { nif to it }
        }
    }.getOrNull()

    private fun searchPacket(searchTarget: String): String =
        "M-SEARCH * HTTP/1.1\r\n" +
            "HOST: $SSDP_GROUP:$SSDP_PORT\r\n" +
            "MAN: \"ssdp:discover\"\r\n" +
            "MX: 2\r\n" +
            "ST: $searchTarget\r\n\r\n"

    private fun hostOf(url: String): String =
        runCatching { URL(url).host }.getOrDefault(url)

    private fun contentDirectory(location: String): Server {
        val response = http.request("GET", location)
        if (response.code !in 200..299) throw IOException("设备描述不可达：$location")
        val xml = String(response.body, Charsets.UTF_8)
        val urlBase = Regex("""<URLBase>\s*(.*?)\s*</URLBase>""", RegexOption.IGNORE_CASE)
            .find(xml)?.groupValues?.get(1)?.trim().orEmpty()
        val locationUrl = URL(location)
        val base = if (urlBase.isNotEmpty()) URL(locationUrl, urlBase) else locationUrl
        val services = Regex("""<service>([\s\S]*?)</service>""", RegexOption.IGNORE_CASE)
        for (match in services.findAll(xml)) {
            val block = match.groupValues[1]
            if (!CONTENT_DIRECTORY.containsMatchIn(block)) continue
            val control = Regex("""<controlURL>\s*(.*?)\s*</controlURL>""", RegexOption.IGNORE_CASE)
                .find(block)?.groupValues?.get(1)?.trim()
            if (!control.isNullOrEmpty()) {
                return Server(friendlyName(xml, locationUrl), URL(base, control).toString())
            }
        }
        throw IOException("设备未提供 ContentDirectory 服务：$location")
    }

    /** 有 friendlyName 就用它——「客厅的群晖」比「DLNA 服务器 1」有用得多。 */
    private fun friendlyName(xml: String, location: URL): String {
        val raw = FRIENDLY_NAME.find(xml)?.groupValues?.get(1)?.trim().orEmpty()
        val clean = raw
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
        return clean.ifEmpty { "DLNA 服务器（${location.host}）" }
    }

    fun browse(server: Server): List<IndexEntry> = browseUrl(server.controlUrl)

    /** V2.6：用户选中的媒体服务器以 controlURL 存进 source.address，之后只扫这一台。 */
    fun browseUrl(controlUrl: String, objectId: String = "0"): List<IndexEntry> {
        val safeId = objectId.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val soap = """<?xml version="1.0" encoding="utf-8"?>""" +
            """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" """ +
            """s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>""" +
            """<u:Browse xmlns:u="urn:schemas-upnp-org:service:ContentDirectory:1">""" +
            """<ObjectID>$safeId</ObjectID><BrowseFlag>BrowseDirectChildren</BrowseFlag>""" +
            """<Filter>*</Filter><StartingIndex>0</StartingIndex>""" +
            """<RequestedCount>0</RequestedCount><SortCriteria></SortCriteria>""" +
            """</u:Browse></s:Body></s:Envelope>"""
        val response = http.request(
            "POST", controlUrl,
            mapOf(
                "Content-Type" to "text/xml; charset=utf-8",
                "SOAPACTION" to "\"urn:schemas-upnp-org:service:ContentDirectory:1#Browse\""
            ),
            soap.toByteArray(Charsets.UTF_8)
        )
        if (response.code !in 200..299) {
            throw IOException("DLNA Browse 返回 HTTP ${response.code}")
        }
        val didl = extractSoapResult(String(response.body, Charsets.UTF_8))
        return if (didl.isEmpty()) emptyList() else parseDidl(didl)
    }

    /** <Result> 内是转义后的 DIDL-LITE；用 XmlPullParser 的 nextText 自动反转义。 */
    private fun extractSoapResult(xml: String): String {
        val parser = Xml.newPullParser()
        parser.setInput(StringReader(xml))
        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT) break
            if (event == XmlPullParser.START_TAG &&
                parser.name?.substringAfterLast(':') == "Result"
            ) {
                return parser.nextText()
            }
        }
        return ""
    }

    private fun parseDidl(didl: String): List<IndexEntry> {
        val parser = Xml.newPullParser()
        parser.setInput(StringReader(didl))
        val result = mutableListOf<IndexEntry>()
        var inItem = false
        var title = ""
        var res = ""
        var protocol = ""
        var art = ""
        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT) break
            val name = parser.name?.substringAfterLast(':') ?: ""
            when {
                event == XmlPullParser.START_TAG && name == "item" -> {
                    inItem = true; title = ""; res = ""; protocol = ""; art = ""
                }
                event == XmlPullParser.START_TAG && name == "title" -> {
                    if (inItem) title = parser.nextText().trim()
                }
                event == XmlPullParser.START_TAG && name == "res" -> {
                    if (inItem) {
                        protocol = parser.getAttributeValue(null, "protocolInfo").orEmpty()
                        res = parser.nextText().trim()
                    }
                }
                event == XmlPullParser.START_TAG && name == "albumArtURI" -> {
                    if (inItem) art = parser.nextText().trim()
                }
                event == XmlPullParser.END_TAG && name == "item" -> {
                    if (res.isNotEmpty() &&
                        (protocol.contains("video", true) || hasVideoExtension(res))
                    ) {
                        result += IndexEntry(
                            res, title.ifBlank { titleOf(res) }, artUrl = resolveArtUrl(res, art)
                        )
                    }
                    inItem = false
                }
            }
        }
        return result.distinctBy { it.path }
    }

    /** UPnP 标准给绝对 URL；个别服务端给 `/...` 或 `//host/...`，按 `res` 的源补齐。 */
    private fun resolveArtUrl(res: String, art: String): String {
        if (art.isBlank()) return ""
        if (art.startsWith("http://", true) || art.startsWith("https://", true)) return art
        return runCatching {
            val base = java.net.URI(res)
            val origin = "${base.scheme}://${base.authority}"
            when {
                art.startsWith("//") -> "${base.scheme}:$art"
                art.startsWith('/') -> "$origin$art"
                else -> base.resolve(art).toString()
            }
        }.getOrDefault(art)
    }
}
