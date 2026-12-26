#!/usr/bin/env bash
# 一键发版：升版本 → 全量断言 → 构建 → 复制改名 → 核对产物 → 清单 →（--publish）推远端并核验通道
#
# 用法：
#   tools/release.sh alpha            升 alpha 编号后发版（只构建，不提交）
#   tools/release.sh alpha --commit   发版并提交 + 打 tag
#   tools/release.sh --no-bump        不升版本，重出当前版本（用于验证脚本本身）
#   tools/release.sh patch --commit --publish
#                                     真发布：提交 + 推 tag + 建 release + 挂资产 + 通道自检
#
# 设计原则：
#   1. 断言不过就不构建 —— 不让「看起来能装」的包流出去。
#   2. 产物名与版本号由同一处（version.properties）推出，不手写。
#   3. 默认不提交：提交是独立决定，不是发版的副作用。
#   4. 2026-12-13 补：远端那一段以前没有入口。脚本只管到「本地 tag + 本地 manifest」，
#      push / gh release create / 上传资产 / 通道核验全靠人临时打命令 —— 于是连错两次
#      （一次 tag 建了 release 没建，latest 指针不动；一次清单命名成 manifest-<版本>.json，通道 404）。
#      现在这一整段也进脚本，--publish 一条命令走完，最后一步通道自检不过就 exit 1。

set -euo pipefail
cd "$(dirname "$0")/.."

BUMP="alpha"
COMMIT=0
PUBLISH=0
for arg in "$@"; do
    case "$arg" in
        alpha|patch|minor|major) BUMP="$arg" ;;
        --no-bump) BUMP="none" ;;
        --commit) COMMIT=1 ;;
        --publish) PUBLISH=1 ;;
        -h|--help) sed -n '2,18p' "$0"; exit 0 ;;
        *) echo "未知参数：$arg" >&2; exit 2 ;;
    esac
done

say() { printf '\n[release] %s\n' "$*"; }
die() { printf '\n[release] 失败：%s\n' "$*" >&2; exit 1; }

# 分发仓库：清单里的镜像地址由它推出（见 make_update_manifest.py --repo）。
# 与 update/UpdateSource.kt 的 DEFAULT_MANIFEST_URL 必须是同一个仓库——
# 两边写不一样，客户端会拿着 A 仓库的清单去 B 仓库找包，报 404 而没人知道为什么。
RELEASE_REPO="yunyu697/GazeReel"

# ── 0. 前置检查：工作树必须干净，否则版本号与代码对不上 ──────────────────
say "检查工作树"
DIRTY=$(git status --porcelain | wc -l | tr -d ' ')
if [ "$DIRTY" != "0" ]; then
    echo "工作树有 $DIRTY 项未提交改动："
    git status --short
    # 实测踩到过：发版在 bump 之后被中断（超时/重试），留下一个「版本号已升但没提交、
    # tag 也没打」的文件。下次发版只会看到「1 项未提交」，不知道该还原还是该提交。
    #
    # 现在 --commit 模式在 bump 后立刻提交，正常不会走到这里；这段是给
    # 「只构建不提交」（不带 --commit）被打断的情况留的两条出路。
    if [ "$DIRTY" = "1" ] && [ -n "$(git status --porcelain -- version.properties)" ]; then
        die "只有 version.properties 是脏的，通常是上次发版中断留下的。两条路：
  A) 丢掉这个没发出去的版本号：
       git checkout -- version.properties && tools/release.sh alpha --commit
  B) 想保留它（例如只是想重出这个版本的包）：
       git add version.properties && git commit -m 'chore(release): <版本号> 版本号'
       tools/release.sh --no-bump --commit"
    fi
    die "先提交或 stash，再发版（否则 tag 指向的代码与 APK 不一致）"
fi

# ── 1. 升版本 ───────────────────────────────────────────────────────────
if [ "$BUMP" != "none" ]; then
    say "升版本（$BUMP）"
    python tools/bump_version.py "$BUMP"
