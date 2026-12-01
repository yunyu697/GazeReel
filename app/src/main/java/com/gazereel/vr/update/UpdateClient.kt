package com.gazereel.vr.update

import android.content.Context
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import com.gazereel.vr.data.RunLog
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** 检查的三个结果。失败也带原因码，界面只负责翻译成一句人话。 */
sealed class CheckOutcome {
    /** 远端不比我新，或 ETag 说没变。 */
    object UpToDate : CheckOutcome()

    data class Available(val manifest: UpdateManifest) : CheckOutcome()

    data class Failed(val reason: String, val detail: String) : CheckOutcome()
}

/**
 * 2.4.0：检查与下载。两件事都阻塞，调用方负责放到 IO 线程。
 *
 * 用 OkHttp 而不是再引一个下载库：工程里已经有它（SMB/HTTP 片源在用），
 * 而且这里要的只有“带缓存头的一次 GET”和“带进度的一次 GET”，
 * 引 DownloadManager 会多出一个系统组件、一条通知、一份不可控的下载目录。
 */
class UpdateClient(context: Context) {

    private val app = context.applicationContext
    private val source = UpdateSource(app)
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()

    /** 本机当前的版本事实。 */
    fun local(): UpdateGate.Local {
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        val name = info.versionName.orEmpty()
        return UpdateGate.Local(
            versionCode = PackageInfoCompat.getLongVersionCode(info),
            versionName = name,
            channel = UpdateGate.channelOf(name),
            sdkInt = Build.VERSION.SDK_INT
        )
    }

    /**
     * 拉一次清单。带 `If-None-Match`：没更新时服务端回 304，一个字节正文都不传。
     *
     * 注意 304 的语义是“清单没变”，所以它只能推出“和上次同样的结论”。
     * 上次如果就没有更新，这次当然也没有——这正是 [CheckOutcome.UpToDate]。
     * 但如果用户换了更新源，`UpdateSource` 已经把 ETag 清了，不会踩这个坑。
     */
    fun check(): CheckOutcome {
        val url = source.manifestUrl
        if (url.isEmpty()) return CheckOutcome.Failed(Reasons.NO_SOURCE, "未设置更新源")

        val request = Request.Builder().url(url).get().apply {
            source.etag.takeIf { it.isNotEmpty() }?.let { header("If-None-Match", it) }
        }.build()

        return try {
            http.newCall(request).execute().use { response ->
                if (response.code == 304) return CheckOutcome.UpToDate
                if (!response.isSuccessful) {
                    return CheckOutcome.Failed(Reasons.HTTP_STATUS, "HTTP ${response.code}")
                }
                val body = response.body?.string().orEmpty()
                val manifest = try {
                    UpdateManifest.parse(body, url)
                } catch (refusal: Refusal) {
                    RunLog.append(app, "update", "清单被拒 · ${refusal.reason} · ${body.length}B")
                    return CheckOutcome.Failed(refusal.reason, "清单不合规（${refusal.reason}）")
                }
                response.header("ETag").orEmpty().takeIf { it.isNotEmpty() }?.let { source.etag = it }
                source.lastCheckedAt = System.currentTimeMillis()

                when (val verdict = UpdateGate.offer(local(), manifest)) {
                    is UpdateGate.Verdict.UpToDate -> CheckOutcome.UpToDate
                    is UpdateGate.Verdict.Offer -> CheckOutcome.Available(verdict.manifest)
                    is UpdateGate.Verdict.Refused -> {
                        RunLog.append(app, "update", "拒绝 ${manifest.versionName} · ${verdict.reason}")
                        CheckOutcome.Failed(verdict.reason, "${manifest.versionName} 被拒（${verdict.reason}）")
                    }
                }
            }
        } catch (io: IOException) {
            CheckOutcome.Failed(Reasons.NETWORK, io.message ?: io.javaClass.simpleName)
        }
    }

    /**
     * 下载到 cache，边下边算摘要，下完立刻用同一张规则表核一遍；
     * 核过之后再往公共「下载」目录放一份（`UpdateStore`），失败不影响安装。
     *
     * 为什么 cache 这份还要留：装之前要三核（包内版本号 / 版本名 / 签名），
     * 而这三核都要一个**能按路径打开的 File**，`content://` 交给
     * `getPackageArchiveInfo` 打不开（API 35 也没这条重载）。
     * 公共目录那份是给人手动装的副本，cache 这份是给系统验的底稿。
     *
     * 先写 `.part` 再改名，中途断网不会留下一个名字看着像成品、其实是半个文件的包。
     * 换版本时先删旧包：cache 不是归档处，留一堆历史包只会让「这次下的到底是哪个」变难查。
     */
    fun download(manifest: UpdateManifest, onProgress: (done: Long, total: Long) -> Unit): Downloaded {
        // filesDir 而不是 cacheDir：cacheDir 系统随时可以清（清完「待安装」就指向空文件），
        // 而这个包在装上之前是**用户的待办**，不是缓存。
        val dir = File(app.filesDir, "update").apply { mkdirs() }
        val target = File(dir, "gazereel-${manifest.versionName}.apk")
        dir.listFiles()?.forEach { stale -> if (stale.name != target.name) stale.delete() }
        val part = File(dir, target.name + ".part")
        part.delete()

        val digest = MessageDigest.getInstance("SHA-256")
        var written = 0L

        http.newCall(Request.Builder().url(manifest.url).get().build()).execute().use { response ->
            if (!response.isSuccessful) throw Refusal(Reasons.HTTP_STATUS)
            val body = response.body ?: throw Refusal(Reasons.HTTP_STATUS)
            val declared = body.contentLength()
            // 长度对不上就别下完：网盘的登录页、403 页面都是 200 的 HTML，
            // 下完再比 sha256 也来得及，但白等一次比早退一分钟更烦。
            if (declared > 0 && declared != manifest.sizeBytes) throw Refusal(Reasons.SIZE)
            val total = if (declared > 0) declared else manifest.sizeBytes
            body.byteStream().use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        written += read
                        onProgress(written, total)
                    }
                }
            }
        }

        val sha256 = digest.digest().toHex()
        val refused = UpdateGate.keepDownloaded(manifest, written, sha256)
        if (refused != null) {
            part.delete()
            RunLog.append(app, "update", "下载被拒 · $refused · ${written}B · sha=${sha256.take(12)}…")
            throw Refusal(refused)
        }
        if (!part.renameTo(target)) {
            part.copyTo(target, overwrite = true)
            part.delete()
        }
        RunLog.append(app, "update", "下载完成 ${manifest.versionName} · ${written}B · sha=${sha256.take(12)}…")
        // 公共目录这一份是给人手动安装/拷走用的，写不进去只记一笔，不挡安装。
        val placed = UpdateStore.place(app, target, manifest.versionName)
        if (!placed.ok) {
            RunLog.append(app, "update", "公共目录未写入 · ${placed.note.orEmpty()}（cache 副本仍在）")
        }
        return Downloaded(target, placed)
    }
}

/**
 * 一次下载的两个落点：`apk` 给系统验（三核 + 安装会话），
 * `placed` 是公共「下载」目录里那份给人手动安装的副本。
 */
data class Downloaded(val apk: File, val placed: UpdateStore.Placed)
