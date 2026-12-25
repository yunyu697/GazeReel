package com.gazereel.vr.ui

import com.gazereel.vr.data.db.FileNameOrder
import com.gazereel.vr.data.db.MediaItemEntity

/**
 * V2.16：一叠 = 一次拍摄，或一个文件夹。
 *
 * 设计 08 章的三层是「柜子 → 叠 → 片」：柜子是一台设备或一个片源，叠是同一批素材，
 * 片才是单个文件。之前只做了柜子和片，于是 832 部平铺成 104 页 —— 用户原话是「噩梦」。
 *
 * 叠的判据按内容形态取，不按协议取：
 * - 网络共享里的片子天然分文件夹（`Movies\2024`、`DCIM\100GOPRO`），按文件夹成叠；
 * - 手机与相机拍的片子常常全堆在一个目录里，文件名里带着拍摄时间，按日期成叠。
 *
 * 两种情况都不成立时（比如只有十来个文件、或者名字完全看不出规律）**不给叠**，
 * 老老实实平铺——多一层没意义的点击比多翻两页更烦。
 */
data class MediaStack(
    val key: String,
    val label: String,
    val detail: String,
    val items: List<MediaItemEntity>
)

/**
 * V2.18：一个「柜子」—— 设计 08.2 三层里最外面那一层，一台设备或一个片源。
 * `sourceId = 0` 是「全部片库」这个虚拟柜子。
 */
data class Cabinet(
    val sourceId: Long,
    val label: String,
    val count: Int,
    val chip: String = ""
)

/**
 * 「切换片库」一页几个柜子。
 *
 * 8 是双列列表的栅格算出来的、不是偏好：板宽 636 − 两侧 32 = 572，正好 2×278 + 16，
 * 竖着排 4 行（74 高 + 10 缝）= 326，加页眉 86、底钮 84、内距 32 = 528。
 * 2.9.2 之前是 3 列卡片、9 个一页；用户判「字太大、很挤，应该做成双列列表」。
 * 渲染层（排格子）与协调器（算总页数、夹页码）都读这一个数，避免两边各写一个。
 */
const val CABINETS_PER_PAGE = 8

/**
 * 取证件用的假柜子（`cabdemo:<n>`）。只在 debuggable 包、只走 [VrUiLayer.debugCabinets]，
 * 不参与真实数据路径。名字故意长短混排：最后两组是长柜名 + 长详情，
 * 用来核「一行主文超宽走省略号、不折行」。数量取 8 的两种余数（满页 / 半页）看末行居中。
 */
fun demoCabinets(count: Int): List<Cabinet> {
    val names = listOf(
        "全部片库" to "",
        "NAS 家庭影库" to "NAS",
        "旁路机 · 移动硬盘" to "USB",
        "笔记本共享的 2024 年纪录片合集（备份）" to "SMB",
        "客厅电视盒" to "DLNA",
        "云盘直连" to "WEBDAV",
        "旧手机热点共享" to "HTTP",
        "存档 · 蓝光原盘（仅可视化核对用）" to "SMB"
    )
    return (0 until count.coerceIn(1, names.size)).map { i ->
        val (name, chip) = names[i]
        // sourceId 用 9000+ 的假号，跟真实源 id 不可能撞上（真实源是数据库主键，从 1 起）。
        // 第 0 条是「全部片库」聚合档，它的真实 id 就是 0（`VrUiState.cabinet` 的默认值），
        // 所以这里照实写 0 —— 选中态（白底深字）才有图可拍，不然整页全是不选中态。
        Cabinet(if (i == 0) 0L else 9_000L + i, name, 24 - i * 3, chip)
    }
}

object StackBuilder {

    /** 少于这么多部就不值得成叠：一屏就装下了。 */
    private const val MIN_ITEMS = VrUiState.PAGE_SIZE * 3

    /** 至少要能分成这么多叠才值得成叠，否则还是平铺更好用。 */
    private const val MIN_STACKS = 3

    private val STAMP_COMPACT = Regex("(\\d{4})(\\d{2})(\\d{2})[_-](\\d{2})(\\d{2})(\\d{2})")
    private val STAMP_LOOSE =
        Regex("(\\d{4})-(\\d{2})-(\\d{2})[ _T](\\d{2})[:.](\\d{2})(?:[:.](\\d{2}))?")