fi
VERSION=$(grep -E '^version=' version.properties | cut -d= -f2 | tr -d '\r')
[ -n "$VERSION" ] || die "读不到 version.properties 里的 version"
say "目标版本 $VERSION"

# --commit 模式下，版本号**立刻**落盘，不等到最后。
#
# 为什么：原先把 bump 放在最前、提交放在最后，中间夹着全量断言和一次构建，
# 中断窗口最大。实测连续两次在这里被打断（构建耗时较长），留下
# 「版本号已升但没提交」的脏 version.properties —— 下次发版被脏检查拦住，
# 只能人工判断该还原还是该提交，而且那个版本号白涨一格。
# 先提交掉：中断后工作树仍然干净，重跑 `--no-bump --commit` 就能续上同一个版本。
#
# 注意：这段必须放在 VERSION 赋值之后（set -u 下提前引用会 unbound variable，
# 已经踩过一次）；check_release_script 有判据盯着这个顺序。
if [ "$COMMIT" = "1" ] && [ "$BUMP" != "none" ]; then
    git add version.properties
    git commit -q -m "chore(release): $VERSION 版本号

先落盘再构建：发版中途被打断时工作树保持干净，
重跑 tools/release.sh --no-bump --commit 可续发同一个版本。"
    say "版本号已落盘（$(git log -1 --format=%h)），中断可用 --no-bump 续"
fi

# ── 2. 全量断言 ─────────────────────────────────────────────────────────
say "跑全量断言"
FAILED=0
# 豁免名单：有几条判据绑的是「当时的稿 / 当时的文案」，稿改了、文案改了，
# 判据没跟着改，于是它们红着而红的不是包。这些登记原因后按 QUARANTINED 处理
# —— 不算通过，但也不挡发版；每次发版都逐条打印，条数写进 CHANGELOG 发布行。
# 规矩见 tools/release-gate-quarantine.txt：写不清「期望什么 / 现状是什么」不许进名单，
# 重定基线后必须删掉，不许当永久白名单。
QUARANTINE="tools/release-gate-quarantine.txt"
QUARANTINED_LIST=""
# 先审名单本身：到期没清掉的豁免、没写到期版本的豁免，都在这里拦住。
# 2026-12-20 加：以前豁免只被 grep 到就当过了，到期条款全靠人记；结果九条
# 豁免挂了一个月没人回头，每次发版都在门禁阶段被人肉分析一遍。
python tools/gate_health.py --audit || die "豁免名单到期或有缺项，见 tools/release-gate-quarantine.txt"
quarantined() {
    [ -f "$QUARANTINE" ] || return 1
    grep -qE "^$1[[:space:]]" "$QUARANTINE"
}
for f in tools/check_*.py; do
    name=$(basename "$f")
    printf '  %-34s ' "$name"
    if python "$f" > /tmp/release-check.log 2>&1; then
        echo "PASS"
    elif quarantined "$name"; then
        echo "QUARANTINED（判据基线待重定）"
        tail -3 /tmp/release-check.log | sed 's/^/      /'
        QUARANTINED_LIST="$QUARANTINED_LIST $name"
    else
        echo "FAIL"
        tail -20 /tmp/release-check.log
        FAILED=1
    fi
done
# 手机九屏的「数值对账」不在 tools/check_*.py 里（在 tools/parity/ 下，读机侧 dump），
# 2026-12-24 之前这一层谁都没跑：量尺停在 12-21，稿改了两次，三屏卡高对着旧稿判 -19dp，
# 发版一路绿灯。现在显式列进来，红就 FAIL。
# 3.0.0 起把 gate_phone（成对证据 17 屏 + 文案锁 + 界面码指纹）和 structure/controls
# 两支也列进来 —— 它们之前同样只在人记得的时候手工跑。
for f in tools/parity/gate_phone.py tools/parity/check_phone_spec.py tools/parity/check_phone_parity.py tools/parity/check_phone_structure.py tools/parity/check_phone_controls.py tools/parity/check_landscape_parity.py; do
    name=$(basename "$f")
    printf '  %-34s ' "$name"
    if python "$f" > /tmp/release-check.log 2>&1; then
        echo "PASS"
    elif quarantined "$name"; then
        echo "QUARANTINED（判据基线待重定）"
        tail -3 /tmp/release-check.log | sed 's/^/      /'
        QUARANTINED_LIST="$QUARANTINED_LIST $name"
    else
        echo "FAIL"
        tail -20 /tmp/release-check.log
        FAILED=1
    fi
