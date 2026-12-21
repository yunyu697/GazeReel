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

    /**
     * 2.7.1-alpha15：这条版本线**自己的最新版**就比本机旧。
     *
     * 与 [Failed] 分开，是因为它不是故障：用户把版本线切到「正式版」，
     * 而正式版线上最新是 2.7.0、本机装的是 2.7.1-alpha14 —— 线是对的，
     * 只是这条线上没有比他更新的东西。报「失败 · 远端版本比本机旧」等于骂用户，
     * 报「已是最新」又是假话。所以单列一支，由界面说清「这条线最新是哪一版」。
     */
    data class Behind(val lineVersion: String) : CheckOutcome()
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
        val installed = UpdateGate.channelOf(name)
        // 2.7.0：通道由**用户选择**决定，没选过才跟安装版本走。
        // 不这样的话，选了 Alpha 的人拿到的 remoteRank 永远和 release 比，条条都拒。
        val channel = source.channelOrDefault(installed)
        if (source.channel != channel) source.channel = channel
        return UpdateGate.Local(
            versionCode = PackageInfoCompat.getLongVersionCode(info),
            versionName = name,
            channel = channel,
            sdkInt = Build.VERSION.SDK_INT
        )
    }

    /**
     * 拉清单，**多源**：权威地址加若干镜像，每个源各拿一份，取 versionCode 最大的那份。
     *
     * 为什么不是「第一个成功的就用」：镜像可能比权威慢半拍（缓存、CDN 回源滞后），
     * 先响应的那份不一定是新的。多花一次请求，换「不会因为镜像没同步而漏更新」。
     *
     * 带 `If-None-Match`：没更新时服务端回 304，一个字节正文都不传。
     * 这个头**只发给权威地址**——镜像是转发层，它回的 ETag 跟原站不是一回事，
     * 套在一起用会得到一个自信但错误的「已是最新」。
     */
    fun check(): CheckOutcome {
        // 2.7.2：先把通道定下来，再算清单地址。
        // 原来先取 `source.manifestUrl`（那时 channel 还是默认的 release），
        // 到下面 `local()` 才把通道改成 alpha——地址已经按 release 算完，
        // 装 alpha 却拿回正式版清单，被 UpdateGate 判成 downgrade，
        // 用户看到的就是「根本检查不到更新」。
        val settled = local()
        val order = source.mirrorOrder()
        val primary = source.manifestUrl
        var usedFallback = false
        var attempt = tryManifest(primary, order)

        // 2.7.0：通道清单是**另一个 tag 上的 asset**，可能还没发出来。
        // 这时退回 latest，但判定通道要用「装的是哪个版本」——
        // 拿“我选了 alpha”去和一份 release 清单比，只会得到一条假拒绝。
        if (attempt.manifest == null && source.overrideUrl.isEmpty() &&
            primary != UpdateSources.DEFAULT_MANIFEST_URL
        ) {
            RunLog.append(
                app, "update",
                "通道清单不可用 · ${source.channel} · ${attempt.reason} · 退回 latest"
            )
            usedFallback = true
            attempt = tryManifest(UpdateSources.DEFAULT_MANIFEST_URL, order)
        }

        if (attempt.fresh) {
            RunLog.append(app, "update", "清单未变（304）· $primary")
            return CheckOutcome.UpToDate
        }
        val manifest = attempt.manifest
            ?: return CheckOutcome.Failed(attempt.reason, attempt.detail)
        // 诊断用：说清这一次查的是哪条清单、拿到哪个版本。
        // 之前「检查不到更新」折腾半天，就是因为日志里没有这两样。
        RunLog.append(app, "update", "清单 ${manifest.versionName} · ${manifest.channel} · $primary")

        val base = settled
        val probe = if (usedFallback) {
            base.copy(channel = UpdateGate.channelOf(base.versionName))
        } else {
            base
        }
        return when (val verdict = UpdateGate.offer(probe, manifest)) {
            is UpdateGate.Verdict.UpToDate -> {
                RunLog.append(app, "update", "已是最新 · 本机 ${base.versionName} ≥ 清单 ${manifest.versionName}")
                CheckOutcome.UpToDate
            }
            is UpdateGate.Verdict.Offer -> CheckOutcome.Available(verdict.manifest)
            is UpdateGate.Verdict.Refused -> {
                // 「这条线自己的最新版比我旧」不是故障（见 [CheckOutcome.Behind]）：
                // 三个条件缺一不可——拒绝理由是降级、清单来自这条线自己的地址（不是 latest 兜底）、
                // 而且用户用的是内置源（手填地址时「比本机旧」是他在自己那份清单上看到的事实，
                // 不该被包装成「某条版本线较新」）。
                //
                // 不能拿「清单声明的通道 == 请求的通道」当判据：ch-rc 这份清单本身就是
                // ch-release 的副本（仓库还没发过 rc），声明的通道写着 release，
                // 按通道比会把「测试版线最新 2.7.0」误判成通道错配。
                if (verdict.reason == Reasons.DOWNGRADE && !usedFallback && source.usingDefault) {
                    RunLog.append(
                        app, "update",
                        "这条线最新 ${manifest.versionName} · 本机 ${base.versionName} 更新"
                    )
                    CheckOutcome.Behind(manifest.versionName)
                } else {
                    RunLog.append(app, "update", "拒绝 ${manifest.versionName} · ${verdict.reason}")
                    CheckOutcome.Failed(verdict.reason, "${manifest.versionName} 被拒（${verdict.reason}）")
                }
            }
        }
    }

    /** 一次清单探测的结果。`fresh` 专指权威地址回了 304。 */
    private class Attempt(
        val manifest: UpdateManifest?,
        val fresh: Boolean,
        val reason: String,
        val detail: String
    )

    /**
     * 拉一次清单，按 [order] 逐个镜像试，取 versionCode 最大的那份。
     *
     * 为什么不是「第一个成功的就用」：镜像可能比权威慢半拍（缓存、CDN 回源滞后），
     * 先响应的那份不一定是新的。多花一次请求，换「不会因为镜像没同步而漏更新」。
     *
     * 带 `If-None-Match`：没更新时服务端回 304，一个字节正文都不传。
     * 这个头**只发给权威地址**——镜像是转发层，它回的 ETag 跟原站不是一回事，
     * 套在一起用会得到一个自信但错误的「已是最新」。
     */
    private fun tryManifest(base: String, order: List<UpdateSources.Mirror>): Attempt {
        val urls = UpdateSources.candidates(base, order)
        if (urls.isEmpty()) return Attempt(null, false, Reasons.NO_SOURCE, "未设置更新源")

        var best: UpdateManifest? = null
        var fresh = false
        var lastReason = Reasons.NETWORK
        var lastDetail = "所有更新源都没连上"

        for ((index, url) in urls.withIndex()) {
            val request = Request.Builder().url(url).get().apply {
                if (index == 0) {
                    source.etag.takeIf { it.isNotEmpty() }?.let { header("If-None-Match", it) }
                }
            }.build()

            try {
                http.newCall(request).execute().use { response ->
                    if (response.code == 304 && index == 0) {
                        fresh = true
                        return@use
                    }
                    if (!response.isSuccessful) {
                        lastReason = Reasons.HTTP_STATUS
                        lastDetail = "HTTP ${response.code} · ${UpdateSources.hostOf(url)}"
                        return@use
                    }
                    val body = response.body?.string().orEmpty()
                    val manifest = try {
                        // 按**权威地址**解析，不按「这次是谁给我的」。
                        // 清单从镜像拿到时，相对包名若按镜像 base 解析，
                        // 会拼出 ghfast.top/GazeReel-x.apk 这种不存在的地址——
                        // 每次下载都得先白撞一次 404 才回退。
                        UpdateManifest.parse(body, base)
                    } catch (refusal: Refusal) {
                        RunLog.append(app, "update", "清单被拒 · ${refusal.reason} · ${body.length}B · ${UpdateSources.hostOf(url)}")
                        lastReason = refusal.reason
                        lastDetail = "清单不合规（${refusal.reason}）"
                        return@use
                    }
                    if (index == 0) {
                        response.header("ETag").orEmpty().takeIf { it.isNotEmpty() }?.let { source.etag = it }
                    }
                    source.lastCheckedAt = System.currentTimeMillis()
                    if (best == null || manifest.versionCode > best.versionCode) best = manifest
                }
            } catch (io: IOException) {
                lastReason = Reasons.NETWORK
                lastDetail = io.message ?: io.javaClass.simpleName
            }
            if (fresh) break
        }

        return Attempt(best, fresh, lastReason, lastDetail)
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

        var written = 0L
        var sha256 = ""
        var accepted = false
        var lastError: Refusal? = null

        // 2.5.0：主地址加镜像，逐个试。任何一个成功且核过摘要就停——
        // 失败的那个不记仇，下次检查还是从主地址开始（镜像挂是临时的）。
        // 2.7.0：镜像回退顺序跟检查用同一张表，用户手选的镜像排第一。
        val downloadOrder = source.mirrorOrder()
        val downloadUrls = manifest.apkUrls
            .flatMap { UpdateSources.candidates(it, downloadOrder) }
            .distinct()
        for (url in downloadUrls) {
            part.delete()
            val digest = MessageDigest.getInstance("SHA-256")
            var count = 0L
            try {
                http.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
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
                                count += read
                                onProgress(count, total)
                            }
                        }
                    }
                }

                val actual = digest.digest().toHex()
                val refused = UpdateGate.keepDownloaded(manifest, count, actual)
                if (refused != null) throw Refusal(refused)
                written = count
                sha256 = actual
                lastError = null
                accepted = true
            } catch (refusal: Refusal) {
                lastError = refusal
                RunLog.append(
                    app, "update",
                    "下载源失败 · ${refusal.reason} · ${UpdateSources.hostOf(url)}"
                )
            } catch (io: IOException) {
                lastError = Refusal(Reasons.NETWORK)
                RunLog.append(
                    app, "update",
                    "下载源失败 · ${Reasons.NETWORK} · ${UpdateSources.hostOf(url)}"
                )
            }
            if (accepted) break
        }

        if (!accepted) {
            part.delete()
            val reason = lastError ?: Refusal(Reasons.NETWORK)
            RunLog.append(app, "update", "下载被拒 · ${reason.reason} · 全部 ${downloadUrls.size} 个地址失败")
            throw reason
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
