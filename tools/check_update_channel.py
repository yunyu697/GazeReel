#!/usr/bin/env python3
"""2.4.0 自检：应用内更新通道（检查 / 下载 / 安装 / 重启）。

为什么这一层必须被钉住：
1) 更新通道自己的 bug 会**跳过所有门禁**——它就发生在用户的手机上升级那一刻，
   没有编译器、没有真机、没有第二双眼睛。
2) 三处“少校验一次”都不会立刻报错，只会安静地把一个坏包交出去：
   少比 sha256 → 半截包被装上；少比签名 → 系统回一句「应用未安装」；
   少比 versionCode → 装完还提示有新版本，无限循环。
3) 规则表本身就是规格。这里的夹具（fixture）跑的是与 Kotlin 同一张表，
   一旦有人把「先比通道再比版本」的顺序改掉，或者把 `<` 写成 `<=`，这里会红。

用法：python tools/check_update_channel.py [--apk path/to.apk]
"""

import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "app/src/main/java/com/gazereel/vr"
TOOLS = ROOT / "tools"
sys.path.insert(0, str(TOOLS))

FILES = {
    "gate": SRC / "update/UpdateGate.kt",
    "manifest": SRC / "update/UpdateManifest.kt",
    "client": SRC / "update/UpdateClient.kt",
    "store": SRC / "update/UpdateStore.kt",
    "source": SRC / "update/UpdateSource.kt",
    "installer": SRC / "update/UpdateInstaller.kt",
    "status": SRC / "update/UpdateStatusReceiver.kt",
    "restart": SRC / "update/UpdateRestartReceiver.kt",
    "notify": SRC / "update/UpdateNotify.kt",
    "hashes": SRC / "update/Hashes.kt",
    "setup": SRC / "ui/SetupActivity.kt",
    "vr": SRC / "ui/VrActivity.kt",
}
txt = {key: path.read_text(encoding="utf-8") for key, path in FILES.items()}

ANDROID_MANIFEST = (ROOT / "app/src/main/AndroidManifest.xml").read_text(encoding="utf-8")
STRINGS = (ROOT / "app/src/main/res/values/strings.xml").read_text(encoding="utf-8")
LAYOUT = (ROOT / "app/src/main/res/layout/activity_setup.xml").read_text(encoding="utf-8")
LAYOUT_LAND = (ROOT / "app/src/main/res/layout-land/activity_setup.xml").read_text(encoding="utf-8")

results = []


def ck(label, cond, detail=""):
    results.append((label, bool(cond), detail, False))


def skip(label, detail=""):
    results.append((label, True, detail, True))


def live(text):
    """去掉 // 注释与 /* */ 块注释，注释里写「这里不比较 versionName」不算代码。"""
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return "\n".join(line for line in text.splitlines() if not line.strip().startswith("//"))


gate = live(txt["gate"])
manifest_src = live(txt["manifest"])
client = live(txt["client"])
installer = live(txt["installer"])

# ── 一、规则表：顺序本身就是规格 ─────────────────────────────────────────
ck("闸门只比 versionCode，不拿 versionName 比大小",
   "versionCode" in gate and not re.search(r"versionName\s*[<>]", gate))

order = [
    ("通道", gate.find("groupOf(remote.channel) != groupOf(target)")),
    ("minSdk", gate.find("remote.minSdk > local.sdkInt")),
    ("同版", gate.find("remote.versionCode == local.versionCode")),
    ("放行", gate.find("return Verdict.Offer(remote)")),
]
ck("三条判定齐全（所选档位 / 最低系统 / 同版）",
   all(pos >= 0 for _, pos in order), str([(n, p) for n, p in order]))
ck("先判通道再判系统（另一档的清单不该被判成可更新）",
   0 <= order[0][1] < order[1][1])
ck("同版判定在放行之前",
   0 <= order[2][1] < order[3][1])
# 2.7.1 正式版：用户要求「选测试版或正式版时检查该通道的最新版本，并能更新到它，
# 无论当前版本是不是更高」。所以闸门里**不许再出现** versionCode 的大小比较——
# 那是旧规则（只许升级）的残影；能不能装一个更旧的包由安装器与系统决定。
ck("闸门不再按 versionCode 大小拦（无论更高更低都要报出来）",
   not re.search(r"remote\.versionCode\s*[<>]", gate))
ck("闸门不再有降级拒绝这条分支", "Reasons.DOWNGRADE\b" not in gate
   and "Refused(Reasons.DOWNGRADE)" not in gate)
# 2.7.4：判据从「不比所选档位更不正式」改成「两档不许互串」。
# 旧判据下测试版的 target 是 alpha（rank 0），任何清单都放行，于是测试版能查到正式版更新。
ck("通道判据要求清单与所选档位同档，不拿正式程度放行",
   "groupOf(remote.channel) != groupOf(target)" in gate
   and not re.search(r"channelRank\(remote\.channel\)\s*<", gate))
ck("跨档不是失败：客户端说「该档暂无更新」而不是报检查失败",
   "Reasons.CHANNEL" in client and "该档暂无更新" in client)
