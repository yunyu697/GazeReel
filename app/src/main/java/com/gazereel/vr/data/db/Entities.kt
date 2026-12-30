package com.gazereel.vr.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * PRD 7：片库主表。列名统一 snake_case，与 PRD 数据表定义一致；
 * Room 默认使用 Kotlin 属性名（camelCase），故逐字段显式声明 @ColumnInfo。
 */
@Entity(tableName = "media_item")
data class MediaItemEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id") val id: Long = 0L,
    @ColumnInfo(name = "source_id") val sourceId: Long,
    @ColumnInfo(name = "path") val path: String,
    /**
     * 2.5.3-alpha2：**真实文件路径**（本地条目才有；SMB / WebDAV 留空）。
     *
     * `path` 存的是播放用的 `content://media/external/video/media/123`，它没有目录概念，
     * 于是两件事一起坏掉：
     * 1. 刮削出来的 `poster.jpg` / `folder.jpg` / `<名>-poster.jpg` 找不到 —— 那些约定
     *    都挂在「同一个目录」上，而 content:// 里没有目录，`fetchLocalSiblingImage`
     *    只能整段早退，封面永远是抽帧或生成的兜底图；
     * 2. 片库的「叠」按文件夹分，content:// 分不出目录，只能退回按日期分 ——
     *    用户看到的层级和手机里真实的文件夹结构对不上。
     *
     * 两处表象、一个根因：扫描时把真实路径丢了。现在 `_data` 一列顺手带回来，
     * 播放仍用 content://，找封面与分叠用这个。
     */
    @ColumnInfo(name = "local_path") val localPath: String = "",
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "duration_ms") val durationMs: Long = 0L,
    @ColumnInfo(name = "width") val width: Int = 0,
    @ColumnInfo(name = "height") val height: Int = 0,
    @ColumnInfo(name = "codec") val codec: String = "",
    @ColumnInfo(name = "detected_format") val detectedFormat: String = "",
    @ColumnInfo(name = "poster_path") val posterPath: String = "",
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long = 0L,
    @ColumnInfo(name = "mtime") val mtime: Long = 0L,
    /** 3.0.4：DLNA 等网络源服务端自带的封面 URL（MIGRATION_5_6 追加在表尾）。 */
    @ColumnInfo(name = "art_url") val artUrl: String = ""
)

/** 数据源配置；密码只存 Keystore 引用，绝不入库（PRD 3.5 隐私）。 */
@Entity(tableName = "source")
data class SourceEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id") val id: Long = 0L,
    @ColumnInfo(name = "type") val type: String,
    @ColumnInfo(name = "address") val address: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    @ColumnInfo(name = "credential_ref") val credentialRef: String = "",
    @ColumnInfo(name = "last_scan_at") val lastScanAt: Long = 0L,
    /** V2.17：片库在 VR 里是否显示。隐藏只影响片库列表，索引与断点都保留。 */
    @ColumnInfo(name = "enabled") val enabled: Boolean = true,
    /**
     * V2.17：扫描是否连下层文件夹一起扫。
     *
     * 用户真机反馈「添加片库有的时候扫不出来文件，但文件夹里确定是有文件的」——
     * 原来的扫描只收选中那一层的视频，视频放在子文件夹里就一个也看不见。
     */
    @ColumnInfo(name = "recursive") val recursive: Boolean = true
)

/**
 * 断点续播与最近播放。
 *
 * V2.18：主键从自增的 `media_id` 改成 **`media_key = sourceId:path`**。
 *
 * 真机反馈「隐藏之后再显示回来，断点被清除了」。查下来不是隐藏的锅：
 * 隐藏只改 `enabled`。真正的链路是——只要 `media_item` 的行被重建过
 * （改递归范围、换文件夹、重扫时行被删掉重插），自增 id 就会变，
 * 而 `play_progress` 还挂在那串已经不存在的 id 上，断点就成了孤儿。
 * 路径是稳定的，所以断点要挂在路径上，不要挂在自增主键上。
 */
@Entity(tableName = "play_progress")
data class PlayProgressEntity(
    @PrimaryKey
    @ColumnInfo(name = "media_key") val mediaKey: String,
    @ColumnInfo(name = "position_ms") val positionMs: Long = 0L,
    @ColumnInfo(name = "updated_at") val updatedAt: Long = 0L,
    @ColumnInfo(name = "finished") val finished: Boolean = false
)

/** `sourceId:path` —— 断点与格式记忆共用这一把钥匙。 */
fun mediaKeyOf(item: MediaItemEntity): String = "${item.sourceId}:${item.path}"

/**
 * alpha35：片库唯一的默认排序 —— **按文件名升序**。
 *
 * 产品本体是 `VID_20260712_143022.mp4` / `GOPR0231.MP4` 这类自拍与相机片段，
 * 没有片名、同前缀成百上千，用户找片子靠的是「文件名连不连得上」。
 * 之前 DAO 按 `ORDER BY title`、集合内却 `sortedByDescending { it.title }`，
 * 日期集合又按 key 降序，三处各排各的，真机上就是「排序是乱的」。
 *
 * 用 `title`（扫描时就是文件名）大小写不敏感升序，同名再用 `path` 兜底保证稳定；
 * 不新增 `fileName` 列、不按 path 最后一段重算——那会把 content:// URI 也搅乱。
 * DAO 的 `ORDER BY title COLLATE NOCASE ASC, path ASC` 与这里语义一致，
 * 业务层再排一次是幂等的，保证片库页、集合内、自动连播看到的是同一个顺序。
 */
object FileNameOrder {
    val COMPARATOR: Comparator<MediaItemEntity> = Comparator { a, b ->
        val byTitle = a.title.compareTo(b.title, ignoreCase = true)
        if (byTitle != 0) byTitle else a.path.compareTo(b.path)
    }

    fun sorted(items: List<MediaItemEntity>): List<MediaItemEntity> =
        items.sortedWith(COMPARATOR)
}

/** 用户手动覆盖的格式，键为 media_key（sourceId:path）。 */
@Entity(tableName = "format_override")
data class FormatOverrideEntity(
    @PrimaryKey
    @ColumnInfo(name = "media_key") val mediaKey: String,
    @ColumnInfo(name = "projection") val projection: String,
    @ColumnInfo(name = "layout") val layout: String,
    @ColumnInfo(name = "fov") val fov: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long = 0L,
    // 28:2x：鱼眼两项 + 全画幅按片记忆。为 null = 这部片没单独调过，回 VrSettings 全局默认
    // （手机端设置页只写全局那组值，所以两个入口不会互相踩）。
    @ColumnInfo(name = "fisheye_fov_deg") val fisheyeFovDeg: Int? = null,
    @ColumnInfo(name = "fisheye_circle_percent") val fisheyeCirclePercent: Int? = null,
    @ColumnInfo(name = "fisheye_full_frame") val fisheyeFullFrame: Boolean? = null
)

/** 凝视时长、自动连播、自动淡出、手势、亮度、音量、IPD 等开关。 */
@Entity(tableName = "app_setting")
data class AppSettingEntity(
    @PrimaryKey
    @ColumnInfo(name = "key") val key: String,
    @ColumnInfo(name = "value") val value: String
)