    fun build(items: List<MediaItemEntity>): List<MediaStack> {
        // 2.5.3-alpha2：**先看文件夹，再论条数**。
        //
        // 原来第一行是 `if (items.size < MIN_ITEMS) return emptyList()`，23 部片
        // （门槛是 8×3=24）就整库平铺 —— 用户明明按文件夹存了片子，片库却像一锅粥，
        // 这就是「显示逻辑和实际文件夹结构不一样」的第二层原因。
        // 条数门槛本来是为「按日期分叠」设的（几部片分三段日期没有意义），
        // 而文件夹是用户自己造的结构，有三叠就该成三叠，不该被条数一票否决。
        val byFolder = groupByFolder(items)
        if (byFolder.size >= MIN_STACKS) return byFolder

        if (items.size < MIN_ITEMS) return emptyList()

        val byDate = groupByDate(items)
        if (byDate.size >= MIN_STACKS) return byDate

        return emptyList()
    }

    /**
     * `Movies\2024\a.mp4` → `Movies\2024`。
     *
     * 2.5.3-alpha2：本地条目优先用 `localPath`（扫描时带回来的真实路径）。
     * 原来直接看 `path`，而本地条目的 path 是 `content://...` —— 没有目录概念，
     * 于是整机视频**永远**分不出文件夹，只能退回按日期分叠，看起来和手机里的
     * 目录结构对不上。这就是用户报的「片库层级和文件夹结构不一样」的根因。
     * 真正没有目录可言的，只剩网络源的 URL 与非本地数据。
     */
    private fun folderOf(item: MediaItemEntity): String? {
        val path = item.localPath.ifBlank { item.path }
        if (path.startsWith("content://", true)) return null
        if (path.startsWith("http://", true) || path.startsWith("https://", true)) {
            val clean = path.substringBefore('?').substringBefore('#').trimEnd('/')
            return clean.substringBeforeLast('/', "").ifBlank { null }
        }
        val cut = path.lastIndexOfAny(charArrayOf('\\', '/'))
        if (cut <= 0) return null
        return path.substring(0, cut).trim('\\', '/').ifBlank { null }
    }

    private fun groupByFolder(items: List<MediaItemEntity>): List<MediaStack> {
        val groups = LinkedHashMap<String, MutableList<MediaItemEntity>>()
        for (item in items) {
            val folder = folderOf(item) ?: continue
            groups.getOrPut(folder) { mutableListOf() } += item
        }
        if (groups.size < MIN_STACKS) return emptyList()
        return groups.map { (folder, list) ->
            // 一叠只显示最后一级目录名，太长会把格子撑爆。
            val name = folder.substringAfterLast('\\').substringAfterLast('/')
            MediaStack(
                key = "dir:$folder",
                label = name.ifBlank { folder },
                detail = "${list.size} 部",
                // alpha35：集合内与片库页、自动连播共用同一份文件名升序。
                items = FileNameOrder.sorted(list)
            )
        }.sortedBy { it.label.lowercase() }
    }

    /**
     * 按拍摄日期成叠。日期只从文件名里读——扫描期拿不到真实拍摄时间，
     * 而 `mtime` 记的是「入库时间」，用它分叠等于全部落在今天，反而更误导。
     */
    private fun groupByDate(items: List<MediaItemEntity>): List<MediaStack> {
        val groups = LinkedHashMap<String, MutableList<MediaItemEntity>>()
        for (item in items) {
            val stamp = stampOf(item.title) ?: continue
            groups.getOrPut(stamp) { mutableListOf() } += item
        }
        if (groups.size < MIN_STACKS) return emptyList()
        return groups.map { (stamp, list) ->
            val parts = stamp.split('-')
            MediaStack(
                key = "day:$stamp",
                label = if (parts.size == 3) {
                    "${parts[1].trimStart('0')} 月 ${parts[2].trimStart('0')} 日"
                } else stamp,
                detail = "${list.size} 部",
                items = FileNameOrder.sorted(list)
            )
            // alpha35：日期集合也按时间升序。原来按 key 降序、文件夹集合却按名升序，
            // 同一个片库里两套反向顺序，用户看到的就是「排序乱」。
        }.sortedBy { it.key }
    }

    private fun stampOf(title: String): String? {
        STAMP_COMPACT.find(title)?.let { m ->
            return "${m.groupValues[1]}-${m.groupValues[2]}-${m.groupValues[3]}"
        }
        STAMP_LOOSE.find(title)?.let { m ->
            return "${m.groupValues[1]}-${m.groupValues[2]}-${m.groupValues[3]}"
        }
        return null
    }
}