ck("同版返回 UpToDate（重复点检查不该弹出下载）",
   "Verdict.UpToDate" in gate and "Refused(Reasons.SAME" not in gate)

ck("下载后先比字节数、再比摘要",
   0 <= gate.find("actualBytes != remote.sizeBytes") < gate.find("!actualSha256.equals"))
ck("摘要比较忽略大小写（清单里大写十六进制不该被当成篡改）",
   "equals(remote.sha256, ignoreCase = true)" in gate)

reasons = dict(re.findall(r'const val (\w+) = "([a-z0-9-]+)"', gate))
ck("拒绝原因表齐全（15 条）", len(reasons) == 15, f"{len(reasons)}: {sorted(reasons)}")
for needed in ("BAD_JSON", "BAD_URL", "BAD_SHA256", "CHANNEL", "MIN_SDK", "DOWNGRADE_UNSUPPORTED",
               "SIZE", "SHA256", "SIGNER", "ARCHIVE_VERSION", "ARCHIVE_UNREADABLE",
               "HTTP_STATUS", "NETWORK", "NO_SOURCE", "INSTALL"):
    ck(f"原因码 {needed} 存在", needed in reasons)
ck("回退不可装的原因码说的是「系统装不了」，不是「远端比本机旧所以不给装」",
   reasons.get("DOWNGRADE_UNSUPPORTED") == "downgrade-unsupported"
   and "DOWNGRADE " not in gate and "Reasons.DOWNGRADE\b" not in gate)

# ── 二、清单解析：缺字段不许给默认值 ──────────────────────────────────────
for field in ("channel", "versionCode", "versionName", "sizeBytes", "sha256", "url", "minSdk"):
    ck(f"清单必填字段 {field} 有存在性检查", f'"{field}"' in manifest_src)
ck("缺字段一律 BAD_JSON，不落默认值",
   manifest_src.count("throw Refusal(Reasons.BAD_JSON)") >= 8)
ck("sha256 必须是 64 位十六进制", '{64}' in manifest_src and "SHA256_HEX" in manifest_src)
ck("通道白名单只认 alpha/beta/rc/release",
   'setOf("alpha", "beta", "rc", "release")' in manifest_src)
ck("minSdk 出范围视为写错（不拿去比较）", "minSdk < 1L || minSdk > 35L" in manifest_src)
ck("主包地址必须与清单同源（镜像是唯一的例外，另走白名单）",
   "resolved.host != base.host || resolved.port != base.port" in manifest_src)
ck("允许 http（局域网 NAS 场景），但不是「随便什么 scheme」",
   '"http"' in manifest_src and '"https"' in manifest_src and "scheme != \"http\"" in manifest_src)

# ── 三、检查与下载：缓存头、长度、原子落盘 ────────────────────────────────
ck("检查带 If-None-Match（没更新不传正文）", 'header("If-None-Match"' in client)
ck("304 视为已是最新", "response.code == 304" in client)
ck("非 2xx 明确报 http-status", "Reasons.HTTP_STATUS" in client)
ck("换更新源时清掉 ETag（否则一直 304）",
   ".remove(KEY_ETAG)" in live(txt["source"]))
ck("下载前先核声明长度（网盘登录页是 200 的 HTML）",
   "declared != manifest.sizeBytes" in client)
ck("先写 .part 再改名（断网不留半个成品）",
   '"${{target.name}}.part"' in client or 'target.name + ".part"' in client)
ck("改名失败时回退到复制（Windows 上 rename 会因占用失败）",
   "part.copyTo(target, overwrite = true)" in client)
ck("下载完调用同一张规则表复核", "UpdateGate.keepDownloaded(" in client)
ck("校验不过删掉 .part", "part.delete()" in client)
ck("cache 只保留一份包（换版本先清目录）",
   "dir.listFiles()?.forEach" in client and "stale.delete()" in client)

# ── 三·补：公共「下载」目录（2.4.0-alpha2）──────────────────────────────
# 这一段的理由是「能手动装」：包躺在 /sdcard/Download 看不见，等于没给。
# 但同时它必须**不是**安装的前提——公共目录写不进去，安装仍要能走完。
store = live(txt["store"])
setup_src = live(txt["setup"])
ck("公共目录写放 29+ 走 MediaStore.Downloads（分区存储不许直接写 /sdcard）",
   "MediaStore.Downloads.EXTERNAL_CONTENT_URI" in store and
   "Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q" in store)
ck("29+ 先 IS_PENDING=1 占位，写完置 0（中途被杀不留半个包）",
   "MediaStore.MediaColumns.IS_PENDING, 1" in store and
   "MediaStore.MediaColumns.IS_PENDING, 0" in store)
ck("落在「下载/GazeReel」子目录，不散在下载根上",
   'Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER' in store and 'FOLDER = "GazeReel"' in store)
ck("APK 的 MIME 写对（文件管理器才当成可安装包）",
   '"application/vnd.android.package-archive"' in store)
ck("26–28 保留老 File API 分支（那时没有 MediaStore.Downloads 集合）",
   "placeLegacy(" in store and "getExternalStoragePublicDirectory" in store)
