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
    return "release"


def build_manifest(apk: Path, notes: str = "", url: str | None = None):
    """把一个 APK 变成清单 dict。所有数值都现场算，没有任何默认值兜底。"""
    if not apk.is_file():
        raise SystemExit(f"没有这个包：{apk}")
    version_name, version_code = apk_badging(apk)
    digest = hashlib.sha256()
    with apk.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return {
        "channel": channel_of(version_name),
        "versionCode": version_code,
        "versionName": version_name,
        "sizeBytes": apk.stat().st_size,
        "sha256": digest.hexdigest(),
        "url": url or apk.name,
        "minSdk": read_min_sdk(),
        "notes": notes.strip(),
    }


def main():
    parser = argparse.ArgumentParser(description="从 APK 生成 GazeReel 更新清单")
    parser.add_argument("apk", help="APK 路径")
    parser.add_argument("--notes", default="", help="更新说明，一行")
    parser.add_argument("--url", default=None, help="包地址；默认用 APK 文件名（相对清单）")
    parser.add_argument("--out", default=None, help="输出路径；默认与 APK 同目录的 manifest.json")
    args = parser.parse_args()

    apk = Path(args.apk).resolve()
    manifest = build_manifest(apk, args.notes, args.url)
    out = Path(args.out).resolve() if args.out else apk.parent / "manifest.json"
    out.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    print(f"清单  {out}")
    for key in ("channel", "versionName", "versionCode", "sizeBytes", "sha256", "url", "minSdk"):
        print(f"  {key:<12} {manifest[key]}")


if __name__ == "__main__":
    sys.exit(main())