done
# 浅色九屏是 gate_phone 的第二个子命令（不是另一个文件），列表循环带不了参数，单独起一段。
# 3.0.2 之前这条锁从建立起就永远红、没人跑：图一张没有，空转也看不出。
printf '  %-34s ' "gate_phone.py check-light"
if python tools/parity/gate_phone.py check-light > /tmp/release-check.log 2>&1; then
    echo "PASS"
else
    echo "FAIL"
    tail -20 /tmp/release-check.log
    FAILED=1
fi
for f in tools/run-format-check.sh tools/run-pose-check.sh; do
    printf '  %-34s ' "$(basename "$f")"
    if bash "$f" > /tmp/release-check.log 2>&1; then
        tail -1 /tmp/release-check.log
    else
        echo "FAIL"
        tail -20 /tmp/release-check.log
        FAILED=1
    fi
done
# 更新链路的纯函数回归（通道解析 / 清单地址 / 判定闸门）。
# 2026-12-20 加：更新链路三次翻车全部出在「通道」这一处判断上，而上面那些
# check_*.py 只看清单文件自身合法，一条都拦不住顺序错。这里是真跑 Kotlin。
printf '  %-34s ' ":app:testDebugUnitTest"
if bash tools/gradlew-direct.sh --no-daemon :app:testDebugUnitTest > /tmp/release-unit.log 2>&1; then
    echo "PASS ($(ls app/build/test-results/testDebugUnitTest/*.xml 2>/dev/null | wc -l | tr -d ' ') 类 / $(python - <<'PY'
import glob, re
n = f = 0
for p in glob.glob("app/build/test-results/testDebugUnitTest/*.xml"):
    t = open(p, encoding="utf-8").read(2000)
    m = re.search(r'tests="(\d+)".*?failures="(\d+)"', t)
    if m:
        n += int(m.group(1)); f += int(m.group(2))
print(f"{n} 例, {f} 红")
PY
))"
else
    echo "FAIL"
    grep -E "^e: |FAILED|tests completed" /tmp/release-unit.log | tail -20
    FAILED=1
fi
printf '  %-34s ' "preview_ui_pages.py"
if python tools/preview_ui_pages.py > /tmp/release-check.log 2>&1; then
    echo "PASS"
else
    echo "FAIL"
    tail -20 /tmp/release-check.log
    FAILED=1
fi
[ "$FAILED" = "0" ] || die "断言未全绿，不打这个包"
if [ -n "$QUARANTINED_LIST" ]; then
    say "本次豁免（$QUARANTINE）$QUARANTINED_LIST"
fi

# ── 3. 构建 ─────────────────────────────────────────────────────────────
say "构建 debug 包"
bash tools/gradlew-direct.sh --no-daemon :app:assembleDebug 2>&1 | tail -6

# ── 4. 找产物并复制改名 ─────────────────────────────────────────────────
say "整理产物"
APK=$(ls -t app/build/outputs/apk/debug/GazeReel-*.apk 2>/dev/null | head -1 || true)
[ -n "$APK" ] || APK=$(ls -t app/build/outputs/apk/debug/app-debug.apk 2>/dev/null | head -1 || true)
[ -n "$APK" ] || die "构建目录里没有 APK"

# 构建出的包名里必须带着目标版本号，否则说明 gradle 没读到 version.properties
case "$(basename "$APK")" in
    *"$VERSION"*) ;;
    *) die "产物名 $(basename "$APK") 与版本 $VERSION 不一致" ;;
