#!/usr/bin/env python3
"""2.4.0：从 APK 生成更新清单（manifest.json）。

为什么清单必须由脚本生成：
`sha256` 与 `sizeBytes` 只要手抄一次就会错一次，而错了的后果是**所有人都装不上**。
所以这里不信任任何人工填写，直接把 APK 当唯一事实来源，现场算大小与摘要，
版本号也一律从 APK 的 AXML 里读（不是从 version.properties 抄），
两者不一致时清单就和包对不上——那是 check_update_channel.py 会挡的事。

用法：
    python tools/make_update_manifest.py ../output/GazeReel-2.4.0-alpha1.apk
    python tools/make_update_manifest.py <apk> --notes "视频链路只剩普通纹理"
    python tools/make_update_manifest.py <apk> --out D:/share/GazeReel/manifest.json

清单里的 `url` 写**相对文件名**：清单与包放在同一个目录，客户端按清单地址解析。
绝对地址也支持，但必须与清单同源（update/UpdateManifest.kt 里那条规定）。

2.5.0 起清单多一个可选字段 `mirrors`：同一个包在别的主机上的绝对地址。
给 `--repo` 与 `--tag` 就自动按前缀代理生成，不用手抄——
手抄一次的后果是「某个镜像永远 404，而客户端每次都要白等一次超时」。
"""

import argparse
import hashlib
import json
import os
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
GRADLE = ROOT / "app/build.gradle.kts"

# 与 update/UpdateSource.kt 的 MIRROR_PREFIXES 保持一致，顺序按 2026-12-03 实测延迟排。
MIRROR_PREFIXES = (
    "https://ghfast.top/",
    "https://gh-proxy.com/",
)


def find_aapt2():
    """和 tools/release.sh 同一套探测顺序：ANDROID_HOME → LOCALAPPDATA。"""
    roots = []
    for key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        base = os.environ.get(key)
        if base:
            roots.append(Path(base) / "build-tools")
    local = os.environ.get("LOCALAPPDATA")
    if local:
        roots.append(Path(local) / "Android" / "Sdk" / "build-tools")

    found = []
    for base in roots:
        if not base.is_dir():
            continue
        for version_dir in sorted(base.iterdir(), reverse=True):
            for name in ("aapt2.exe", "aapt2"):
                candidate = version_dir / name
                if candidate.is_file():
                    found.append(candidate)
    return found[0] if found else None


def read_min_sdk():
    text = GRADLE.read_text(encoding="utf-8")
    match = re.search(r"minSdk\s*=\s*(\d+)", text)
    if not match:
        raise SystemExit("读不到 minSdk：app/build.gradle.kts")
    return int(match.group(1))


def apk_badging(apk: Path):
    """返回 (versionName, versionCode)。没有 aapt2 就明确失败，不猜。"""
    aapt2 = find_aapt2()
    if aapt2 is None:
        raise SystemExit("找不到 aapt2：设 ANDROID_HOME 或装 Android SDK build-tools")
    result = subprocess.run(
        [str(aapt2), "dump", "badging", str(apk)],
        capture_output=True, text=True, encoding="utf-8", errors="replace"
    )
    if result.returncode != 0:
        raise SystemExit(f"aapt2 读包失败：{result.stderr.strip()[:200]}")
    header = result.stdout.splitlines()[0] if result.stdout else ""
    name = re.search(r"versionName='([^']*)'", header)
    code = re.search(r"versionCode='([^']*)'", header)
    if not name or not code:
        raise SystemExit(f"包里读不到版本：{header[:200]}")
    return name.group(1), int(code.group(1))


def channel_of(version_name: str) -> str:
    if "-alpha" in version_name:
        return "alpha"
    if "-beta" in version_name:
        return "beta"
    if "-rc" in version_name:
        return "rc"
    return "release"


# 2.6.0-rc3：清单是全网共享的单点，它的 `channel` 会被**每一个存量客户端**校验，
# 而老版本的通道白名单是硬编码的。遇到不认识的通道，客户端不是「忽略这一条」，
# 而是把整份清单判成 bad-json —— 界面上就是一句「清单格式不对」，
# 等于所有老用户一起失去更新能力。
#
# 所以：`rc` 只作为**本机版本名**的通道存在，不进清单。清单只写老客户端见过的值。
CHANNEL_COMPAT = {"alpha", "beta", "rc", "release"}
SAFE_CHANNELS = {"alpha", "beta", "release"}