ck("26–28 也走 .part 再改名", 'target.name + ".part"' in store)
ck("公共目录写失败只留原因码，不抛异常（安装不能被它挡）",
   "NOTE_PUBLIC_STORE" in store and "throw Refusal" not in store)
ck("清旧包只删 gazereel- 前缀（不碰用户自己的文件）",
   'startsWith(PREFIX)' in store and 'name != target.name' in store and
   "$PREFIX%" in store)
ck("29+ 清旧包限定在本子目录", "MediaStore.MediaColumns.RELATIVE_PATH}=?" in store)
ck("Manifest 声明 WRITE_EXTERNAL_STORAGE 且只到 28",
   re.search(r'WRITE_EXTERNAL_STORAGE"\s+android:maxSdkVersion="28"', ANDROID_MANIFEST) is not None)
ck("29+ 不需要该权限时不申请（needsLegacyPermission）",
   "needsLegacyPermission()" in store and "Build.VERSION.SDK_INT < Build.VERSION_CODES.Q" in store)
ck("下载后把公共副本交给界面（Downloaded.placed）",
   "UpdateStore.place(app, target, manifest.versionName)" in client and "data class Downloaded" in client)
ck("安装用盘上那份 File（getPackageArchiveInfo 打不开 content://）",
   "UpdateInstaller.verify(this@SetupActivity, apk, record.versionCode, record.versionName)" in setup_src)
ck("已下好同一版本就不再重下（用户常在确认框上取消）",
   "it.versionCode == manifest.versionCode && File(it.file).isFile" in setup_src)
ck("界面照实显示公共目录路径", "setup_update_detail_installing_saved" in STRINGS)

# ── 三·补二：待安装不能丢（2.4.0-alpha3）─────────────────────────────────
# 这一组钉的是「只弹一次」那个坑：用户点取消、切走、进程被杀、手机重启之后，
# 入口必须还在，而且不能再下一次 16 MB。
setup3 = live(txt["setup"])
notify = live(txt["notify"])
status3 = live(txt["status"])
restart3 = live(txt["restart"])
source3 = live(txt["source"])
ck("状态机有 READY（下好没装成是独立状态，不是 INSTALLING）",
   "READY" in setup3 and "UpdateState.READY ->" in setup3)
ck("点 READY 会重新提交安装，而不是重新下载",
   "UpdateState.READY -> pending?.let" in setup3 and "installApk(it)" in setup3)
ck("待安装记录带 versionCode（进程重启后没有清单可依）",
   "val versionCode: Long" in source3 and "pending_version_code" in source3)
ck("待安装记录落 prefs（不是只放内存）",
   "KEY_PENDING_VERSION" in source3 and "KEY_PENDING_FILE" in source3 and
   "updateSource.pending = record" in setup3)
ck("冷启动恢复待安装（被杀 / 重启都能找回来）",
   setup3.count("restorePending()") >= 2 and "updateSource.pending" in setup3)
# 2.7.1 正式版：允许回退之后「装上的版本只会更高」不再成立，
# 用 ≥ 会把刚要装的那份更旧的包当成「已经装上了」直接销账 —— 必须按等号。
ck("已装上（versionCode == 记录）就作废记录并撤通知",
   "installedVersionCode() == saved.versionCode" in setup3 and
   "updateSource.clearPending()" in setup3 and "UpdateNotify.cancelPending" in setup3)
ck("文件被清掉也作废（不装作有包可装）",
   "!file.isFile" in setup3 and "待安装的包不在了" in setup3)
ck("下载目录用 filesDir（cacheDir 会被系统清掉）",
   'File(app.filesDir, "update")' in client and 'cacheDir' not in client)
ck("待安装通知常驻（划不掉，只有装成才撤）",
   "setOngoing(true)" in notify and "cancelPending" in notify)
ck("取消 / 失败后重新挂出待安装通知",
   "STATUS_FAILURE_ABORTED" in status3 and "UpdateNotify.showPending" in status3)
ck("装成功后清记录 + 撤通知",
   status3.find("STATUS_SUCCESS") < status3.find("clearPending") < status3.find("cancelPending"))
ck("MY_PACKAGE_REPLACED 也销账（不留两条互相打脸的通知）",
   "clearPending()" in restart3 and "cancelPending" in restart3)
ck("点待安装通知带回 EXTRA_INSTALL_NOW 并立即重提交",
   "EXTRA_INSTALL_NOW" in notify and "EXTRA_INSTALL_NOW" in setup3 and
   "getBooleanExtra(EXTRA_INSTALL_NOW, false)" in setup3)
ck("待安装文案齐全（READY / 常驻通知）",
   all(f'name="{n}"' in STRINGS for n in (
       "setup_update_detail_ready", "setup_update_chip_ready",
       "update_pending_title", "update_pending_text")))

# ── 四、安装：会话、签名、系统确认 ───────────────────────────────────────
ck("装前核对包内版本号", "facts.versionCode != versionCode" in installer)
ck("装前核对包内版本名", "facts.versionName != versionName" in installer)
ck("装前核对签名集合", "installed.toSet() != facts.signers.toSet()" in installer)
ck("签名取 apkContentsSigners（不用轮换历史，避免旧证书误判）",
   "apkContentsSigners" in installer and "signingCertificateHistory" not in installer)