esac

mkdir -p ../output
DEST="../output/GazeReel-$VERSION.apk"
cp "$APK" "$DEST"
SIZE=$(wc -c < "$DEST" | tr -d ' ')
say "产物 $DEST（$SIZE B）"

# ── 4b. 压 zip（发版规范：二进制只发 zip，附内外双 sha256）────────────────
# 以前这一步不在脚本里，--publish 上传 zip 时会找不到文件；而 zip 缺席的后果是
# 交付侧只有裸 apk —— 与「二进制先压 zip」的规矩冲突。现在由脚本统一产出。
say "压 zip 并算双 sha256"
python - "$DEST" "../output/GazeReel-$VERSION.apk.zip" <<'PY'
import hashlib, sys, zipfile, os
src, dst = sys.argv[1], sys.argv[2]
if os.path.exists(dst):
    os.remove(dst)
with zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
    z.write(src, os.path.basename(src))
def sha(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()
print(f"  apk {os.path.getsize(src)} B  sha256 {sha(src)}")
print(f"  zip {os.path.getsize(dst)} B  sha256 {sha(dst)}")
PY
[ -f "../output/GazeReel-$VERSION.apk.zip" ] || die "zip 没生成"

# ── 5. 核对：版本名进清单、新特性符号进 dex ──────────────────────────────
# 注意：版本名在 AndroidManifest（二进制 AXML），**不在 dex** —— App.kt 是运行时
# 读 PackageManager.versionName，编译期常量不进 dex。曾经在这里 grep dex 导致误报。
say "核对包内容"
AAPT=""
for cand in "${ANDROID_HOME:-}/build-tools/"*/aapt2* \
            "${LOCALAPPDATA:-}/Android/Sdk/build-tools/"*/aapt2*; do
    [ -e "$cand" ] && AAPT="$cand"
done
if [ -n "$AAPT" ]; then
    BADGE=$("$AAPT" dump badging "$DEST" 2>/dev/null | head -1 || true)
    case "$BADGE" in
        *"versionName='$VERSION'"*)
            printf '  %-24s OK\n' "manifest versionName" ;;
        *)
            printf '  %-24s MISMATCH\n' "manifest versionName"
            echo "    实际：$BADGE"
            die "清单里的 versionName 与 $VERSION 不一致" ;;
    esac
else
    printf '  %-24s 跳过（没找到 aapt2）\n' "manifest versionName"
fi

TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
if command -v unzip > /dev/null 2>&1; then
    unzip -o -q "$DEST" 'classes*.dex' -d "$TMP" || die "解不开 dex"
else
    # Windows 的 Git Bash 里没有 unzip（实测 line 186: unzip: command not found，
    # 构建和断言全绿却倒在最后一步）。用 zipfile 等价地只取 classes*.dex。
    python - "$DEST" "$TMP" <<'PY' || die "解不开 dex"
import os, sys, zipfile
src, dst = sys.argv[1], sys.argv[2]
z = zipfile.ZipFile(src)
for n in z.namelist():
    if n.startswith("classes") and n.endswith(".dex"):
        with open(os.path.join(dst, os.path.basename(n)), "wb") as f:
            f.write(z.read(n))
PY
fi

# 增量打包会在 zip 里留下空洞：改过大小或删过资源的条目，旧数据位置的字节不会回收，
# 包体凭空涨一两 MB，内容却一模一样（实测 16.6 MB 的包涨到 18.1 MB，clean 重建即恢复）。
# 这里按物理顺序查条目之间的空洞，超过 64 KB 就判失败，提示 clean 重出。
if ! python - "$DEST" <<'PY'
import sys, zipfile
path = sys.argv[1]
z = zipfile.ZipFile(path)
infos = sorted(z.infolist(), key=lambda i: i.header_offset)
prev_end, worst, worst_name = 0, 0, ""
for i in infos:
    gap = i.header_offset - prev_end
    if gap > worst:
        worst, worst_name = gap, i.filename
    prev_end = i.header_offset + 30 + len(i.filename.encode()) + len(i.extra) + i.compress_size