def warn_channel(channel: str) -> None:
    if channel not in SAFE_CHANNELS:
        print(f"  ⚠ 清单通道 {channel} 不在存量客户端白名单内（2.5.x 与 rc1 只有 "
              f"alpha/beta/release）：它们会把这份清单判成 bad-json，收不到更新。"
              f"要面向全部用户发布，请用 --channel release。", file=sys.stderr)


def build_manifest(apk: Path, notes: str = "", url: str | None = None, mirrors: list[str] | None = None):
    """把一个 APK 变成清单 dict。所有数值都现场算，没有任何默认值兜底。"""
    if not apk.is_file():
        raise SystemExit(f"没有这个包：{apk}")
    version_name, version_code = apk_badging(apk)
    digest = hashlib.sha256()
    with apk.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    manifest = {
        "channel": channel_of(version_name),
        "versionCode": version_code,
        "versionName": version_name,
        "sizeBytes": apk.stat().st_size,
        "sha256": digest.hexdigest(),
        "url": url or apk.name,
        "minSdk": read_min_sdk(),
        "notes": notes.strip(),
    }
    # 空表就不写这个键：客户端把「没有 mirrors」与「mirrors 为空」当同一件事，
    # 但清单里少一个键更好读，也少一条「这个字段到底是不是必填」的疑问。
    if mirrors:
        manifest["mirrors"] = mirrors
    return manifest


def github_mirrors(repo: str, tag: str, asset: str) -> list[str]:
    """按前缀代理规则生成镜像地址。

    只收 https 的主机：客户端的 MIRROR_HOSTS 白名单卡在这里，
    写错一个 host 会让**整份清单作废**（严格解析），所以宁可少列不可列错。
    """
    canonical = f"https://github.com/{repo}/releases/download/{tag}/{asset}"
    return [prefix + canonical for prefix in MIRROR_PREFIXES]


def main():
    parser = argparse.ArgumentParser(description="从 APK 生成 GazeReel 更新清单")
    parser.add_argument("apk", help="APK 路径")
    parser.add_argument("--notes", default="", help="更新说明，一行")
    parser.add_argument("--url", default=None, help="包地址；默认用 APK 文件名（相对清单）")
    parser.add_argument("--repo", default=None, help="owner/name，给了就按发布地址自动生成镜像")
    parser.add_argument("--tag", default=None, help="release tag，如 v2.5.0-alpha3；与 --repo 同用")
    parser.add_argument("--mirror", action="append", default=None, help="额外镜像（绝对 https 地址），可重复")
    parser.add_argument("--out", default=None, help="输出路径；默认与 APK 同目录的 manifest.json")
    parser.add_argument("--channel", default=None,
                        help="覆盖清单里的通道（默认从版本名推断）。清单是全网共享的单点，"
                             "写进去的通道必须是所有存量客户端都认识的值，见 CHANNEL_COMPAT。")
    args = parser.parse_args()

    apk = Path(args.apk).resolve()
    mirrors: list[str] = []
    if args.repo and args.tag:
        mirrors += github_mirrors(args.repo, args.tag, apk.name)
    elif args.repo or args.tag:
        raise SystemExit("--repo 与 --tag 必须同时给：只有一半拼不出发布地址")
    if args.mirror:
        mirrors += [m.strip() for m in args.mirror if m.strip()]

    manifest = build_manifest(apk, args.notes, args.url, mirrors)
    if args.channel:
        if args.channel not in CHANNEL_COMPAT:
            raise SystemExit(f"--channel 只能是 {sorted(CHANNEL_COMPAT)}，收到 {args.channel!r}")
        warn_channel(args.channel)
        manifest["channel"] = args.channel
    else:
        warn_channel(manifest["channel"])

    out = Path(args.out).resolve() if args.out else apk.parent / "manifest.json"
    out.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    print(f"清单  {out}")
    for key in ("channel", "versionName", "versionCode", "sizeBytes", "sha256", "url", "minSdk"):
        print(f"  {key:<12} {manifest[key]}")
    for mirror in manifest.get("mirrors", []):
        print(f"  {'mirror':<12} {mirror}")


if __name__ == "__main__":
    sys.exit(main())