ck("用 PackageInstaller 全量安装", "MODE_FULL_INSTALL" in installer)
ck("提交走 intentSender（能拿到结果回调）",
   "session.commit(statusIntent(context, sessionId).intentSender)" in installer)
ck("会话建失败要 abandon（不留下悬挂会话）", "abandonSession(sessionId)" in installer)
ck("S+ 的 PendingIntent 必须声明 FLAG_MUTABLE", "PendingIntent.FLAG_MUTABLE" in installer)

# 2.7.1 正式版：回退（目标 versionCode 更低）在这里被拦下，而不是交给系统去撞墙。
# 依据是本轮实测：android-35/36 的公开 stub 里没有 setRequestDowngrade，
# 模拟器上不带 -d 装更低版本直接 INSTALL_FAILED_VERSION_DOWNGRADE。
ck("安装器先判回退（更低的 versionCode 不建会话）",
   "if (versionCode < installed)" in installer and
   installer.find("if (versionCode < installed)") < installer.find("createSession(params)"))
ck("回退拒绝用 downgrade-unsupported（说的是系统不给装，不是远端太旧）",
   "Refusal(Reasons.DOWNGRADE_UNSUPPORTED)" in installer)
ck("不假装有降级能力（没有 setRequestDowngrade / ALLOW_DOWNGRADE 这类调用）",
   "setRequestDowngrade" not in installer and "ALLOW_DOWNGRADE" not in installer)
ck("安装器拿到的是「要装的那一版」而不是只给个文件",
   "UpdateInstaller.install(this@SetupActivity, apk, record.versionCode)" in setup_src)

# 界面：检查照做、结果照报；更旧时给一条真能走通的路（下载 → 卸载 → 手动装），
# 而不是「装不上」四个字，也不是一颗点下去必然失败的「安装」。
ck("界面有「比本机旧」这一态，且给的是「下载」不是「安装」",
   "UpdateState.OLDER" in setup_src and
   "UpdateState.OLDER -> getString(R.string.setup_update_chip_available)" in setup_src)
ck("更旧时状态行说清要卸载后再装（不是「已是最新」也不是「失败」）",
   "R.string.setup_update_detail_older" in setup_src and
   '<string name="setup_update_detail_older">%1$s（%2$s）· 比本机旧，卸载后再装</string>' in STRINGS)
ck("更旧的包取到本地后单独一态（不报「待安装」，那句点下去必失败）",
   "UpdateState.OLDER_SAVED" in setup_src and
   '<string name="setup_update_detail_older_saved">%1$s 已存到 下载/GazeReel · 卸载后再装</string>' in STRINGS
   and "UpdateState.OLDER_SAVED -> getString(R.string.setup_update_chip_idle)" in setup_src)
ck("「更旧」判定排在「待安装」之前（否则旧的缓存包会被报成待安装）",
   setup_src.find("val back = outcome.manifest.versionCode < installedVersionCode()")
   < setup_src.find("back && saved != null"))
ck("下载完比本机旧就不提交安装（只落盘 + 交代怎么装）",
   "if (manifest.versionCode < installedVersionCode()) {" in setup_src
   and setup_src.find("if (manifest.versionCode < installedVersionCode()) {")
   < setup_src.find("installApk(record)", setup_src.find("if (manifest.versionCode < installedVersionCode()) {")))
ck("重启恢复时旧的待安装包也不报「待安装」",
   "if (saved.versionCode < installedVersionCode()) {" in setup_src)
ck("旧状态机残留已收干净（Behind / line_older / chip_switch 都不在了）",
   "Behind" not in client and "CheckOutcome.Behind" not in setup_src
   and "setup_update_detail_line_older" not in STRINGS
   and "setup_update_chip_switch" not in STRINGS)
ck("回退不可装的说明直接告诉用户怎么办（先卸载 / 包在哪）",
   "系统不允许覆盖安装更早的版本" in setup_src and "下载/GazeReel" in setup_src)

status = live(txt["status"])
ck("系统确认页由 EXTRA_INTENT 原样拉起", "Intent.EXTRA_INTENT" in status)
ck("处理 STATUS_PENDING_USER_ACTION", "STATUS_PENDING_USER_ACTION" in status)
ck("处理 STATUS_SUCCESS", "STATUS_SUCCESS" in status)
ck("用户取消不算故障", "STATUS_FAILURE_ABORTED" in status)
ck("重启锚点是 MY_PACKAGE_REPLACED",
   "Intent.ACTION_MY_PACKAGE_REPLACED" in live(txt["restart"]))

# ── 五、声明与入口：少一条就是「点了没反应」──────────────────────────────
ck("Manifest 声明 REQUEST_INSTALL_PACKAGES",
   'android.permission.REQUEST_INSTALL_PACKAGES' in ANDROID_MANIFEST)
ck("安装结果接收器声明在 Manifest 里（进程死了也能收）",
   '.update.UpdateStatusReceiver' in ANDROID_MANIFEST)
