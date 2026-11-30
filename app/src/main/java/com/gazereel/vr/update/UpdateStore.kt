package com.gazereel.vr.update

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.gazereel.vr.data.RunLog
import java.io.File
import java.io.IOException

/**
 * 2.4.0-alpha2：把已校验的包再放一份到**公共「下载」目录**。
 *
 * 为什么不能只放 cache：装完想自己再手动装一次、或者把包拷给别人，
 * 都要先在文件管理器里看得见这个文件。`Context.cacheDir/update` 在 Android 11+
 * 连「Android/data」都进不去，等于藏起来了。
 *
 * 为什么不能直接 `File("/sdcard/Download/...")`：
 * Android 10（API 29）起分区存储禁止应用直接写公共目录，写下去要么被静默忽略，
 * 要么抛 `EACCES`。29+ 唯一正路是往 `MediaStore.Downloads` 插一条记录，
 * 用 `IS_PENDING=1` 占位，写完再置 0——中途被杀不会在「下载」里留半个包。
 * 26–28 还没有 MediaStore 的这条集合，只能用老的 File API + `WRITE_EXTERNAL_STORAGE`。
 *
 * 这一层永远不是「必须成功」：公共目录写不进去（没授权、存储满、厂商魔改），
 * 包仍在 cache 里，安装照常走完，只是少了那份能手动点的副本。
 */
object UpdateStore {

    /** 公共下载目录下的子目录。所有文件都收在这里，不散在「下载」根上。 */
    const val FOLDER = "GazeReel"

    const val MIME = "application/vnd.android.package-archive"

    /** 没放成功时给界面的原因码。它不是「拒绝安装」，包仍在 cache 里，安装照走。 */
    const val NOTE_PUBLIC_STORE = "public_store"

    /** 只清自己放的包：名字前缀对上才删，用户的其它文件一概不碰。 */
    private const val PREFIX = "gazereel-"

    /**
     * @param uri  公共目录里的地址（29+ 是 content://，26–28 是 file://）
     * @param path 给人看的路径，如 `Download/GazeReel/gazereel-2.4.0-alpha2.apk`
     * @param note 没放成功时的一句话原因，界面照实说
     */
    data class Placed(val uri: Uri?, val path: String?, val note: String?) {
        val ok: Boolean get() = uri != null
    }

    fun place(context: Context, apk: File, versionName: String): Placed {
        val name = "$PREFIX$versionName.apk"
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            placeScoped(context, apk, name)
        } else {
            placeLegacy(context, apk, name)
        }
    }

    /** 26–28 需要这条权限；29+ 不需要（MediaStore 自己管）。 */
    fun needsLegacyPermission(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    private fun placeScoped(context: Context, apk: File, name: String): Placed {
        val resolver = context.contentResolver
        val relative = Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, MIME)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
            // 先占位：写到一半被杀，目录里不会出现一个看着完整、其实半截的包。
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = try {
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        } catch (error: Exception) {
            RunLog.append(context, "update", "公共目录插入失败 · ${error.javaClass.simpleName}")
            null
        } ?: return Placed(null, null, NOTE_PUBLIC_STORE)

        return try {
            resolver.openOutputStream(uri)?.use { output ->
                apk.inputStream().use { input -> input.copyTo(output, 64 * 1024) }
            } ?: throw IOException("openOutputStream 返回 null")
            resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null)
            sweepScoped(context, name)
            Placed(uri, "$relative/$name", null)
        } catch (error: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            RunLog.append(context, "update", "写入公共目录失败 · ${error.javaClass.simpleName}")
            Placed(null, null, NOTE_PUBLIC_STORE)
        }
    }

    private fun placeLegacy(context: Context, apk: File, name: String): Placed {
        @Suppress("DEPRECATION")
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val dir = File(downloads, FOLDER)
        val target = File(dir, name)
        return try {
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("mkdirs 失败")
            val part = File(dir, target.name + ".part")
            part.delete()
            apk.inputStream().use { input -> part.outputStream().use { input.copyTo(it, 64 * 1024) } }
            target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            dir.listFiles()?.forEach { stale ->
                if (stale.name.startsWith(PREFIX) && stale.name != target.name) stale.delete()
            }
            Placed(Uri.fromFile(target), "Download/$FOLDER/$name", null)
        } catch (error: Exception) {
            RunLog.append(context, "update", "写入下载目录失败 · ${error.javaClass.simpleName}")
            Placed(null, null, NOTE_PUBLIC_STORE)
        }
    }

    /**
     * 只删本目录里旧版本的自己的包（`gazereel-*.apk`）。
     *
     * 不按 RELATIVE_PATH 模糊匹配整个「下载」根：用户自己在别处放的同名文件，
     * 我们没有资格动。
     */
    private fun sweepScoped(context: Context, keep: String) {
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val relative = Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER
        val orphans = mutableListOf<Uri>()
        val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME)
        runCatching {
            context.contentResolver.query(
                collection, projection,
                "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
                arrayOf(relative, "$PREFIX%"), null
            )?.use { cursor ->
                val idAt = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameAt = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    if (cursor.getString(nameAt) != keep) {
                        orphans += Uri.withAppendedPath(collection, cursor.getLong(idAt).toString())
                    }
                }
            }
        }.onFailure { error ->
            RunLog.append(context, "update", "清理旧包失败 · ${error.javaClass.simpleName}")
        }
        orphans.forEach { stale -> runCatching { context.contentResolver.delete(stale, null, null) } }
    }
}