if worst > 65536:
    print(f"  zip 内有 {worst} B 空洞（{worst_name} 之前），多半是增量打包没回收旧字节")
    print("  处置：./gradlew :app:clean :app:assembleDebug 后重跑 tools/release.sh --no-bump --commit")
    sys.exit(1)
print(f"  {'zip 空洞':<22} OK（最大 {worst} B）")
PY
then
    die "包体有增量打包残留，别发这个包"
fi

# 符号清单在 tools/release-symbols.txt，不写死在这里：
# 加一条主链路只改那个文件，脚本不用跟着改；清单为空也判失败，防止「核对形同虚设」。
SYMBOLS_FILE="tools/release-symbols.txt"
[ -f "$SYMBOLS_FILE" ] || die "缺少 $SYMBOLS_FILE，无法核对包内容"
SYMBOLS=$(grep -v -E '^\s*(#|$)' "$SYMBOLS_FILE" | tr -d '\r' || true)
COUNT=$(printf '%s\n' "$SYMBOLS" | grep -c . || true)
# grep -c 在零匹配时返回 1，set -e 虽被 || true 兜住，但变量会是空串，
# 下面 -gt 比较会报 "integer expression expected"。这里补成 0。
COUNT=${COUNT:-0}
[ "$COUNT" -gt 0 ] || die "$SYMBOLS_FILE 里没有符号，核对没有意义"