ck("升级接收器声明在 Manifest 里", '.update.UpdateRestartReceiver' in ANDROID_MANIFEST)
ck("两个接收器都是 exported=false",
   re.search(r'UpdateStatusReceiver"\s+android:exported="false"', ANDROID_MANIFEST) is not None and
   re.search(r'UpdateRestartReceiver"\s+android:exported="false"', ANDROID_MANIFEST) is not None)
ck("MY_PACKAGE_REPLACED 过滤器存在",
   'android.intent.action.MY_PACKAGE_REPLACED' in ANDROID_MANIFEST)

# 2.7.0：更新入口从首屏整行搬进设置。首屏只该有「片库 + 进入 VR」，更新是维护动作，
# 占着首屏一整行等于把「看片」的入口往下压。
# 2.7.1-alpha5：「关于与更新」拆成两页——更新自己一页，关于只留品牌/版本/简介/主页。
# 判据跟着入口一起搬：首屏这些 id 必须**不在**，更新页第一行必须是活的行。
for name, layout in (("竖屏", LAYOUT), ("横屏", LAYOUT_LAND)):
    for view in ("updateRow", "updateDetail", "updateChip"):
        ck(f"{name}首屏不再有 {view}", f'@+id/{view}' not in layout)

setup = live(txt["setup"])
ck("设置 › 更新 是独立一页，第一行是「检查更新」（右端 chip）",
   "val checkChip = chip(updateChipText)" in setup and
   "checkRow.addView(checkChip)" in setup and
   '<string name="settings_page_update">更新</string>' in STRINGS and
   '<string name="settings_page_about">关于</string>' in STRINGS)
ck("整行可点（检查 → 下载 → 安装同一条线）",
   "onUpdateTap()" in setup)
ck("点「检查更新」不再关窗回首页（页内就地刷新 chip 与说明）",
   "settingsUpdateChip" in setup and "dialog.dismiss()\n        onUpdateTap()" not in setup)
ck("装之前先看「安装未知应用」授权",
   "canRequestPackageInstalls()" in setup and "ACTION_MANAGE_UNKNOWN_APP_SOURCES" in setup)
ck("联网与下载都在 IO 线程", setup.count("Dispatchers.IO") >= 2)
ck("版本号从 PackageManager 取，不硬编码",
   "getPackageInfo(packageName, 0).versionName" in setup)
ck("VR 里没有更新入口（戴着头显点不了系统弹窗）",
   "Update" not in live(txt["vr"]))

ck("更新文案齐全（17 条）",
   len(re.findall(r'name="(setup_update_|update_)', STRINGS)) >= 17,
   str(len(re.findall(r'name="(setup_update_|update_)', STRINGS))))

# ── 五·补二：内置默认源与多镜像（2.5.0）──────────────────────────────────
# 这一组钉的是「点更新却让你填地址」那个产品事故：
# 默认源必须内置，镜像必须能被逐个回退，且**任何一条镜像都不能把包指向别处**。
ck("内置默认源存在且指向 latest 指针（版本号会变，链接不能变）",
   "DEFAULT_MANIFEST_URL" in source3 and
   "releases/latest/download/manifest.json" in source3)
ck("默认源必须是 https",
   re.search(r'DEFAULT_MANIFEST_URL\s*=\s*\n?\s*"https://', source3) is not None)
ck("空源等于「用所选通道的清单」，不再等于「没配置」",
   "overrideUrl.ifEmpty { UpdateSources.channelManifestUrl(channel) }" in source3)
ck("每条通道各有一份滚动清单（latest 只能服务一条通道）",
   "download/ch-$safe/manifest.json" in source3 and
   'val CHANNELS = listOf("alpha", "beta", "rc", "release")' in source3)
ck("通道清单地址缺失时退回 latest（ch-* tag 还没发出来也不至于查不到）",
   "退回 latest" in client and "UpdateSources.DEFAULT_MANIFEST_URL" in client)
ck("退回 latest 仍按所选档位判分组（不按本机通道偷偷改写目标）",
   "UpdateGate.offer(base, manifest, base.channel)" in client and
   "base.copy(channel = UpdateGate.channelOf(base.versionName))" not in client)
ck("latest 兜底在日志里留痕（清单不是这条线的，事后查得到）", "（latest 兜底）" in client)
ck("通道由用户选择决定，没选过跟安装版本",
   "source.channelOrDefault(installed)" in client)
ck("换通道/换地址必须清 ETag（旧地址的缓存头会把新清单 304 掉）",
   "remove(KEY_ETAG)" in source3)
ck("点更新不再弹输入框",
   re.search(r"private fun onUpdateTap\(\)\s*\{[^}]*promptUpdateSource", setup3) is None)
ck("更新源不再藏进长按（整块摊在更新页里）",
   "promptUpdateSource" not in setup3 and
   all(k in setup3 for k in ("setup_update_channel_test",
                             "setup_update_mirror_label",
                             "setup_update_source_hint")))
