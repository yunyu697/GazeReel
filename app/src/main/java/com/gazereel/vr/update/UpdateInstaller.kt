package com.gazereel.vr.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import com.gazereel.vr.data.RunLog
import java.io.File

/**
 * 2.4.0：把 APK 交给系统安装器。
 *
 * 用 `PackageInstaller` 而不是 `ACTION_VIEW` 打开文件：
 * 前者能拿到安装结果的回调（用户点了取消也知道），
 * 后者只是把手机交给某个文件管理器，装了没装、装的是哪个，我们一概不知。
 *
 * 有一件事必须说清楚：**这里不可能静默安装**。
 * 没有系统签名或 device owner 身份，Android 一定会弹一次系统确认框，
 * 用户还得在设置里给过「安装未知应用」的授权。这不是实现不够努力，是系统边界。
 */
object UpdateInstaller {

    const val ACTION_STATUS = "com.gazereel.vr.action.UPDATE_STATUS"
    const val EXTRA_SESSION = "session_id"

    data class ArchiveFacts(
        val versionCode: Long,
        val versionName: String,
        val signers: List<String>
    )

    fun archiveFacts(context: Context, apk: File): ArchiveFacts? {
        val info = context.packageManager.getPackageArchiveInfo(apk.absolutePath, signatureFlags())
            ?: return null
        return ArchiveFacts(
            versionCode = PackageInfoCompat.getLongVersionCode(info),
            versionName = info.versionName.orEmpty(),
            signers = signersOf(info)
        )
    }

    fun installedSigners(context: Context): List<String> = try {
        val info = context.packageManager.getPackageInfo(context.packageName, signatureFlags())
        signersOf(info)
    } catch (error: Exception) {
        emptyList()
    }

    /** 本机当前的 versionCode；读不到就按 0（等于「无法判断回退」，不额外拦）。 */
    fun installedVersionCode(context: Context): Long = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        PackageInfoCompat.getLongVersionCode(info)
    } catch (error: Exception) {
        0L
    }

    /**
     * 装之前的三道核对。返回 null 表示可以交给系统，否则是拒绝原因。
     *
     * 签名这一条最容易踩：清单指向一个用别的 key 签的包，下载、校验、点击全都顺利，
     * 最后系统冷冷回一句「应用未安装」。在这里先拦，日志里能看出是签名对不上。
     */
    fun verify(context: Context, apk: File, manifest: UpdateManifest): String? =
        verify(context, apk, manifest.versionCode, manifest.versionName)

    /**
     * 2.4.0-alpha3：只拿「该装的版本」来核，不再依赖一份拿在手上的清单。
     *
     * 因为「待安装」这个状态要活过进程重启：那时清单早就没了，prefs 里只剩
     * 版本名与 versionCode，而这两条正是三道核对里唯一依赖清单的部分。
     */
    fun verify(context: Context, apk: File, versionCode: Long, versionName: String): String? {
        val facts = archiveFacts(context, apk) ?: return Reasons.ARCHIVE_UNREADABLE
        // 清单与包必须是同一个版本。清单写 2.4.0、包里是 2.3.0 的话，
        // 装完下次检查还会看到同一个“新版本”，变成永远升不完的循环。
        if (facts.versionCode != versionCode) return Reasons.ARCHIVE_VERSION
        if (facts.versionName != versionName) return Reasons.ARCHIVE_VERSION

        val installed = installedSigners(context)
        if (installed.isEmpty() || facts.signers.isEmpty()) return Reasons.SIGNER
        if (installed.toSet() != facts.signers.toSet()) return Reasons.SIGNER
        return null
    }

    /**
     * 建会话、写入、提交；返回 sessionId 便于日志对照回调。
     *
     * 2.7.1 正式版：`versionCode` 传**要装的那一版**，先判这是不是一次回退。
     *
     * 回退（远端比本机旧）在公开 API 下装不了，这件事本轮实测确认过，不是猜的：
     * - `PackageInstaller.SessionParams` 在 android-35 / android-36 的公开 stub 里
     *   **没有** `setRequestDowngrade` 之类的方法（惰性降级只有系统签名或 shell 拿得到，
     *   对应 `INSTALL_ALLOW_DOWNGRADE`，需要 `INSTALL_PACKAGES` 权限）；
     * - 模拟器（SDK 35 / Android 15）上装 207010023 再装 207009000，
     *   `pm install` 不带 -d 直接回 `INSTALL_FAILED_VERSION_DOWNGRADE:
     *   Update version code 207009000 is older than current 207010023`。
     *
     * 所以这里主动拒绝并给出 `DOWNGRADE_UNSUPPORTED`：让用户在状态行里看到
     * 「比本机旧、装不上、要回退得先卸载」，而不是点了安装、等半天、
     * 收到系统一句「应用未安装」。**平台的墙不必替用户去撞一次。**
     */
    fun install(context: Context, apk: File, versionCode: Long): Int {
        val installed = installedVersionCode(context)
        if (versionCode < installed) {
            RunLog.append(
                context,
                "update",
                "拒绝回退安装 · 目标 $versionCode < 本机 $installed（公开 API 无降级能力）"
            )
            throw Refusal(Reasons.DOWNGRADE_UNSUPPORTED)
        }

        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        params.setSize(apk.length())

        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0, apk.length()).use { output ->
                    apk.inputStream().use { input -> input.copyTo(output, 64 * 1024) }
                    session.fsync(output)
                }
                session.commit(statusIntent(context, sessionId).intentSender)
            }
        } catch (error: Exception) {
            runCatching { installer.abandonSession(sessionId) }
            RunLog.append(
                context,
                "update",
                "建安装会话失败 · ${error.javaClass.simpleName}: ${error.message}"
            )
            throw Refusal(Reasons.INSTALL)
        }
        return sessionId
    }

    private fun statusIntent(context: Context, sessionId: Int): PendingIntent {
        val intent = Intent(context, UpdateStatusReceiver::class.java)
            .setAction(ACTION_STATUS)
            .putExtra(EXTRA_SESSION, sessionId)
        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        // 系统要在回调里塞 STATUS_* 与「确认安装」的 Intent，必须可变。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) flags = flags or PendingIntent.FLAG_MUTABLE
        return PendingIntent.getBroadcast(context, sessionId, intent, flags)
    }

    private fun signatureFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }

    private fun signersOf(info: PackageInfo): List<String> {
        val signatures: Array<Signature>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        }
        return signatures?.map { it.toByteArray().sha256Hex() }.orEmpty()
    }
}