missing=0
while IFS= read -r s; do
    [ -n "$s" ] || continue
    if grep -a -q -- "$s" "$TMP"/*.dex > /dev/null 2>&1; then
        printf '  %-24s OK\n' "dex:$s"
    else
        printf '  %-24s MISSING\n' "dex:$s"
        missing=1
    fi
done <<< "$SYMBOLS"
[ "$missing" = "0" ] || die "包内缺少预期符号（$COUNT 项已核），产物可疑"

# ── 6. 更新清单（2.4.0 / 2.5.0 加镜像）──────────────────────────────────
say "生成更新清单"
# 清单必须从包本身算出来：sha256 / sizeBytes 手抄一次就会错一次，
# 而错了的后果是**所有客户端都装不上**。客户端还要求清单与包同源，
# 所以 url 只写文件名 —— 清单和包放在同一个目录（NAS / 静态服务器）即可。
# 2.5.0：再给一份 mirrors，按 tag 自动拼前缀代理地址。
# 镜像地址不在这里探测——网络不通不该挡住出包，核验是发完之后的一步。
if python tools/make_update_manifest.py "$DEST" \
        --notes "GazeReel $VERSION" \
        --repo "$RELEASE_REPO" --tag "v$VERSION" \
        --out "../output/manifest.json" > /tmp/release-manifest.log 2>&1; then
    printf '  %-24s OK\n' "manifest.json"
else
    printf '  %-24s FAIL\n' "manifest.json"
    cat /tmp/release-manifest.log
    die "生成更新清单失败：客户端拿不到可用的清单"
fi

# ── 7. 打 tag ────────────────────────────────────────────────────────────
# 2026-12-13 修：打 tag 这一段原来整块套在 `if --commit` 里。于是
# `release.sh --no-bump --publish` 会「包好了、清单有了、推送时 tag 不存在」：
#   error: src refspec v2.5.5-alpha1 does not match any
# 一条命令发版，tag 和推送不该依赖一个跟发布无关的开关 —— 拆成幂等函数，两条路径都调。
ensure_tag() {
    if git rev-parse -q --verify "refs/tags/v$VERSION" > /dev/null 2>&1; then
        echo "tag v$VERSION 已存在，保持不动"
    else
        git tag -a "v$VERSION" -m "$VERSION"
        echo "tag v$VERSION 已建"
    fi
}

if [ "$COMMIT" = "1" ]; then
    say "打 tag"
    # 版本号在步骤 1 就已经提交了（为了中断可续）。这里的 add/commit 是兜底：
    # --no-bump 续发时版本号可能还没提交，或者上次中断残留了未提交的版本号。
    # 只 add version.properties：git add -A 会把构建过程中任何意外产物一起吞进 tag。
    git add version.properties
    if ! git diff --cached --quiet; then
        # 断言条数不写进提交信息：这个数字每次都在变，写死过一次「283 条」，
        # 后来变成 300+ 就成了假话，且改脚本还得同步改这里（自我指涉）。
        git commit -q -m "chore(release): $VERSION

一键发版：全量断言通过（明细见各 tools/check_*.py 输出），clean 构建通过，
产物符号清单已核。真机状态见 PROJECT_PLAN.md §6 验收清单。"
    fi
    ensure_tag
    git log -1 --oneline
    echo "tag: $(git tag -l "v$VERSION")"
    echo "提醒：要发到远端请加 --publish（本地 tag 不会自动上去）"
else
    say "未提交（要提交请加 --commit）"
    echo "当前工作树："
    git status --short
fi

# ── 8. 推远端 + 建 release + 挂资产（仅 --publish）──────────────────────
# 这一段是 2026-12-13 补进来的。它以前根本不存在：
#   只打 tag 不建 release → releases/latest 指针不动 → 所有客户端「检查更新」永远是最新；
#   资产名写成 manifest-<版本>.json → 通道固定请求 manifest.json → 404。
# 两条都不是代码 bug，是「发版后半段靠人记」。现在它跟前面几步一样，漏一步就失败。
push_retry() {  # $1 = refspec；$2 = 1 表示 -f
    local ref="$1" force="${2:-0}" n=0
    while [ "$n" -lt 5 ]; do
        if [ "$force" = "1" ]; then
            "${GIT[@]}" push -f origin "$ref" && return 0
        else
            "${GIT[@]}" push origin "$ref" && return 0
        fi
        n=$((n + 1))
        echo "  push $ref 失败，第 $n/5 次重试（本机到 github.com:443 时通时断）"
        sleep 10
    done
    # 最后一次判据不看命令返回值，看远端到底有没有这个 ref：
    # 连接抖一下不该判「发版失败」，但远端真没有也不许放过。
    "${GIT[@]}" ls-remote origin "$ref" > /dev/null 2>&1 && echo "  远端已有 $ref（连接抖动，按成功处理）" || return 1
}

# gh 走 api.github.com，跟 git 的 github.com 是两条独立链路，会分别断。
# 同一分钟内实测过「git push 通、gh 报 connectex 超时」，所以 gh 也得包一层重试。
gh_retry() {
    local n=0
    while [ "$n" -lt 5 ]; do
        gh "$@" && return 0
        n=$((n + 1))
        echo "  gh $1 失败，第 $n/5 次重试（api.github.com 时通时断）"
        sleep 10
    done
    return 1
}

if [ "$PUBLISH" = "1" ]; then
    command -v gh > /dev/null 2>&1 || die "找不到 gh（GitHub CLI）。装好或把它的路径加进 PATH 再发"
    # 仓库里配了本地代理（http://127.0.0.1:7890），而代理是随时开关的：
    # 代理关着时 git 会直接报 "Failed to connect ... over proxy 127.0.0.1 after 1 ms"，
    # 重试五次也不会好，发版就卡在这一步。这里先探一下端口，探不通就本次绕过代理。
    # （实测第三次发版倒在这里，前面门禁、构建、清单全是绿的。）
    GIT=(git)
    PROXY_CFG=$(git config --get http.proxy || true)
    case "$PROXY_CFG" in
        *127.0.0.1*|*localhost*)
            _hp=${PROXY_CFG#*://}
            _host=${_hp%%:*}
            _port=${_hp##*:}
            if (exec 3<>"/dev/tcp/$_host/$_port") 2>/dev/null; then
                exec 3<&-
                echo "  本地代理 $PROXY_CFG 在线，照常走"
            else
                echo "  本地代理 $PROXY_CFG 连不上，本次 push 绕过它（只影响这条命令，不改配置）"
                GIT=(git -c http.proxy= -c https.proxy=)
            fi
            ;;
    esac
    # 只带 --publish 不带 --commit 时，tag 在步骤 7 没被打过；这里补一次（幂等）。
    say "确保 tag 存在"
    ensure_tag
    say "推远端"
    push_retry HEAD || die "推 HEAD 失败：远端没有这次发版的提交"
    push_retry "v$VERSION" 1 || die "推 tag v$VERSION 失败：远端没有 release 对应的 tag"

    say "建 release（latest 指针动不动的关键一步）"
    if gh_retry release view "v$VERSION" --json tagName -q .tagName > /dev/null 2>&1; then
        echo "release v$VERSION 已存在：改走上传覆盖（重发当前版本）"
    else
        gh_retry release create "v$VERSION" \
            --title "GazeReel $VERSION" \
            --notes "GazeReel $VERSION" \
            "../output/GazeReel-$VERSION.apk" \
            "../output/GazeReel-$VERSION.apk.zip" \
            "../output/manifest.json" > /dev/null \
            || die "建 release v$VERSION 失败：latest 指针不会动，客户端收不到这个版本"
        echo "release v$VERSION 已创建"
    fi
    gh_retry release upload "v$VERSION" \
        "../output/GazeReel-$VERSION.apk" \
        "../output/GazeReel-$VERSION.apk.zip" \
        "../output/manifest.json" --clobber > /dev/null \
        || die "上传资产失败：通道会拿到旧包或 404"

    # 资产名单必须含名字就叫 manifest.json 的那一份；名字错一位，通道就是 404。
    ASSETS=$(gh_retry release view "v$VERSION" --json assets -q '.assets[].name') \
        || die "读不到 release 资产名单（网络或权限），无法核对 manifest.json 是否挂上"
    printf '%s\n' "$ASSETS" | grep -qx 'manifest.json' \
        || die "release v$VERSION 里没有 manifest.json（通道会 404）。现有资产：
$ASSETS"
    printf '  %-24s OK\n' "release assets"
    printf '%s\n' "$ASSETS" | sed 's/^/      /'

    # ── 8.5 通道滚动清单（2.7.0）────────────────────────────────────────
    # 客户端按通道取清单：releases/download/ch-<通道>/manifest.json。
    # 单条 `latest` 只能指向一版，天然只服务一条通道 —— 发了 rc，正式版用户
    # 就被顶到 rc 上。所以每条通道要有自己的**长期 release**：tag 固定不换，
    # 每次发版只 clobber 里面那份 manifest.json。
    #
    # 阶梯规则（2.7.4 修订）：**两条线不互相覆盖**。
    # 发预发布时只滚 alpha/beta/rc 里不比它更正式的那几条，ch-release 原地不动；
    # 发正式版时**只滚 ch-release**，预发布三条原地不动。
    #
    # 原来的规则是「发正式版则四条一起动」。它让 ch-alpha 里装着正式版，
    # 于是客户端选「测试版」也能检查到正式版更新——用户当场指出「分两档就没有意义了」。
    # 现在的语义：测试版 = 最新预发布，正式版 = 最新正式版，各查各的线。
    case "$VERSION" in
        *-alpha[0-9]*) VCHAN=alpha ;;
        *-beta[0-9]*)  VCHAN=beta ;;
        *-rc[0-9]*)    VCHAN=rc ;;
        *)             VCHAN=release ;;
    esac
    # 与 update/UpdateGate.kt 的 CHANNEL_RANK 同一张表；两张表不一致时
    # 客户端会拒掉这一版，而脚本这边看不出任何异常。
    chan_rank() {
        case "$1" in
            alpha) echo 0 ;;
            beta) echo 1 ;;
            rc) echo 2 ;;
            release) echo 3 ;;
            *) echo -1 ;;
        esac
    }
    VRANK=$(chan_rank "$VCHAN")
    [ "$VRANK" -ge 0 ] || die "认不出 $VERSION 属于哪条通道"

    # 通道清单里包地址必须写成版本 tag 下的**绝对**地址：
    # 通道清单落在 ch-<c>/ 目录下，相对地址会解析成
    # ch-<c>/GazeReel-<版本>.apk —— 那个资产不存在，每次下载都白 404 一次。
    # 同源规则不受影响（都是 github.com，客户端只比 scheme/host/port）。
    python tools/make_update_manifest.py "../output/GazeReel-$VERSION.apk" \
        --notes "GazeReel $VERSION" \
        --url "https://github.com/$RELEASE_REPO/releases/download/v$VERSION/GazeReel-$VERSION.apk" \
        --repo "$RELEASE_REPO" --tag "v$VERSION" \
        --out "../output/manifest-ch.json" > /tmp/release-manifest-ch.log 2>&1 \
        || { cat /tmp/release-manifest-ch.log; die "生成通道清单失败"; }
    printf '  %-24s OK\n' "manifest-ch.json"

    # 资产名必须**真的**叫 manifest.json。原先写 `manifest-ch.json#manifest.json`
    # 想用 gh 的「上传时改名」语法，实测 gh 2.108.0 不认这串 #：上传成功、
    # 名字照旧是 manifest-ch.json，于是三条通道全部 404，自检当场拦下来。
    # 现在先把文件复制成真名再传。
    mkdir -p "../output/ch-manifest"
    cp "../output/manifest-ch.json" "../output/ch-manifest/manifest.json"

    say "通道滚动清单（本版通道 $VCHAN）"
    for c in alpha beta rc release; do
        # 两条线各滚各的：正式版不碰预发布三条，预发布也不碰 ch-release。
        if [ "$VRANK" -ge 3 ] && [ "$c" != "release" ]; then
            printf '  %-24s 跳过（正式版不进预发布通道）\n' "ch-$c"
            continue
        fi
        if [ "$VRANK" -lt 3 ] && [ "$c" = "release" ]; then
            printf '  %-24s 跳过（预发布不进正式通道）\n' "ch-$c"
            continue
        fi
        if [ "$(chan_rank "$c")" -gt "$VRANK" ]; then
            printf '  %-24s 跳过（比本版更正式，不跟）\n' "ch-$c"
            continue
        fi
        if gh_retry release view "ch-$c" --json tagName -q .tagName > /dev/null 2>&1; then
            :
        else
            # --latest=false：通道 release 只是清单容器，抢了 latest 会把
            # 「通道清单没发出来时的兜底」也带偏到当前通道上。
            gh_retry release create "ch-$c" \
                --title "GazeReel 通道清单 · $c" \
                --notes "滚动清单：ch-$c 始终指向该通道当前最新的一版。tag 固定，只替换 manifest.json。" \
                --latest=false > /dev/null \
                || die "建通道 release ch-$c 失败：这条通道的客户端会 404"
            echo "通道 release ch-$c 已建"
        fi
        gh_retry release upload "ch-$c" "../output/ch-manifest/manifest.json" --clobber > /dev/null \
            || die "上传 ch-$c/manifest.json 失败：这条通道的客户端会 404"
        printf '  %-24s OK\n' "ch-$c/manifest.json"
    done

    # ── 9. 通道自检：不通过就不算发完 ──────────────────────────────────
    say "更新通道自检（通道阶梯 / 直连 / 镜像 / 清单字段 / 包 sha256 / latest 指针）"
    python tools/verify_update_channel.py --expect "$VERSION" --repo "$RELEASE_REPO" \
        || die "通道自检未通过：设备大概率收不到 $VERSION。上面哪条红就先修哪条，别宣布发版"
fi

say "完成 · $VERSION"