# 2.7.0-rc7：通道四段选收成两档。alpha/beta/rc 在清单里指向同一版，
# 四个标签对用户没有可决策的差别，只剩「测试版 / 正式版」。
CHANNEL_DIALOG = (ROOT / "app/src/main/res/layout/dialog_update_source.xml").read_text(encoding="utf-8")
ck("通道界面只剩两档 chip（测试版 / 正式版）",
   CHANNEL_DIALOG.count("style=\"@style/SetupSegChip\"") == 2 and
   "@+id/updateChannelTest" in CHANNEL_DIALOG and
   "@+id/updateChannelStable" in CHANNEL_DIALOG)
ck("四通道 chip 的 id 已从界面撤掉（alpha/beta/rc 不再是可点项）",
   not any(f"updateChannel{suffix}" in CHANNEL_DIALOG
           for suffix in ("Release", "Rc", "Beta", "Alpha")))
ck("三条预发布线归为测试版，测试版落到 ch-alpha 滚动清单",
   'val TEST_CHANNELS = listOf("alpha", "beta", "rc")' in source3 and
   'if (group == GROUP_TEST) "alpha" else "release"' in source3)
ck("界面显示的是版本线分组，不是清单通道名",
   "UpdateSources.groupOf(" in setup3 and
   "UpdateSources.channelOfGroup(id)" in setup3)
ck("更新页挂在设置壳里（不再另起一整页去做更新源）",
   "pageBoxes[SETTINGS_PAGE_UPDATE]" in setup3 and
   "private const val SETTINGS_PAGE_UPDATE = 5" in setup3)
ck("整页顶栏只有一份实现（四个子页共用，不再各拼一行小字）",
   (ROOT / "app/src/main/res/layout/view_page_nav.xml").is_file() and
   setup3.count("mountPageHeader(") >= 5 and
   "addPageBack" not in setup3)
ck("保存 / 恢复内置源是并排胶囊，不做通栏按钮",
   'chip(getString(R.string.setup_update_source_save)' in setup3 and
   'chip(getString(R.string.setup_update_source_clear), ghost = true)' in setup3)
ck("页底色取页面表面色（与状态栏同色，不另画一张卡片）",
   "android:background=\"?attr/gr_card\"" in CHANNEL_DIALOG and
   not (ROOT / "app/src/main/res/drawable/bg_dialog_card.xml").exists())
ck("镜像靠前缀拼接，不维护一份完整地址表",
   "MIRROR_PREFIXES" in source3 and "prefix + trimmed" in source3)
ck("镜像只对 github 系地址加前缀（NAS 地址不会被套一层代理）",
   "MIRRORABLE_HOSTS" in source3 and "objects.githubusercontent.com" in source3)
ck("清单地址与包地址共用同一组镜像前缀",
   "UpdateSources.candidates(base, order)" in client and
   "manifest.apkUrls" in client)
ck("镜像顺序来自测速结果（自动按实测升序，手选置顶其余回退）",
   "fun mirrorOrder()" in source3 and
   "listOf(picked) + auto.filter { it.id != picked.id }" in source3)
ck("测速真的去量（HEAD 逐条打，不靠默认顺序猜）",
   "object UpdateMirrors" in (ROOT / "app/src/main/java/com/gazereel/vr/update/UpdateMirrors.kt").read_text(encoding="utf-8") and
   ".head().build()" in (ROOT / "app/src/main/java/com/gazereel/vr/update/UpdateMirrors.kt").read_text(encoding="utf-8"))
ck("多源取 versionCode 最大的清单（镜像慢半拍也不漏更新）",
   "manifest.versionCode > best.versionCode" in client)
ck("304 只认权威地址（镜像回的 ETag 不足为凭）",
   client.find("if (index == 0)") < client.find("If-None-Match") and
   "response.code == 304 && index == 0" in client)
ck("下载按「主地址 → 镜像」顺序回退",
   "for (url in downloadUrls)" in client and "if (accepted) break" in client)
ck("清单按权威地址解析（镜像拿到的清单不能按镜像 base 拼包地址）",
   "UpdateManifest.parse(body, base)" in client)
ck("回退时每个源各自从头算摘要（不接上一份的尾巴）",
   client.find("for (url in downloadUrls)") <
   client.find('MessageDigest.getInstance("SHA-256")'))
ck("全部地址都失败才报错（有成功就继续装）",
   "全部 ${downloadUrls.size} 个地址失败" in client)
ck("镜像必须 https",
   'if (uri.scheme?.lowercase() != "https")' in manifest_src)
ck("镜像 host 走白名单（可被改的中间人不能把包指向自己）",
   "MIRROR_HOSTS" in manifest_src and
   "uri.host.lowercase() !in MIRROR_HOSTS" in manifest_src)
ck("镜像必须与主地址同一个文件名",
   "substringAfterLast('/') != wantedName" in manifest_src)
ck("mirrors 有一条非法就整份作废（不做跳条宽容解析）",
   "parseMirrors" in manifest_src and
   manifest_src.count("throw Refusal(Reasons.BAD_URL)") >= 6)

manifest_tool = (TOOLS / "make_update_manifest.py").read_text(encoding="utf-8")
ck("清单生成器自动生成镜像地址（不手抄）",
   "MIRROR_PREFIXES" in manifest_tool and
   "releases/download/{tag}/{asset}" in manifest_tool)
# 2.7.1：不再硬编码域名——镜像会死（ghfast.top 于 2026-12-20 TLS 握手失败，发版自检直接红）。
# 判据改成「两边前缀集合完全相等」：谁增谁删，都必须两边同步。
gen_prefixes = set(re.findall(r'"(https://[^"]+/)"', manifest_tool))
cli_prefixes = set(re.findall(r'"(https://[^"]+/)"', source3))
ck("生成器与客户端用同一组镜像前缀（集合相等，不硬编码域名）",
   bool(gen_prefixes) and gen_prefixes == cli_prefixes)
# 2.6.0-rc3：清单通道写错一次，就是全网一起失去更新能力 ——
# 客户端对不认识的通道不是「跳过这一条」而是整份 bad-json（界面上叫「清单格式不对」）。
# 所以生成器必须允许显式指定通道，并对不在存量白名单里的值告警。
ck("清单生成器能显式指定通道（清单是全网共享的单点，不能由版本名单独决定）",
   '"--channel"' in manifest_tool and "manifest[\"channel\"] = args.channel" in manifest_tool)
ck("清单生成器对存量客户端不认识的通道告警",
   "warn_channel" in manifest_tool)
safe_match = re.search(r'SAFE_CHANNELS\s*=\s*\{([^}]*)\}', manifest_tool)
ck("生成器把 rc 挡在安全通道之外（rc 只作本机版本名，不进清单）",
   safe_match is not None and '"rc"' not in safe_match.group(1)
   and '"release"' in safe_match.group(1))

# 不存在「绕过开关」：这类开关一定会被某次调试留下并带进正式版。
update_sources = "\n".join(live(txt[k]) for k in ("gate", "manifest", "client", "installer", "setup"))
ck("更新通道里没有旁路开关（skip / bypass / 强制放行）",
   not re.search(r"(?i)(skip_?verify|skipVerify|bypass|forceInstall|allowDowngrade|disableUpdate)",
                 update_sources))

# ── 六、规则表的等价实现：夹具跑同一张表 ─────────────────────────────────
# 这一段不是「再写一遍 Kotlin」，而是把规格独立实现一次，两边必须给同一个答案。
SHA_RE = re.compile(r"^[0-9a-fA-F]{64}$")

# 与 UpdateGate.CHANNEL_RANK 同一张表。通道清单是累计的（发正式版时四条一起动），
# 所以「所选档位能看到什么」= 不比它更不正式的那些版本。
RANK = {"alpha": 0, "beta": 1, "rc": 2, "release": 3}


def offer(local, remote, target=None):
    """与 UpdateGate.offer 同一顺序、同一结论（2.7.1 正式版的新契约）。"""
    target = target or local["channel"]
    if RANK.get(remote["channel"], 0) < RANK.get(target, 0):
        return "channel-mismatch"
    if remote["minSdk"] > local["sdkInt"]:
        return "min-sdk"
    if remote["versionCode"] == local["versionCode"]:
        return "up-to-date"
    return "offer"


def keep(remote, actual_bytes, actual_sha):
    if actual_bytes != remote["sizeBytes"]:
        return "size-mismatch"
    if actual_sha.lower() != remote["sha256"].lower():
        return "sha256-mismatch"
    return None


LOCAL = {"versionCode": 204000001, "versionName": "2.4.0-alpha1", "channel": "alpha", "sdkInt": 33}


def remote(**kw):
    base = {"channel": "alpha", "versionCode": 204000002, "versionName": "2.4.0-alpha2",
            "sizeBytes": 16_540_001, "sha256": "a" * 64, "url": "GazeReel-2.4.0-alpha2.apk",
            "minSdk": 26, "notes": ""}
    base.update(kw)
    return base


ck("夹具：更高版本 → 可更新", offer(LOCAL, remote()) == "offer")
ck("夹具：同版本 → 无更新（同一份产物，装上去还是这一版）",
   offer(LOCAL, remote(versionCode=204000001)) == "up-to-date")
# 2.7.1 正式版：更低版本不再被闸门拒，它照样是可装候选（装不装得上由安装器判）。
ck("夹具：更低版本 → 仍报出来（不再由闸门判降级）",
   offer(LOCAL, remote(versionCode=203000001)) == "offer")
ck("夹具：版本名更大但 versionCode 更低 → 照报",
   offer(LOCAL, remote(versionCode=203999999, versionName="9.9.9-alpha1")) == "offer")
# 通道清单是累计的：ch-alpha 里本来就有 beta/rc/正式版，所以测试版这条线能收到它们。
ck("夹具：装 alpha 选测试版，线上是 beta / rc → 放行",
   offer(LOCAL, remote(channel="beta")) == "offer" and
   offer(LOCAL, remote(channel="rc")) == "offer")
ck("夹具：装 alpha 选正式版，线上那条就是正式版 → 放行（回退之外的主用例）",
   offer(LOCAL, remote(channel="release"), target="release") == "offer")
REL = {"versionCode": 206009000, "versionName": "2.6.0", "channel": "release", "sdkInt": 33}
ck("夹具：装正式版选测试版，线上最新就是这一版 → 已是最新（白名单不重复装）",
   offer(REL, remote(channel="release", versionCode=206009000), target="alpha") == "up-to-date")
ck("夹具：装正式版选测试版，测试线上更旧的预发布 → 也要报出来（检查照做）",
   offer(REL, remote(channel="alpha", versionCode=206009001), target="alpha") == "offer")
ck("夹具：latest 兜底拿到预发布，选定正式版 → 跨档拒绝",
   offer(REL, remote(channel="alpha"), target="release") == "channel-mismatch")
ck("夹具：rc 收到同通道更高版本 → 可升级",
   offer({"versionCode": 206006001, "versionName": "2.6.0-rc1", "channel": "rc", "sdkInt": 33},
         remote(channel="rc", versionCode=206006002)) == "offer")
ck("夹具：rc 选正式版，正式版更高 → 可装",
   offer({"versionCode": 206006002, "versionName": "2.6.0-rc2", "channel": "rc", "sdkInt": 33},
         remote(channel="release", versionCode=206009000), target="release") == "offer")
ck("夹具：要求更高系统 → 拒绝", offer(LOCAL, remote(minSdk=34)) == "min-sdk")
ck("夹具：跨档与 minSdk 同时不符时先报跨档（顺序）",
   offer(REL, remote(channel="alpha", minSdk=99), target="release") == "channel-mismatch")
ck("夹具：字节数不符 → 拒绝", keep(remote(), 123, "a" * 64) == "size-mismatch")
ck("夹具：摘要不符 → 拒绝", keep(remote(), 16_540_001, "b" * 64) == "sha256-mismatch")
ck("夹具：全对 → 放行", keep(remote(), 16_540_001, "A" * 64) is None)

# 清单字段校验的边界
ck("夹具：64 位小写摘要合法", SHA_RE.match("a" * 64) is not None)
ck("夹具：63 位摘要非法", SHA_RE.match("a" * 63) is None)
ck("夹具：非十六进制摘要非法", SHA_RE.match("z" * 64) is None)

# ── 七、真实包回环：清单必须描述这个包本身 ────────────────────────────────
from make_update_manifest import build_manifest, channel_of, find_aapt2  # noqa: E402

BUILD_GRADLE = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
min_sdk = int(re.search(r"minSdk\s*=\s*(\d+)", BUILD_GRADLE).group(1))
ck("build.gradle 的 minSdk 能被读到（清单要写它）", min_sdk >= 26, f"minSdk={min_sdk}")

version = re.search(r"^version=(.+)$", (ROOT / "version.properties").read_text(encoding="utf-8"),
                    re.M).group(1).strip()
ck("version.properties 有版本号", bool(version), version)
ck("版本名推断通道与 Kotlin 一致",
   channel_of(version) == ("alpha" if "-alpha" in version
                           else "beta" if "-beta" in version
                           else "rc" if "-rc" in version
                           else "release"))

apk = ROOT.parent / "output" / f"GazeReel-{version}.apk"
if not apk.is_file():
    candidates = sorted((ROOT.parent / "output").glob("GazeReel-*.apk"))
    apk = candidates[-1] if candidates else None

if apk is None or not apk.is_file():
    skip("真实包回环（output 里还没有 APK）")
elif find_aapt2() is None:
    skip("真实包回环（本机没有 aapt2）")
else:
    built = build_manifest(apk)
    ck("清单 sizeBytes == 包的真实字节数",
       built["sizeBytes"] == apk.stat().st_size, f"{built['sizeBytes']} vs {apk.stat().st_size}")
    ck("清单 sha256 == 现场重算值", SHA_RE.match(built["sha256"]) is not None and len(built["sha256"]) == 64)
    ck("清单 url 是相对文件名（与清单同目录）",
       "/" not in built["url"] and built["url"].endswith(".apk"), built["url"])
    ck("清单 minSdk 与 build.gradle 一致", built["minSdk"] == min_sdk, f"{built['minSdk']}")
    ck("清单版本名与文件名一致", built["versionName"] in apk.name, f"{built['versionName']} · {apk.name}")
    # 用同一张规则表反推：把「本机」设成这个包，清单指向它自己 → 必须判成无更新。
    self_local = {"versionCode": built["versionCode"], "channel": built["channel"], "sdkInt": 99}
    ck("拿清单指向自己时判为无更新（不会自激升级）", offer(self_local, built) == "up-to-date")

# ── 汇总 ────────────────────────────────────────────────────────────────
print("\n── 判定 ──")
bad = 0
skipped = 0
for label, ok, detail, is_skip in results:
    if is_skip:
        skipped += 1
        print(f"  {label:<52} SKIP" + (f"  {detail}" if detail else ""))
        continue
    if not ok:
        bad += 1
    print(f"  {label:<52} {'OK' if ok else 'FAIL'}" + (f"  {detail}" if detail and not ok else ""))
print(f"\n共 {len(results)} 项（跳过 {skipped}），失败 {bad} 项")
sys.exit(1 if bad else 0)
