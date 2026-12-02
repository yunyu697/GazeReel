#!/usr/bin/env python3
"""2.5.0：发布后逐个镜像回拉核验。

为什么必须真的下完：
镜像代理最常见的坏法不是 404，而是**返回 200 的错误页**（限流页、证书提示页、
"文件不存在"的 HTML）。只看状态码会全绿，客户端装的时候才炸。
所以这里对每个地址完整 GET 一遍，拿 sha256 与 sizeBytes 跟清单比。

为什么不叫 check_*.py：
`release.sh` 会把所有 `tools/check_*.py` 当成离线断言在**构建之前**跑一遍，
而这个脚本必然要求「包已经上传到 GitHub」。名字混在一起，每次发版都会在
「上一版镜像」上翻车——挡住的是出包，核的却是旧东西。它是发布后的独立一步。

判据：
- 权威地址（github releases）必须通过，否则整次发布算失败；
- 至少 MIN_MIRRORS 个镜像通过，否则「多镜像」只是纸面上的；
- 任何一个地址返回的字节数/摘要不一致，都记为失败（不区分“它只是慢”）。

用法（发布之后）：
    python tools/verify_mirrors.py                 # 用 output/manifest.json + 同名 apk
    python tools/verify_mirrors.py --tag v2.5.0-alpha3
    python tools/verify_mirrors.py --timeout 40 --min-mirrors 2
"""

import argparse
import hashlib
import json
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUTPUT = ROOT.parent / "output"

REPO = "yunyu697/GazeReel"
MIRROR_PREFIXES = (
    "https://ghfast.top/",
    "https://gh-proxy.com/",
)
UA = "GazeReel-mirror-check/2.5.0"


def fetch(url, timeout):
    """下完一个地址，返回 (bytes, sha256)。异常原样抛出，由调用方记成失败。"""
    request = urllib.request.Request(url, headers={"User-Agent": UA})
    digest = hashlib.sha256()
    total = 0
    started = time.monotonic()
    with urllib.request.urlopen(request, timeout=timeout) as response:
        status = response.status
        while True:
            chunk = response.read(256 * 1024)
            if not chunk:
                break
            digest.update(chunk)
            total += len(chunk)
        # 读完了才算数：中途断掉的连接在这里才会暴露。
        if status != 200:
            raise RuntimeError(f"HTTP {status}")
    return total, digest.hexdigest(), time.monotonic() - started


def main():
    parser = argparse.ArgumentParser(description="回拉核验更新清单与各镜像")
    parser.add_argument("--manifest", default=str(OUTPUT / "manifest.json"))
    parser.add_argument("--tag", default=None, help="默认从清单的 versionName 推 v<version>")
    parser.add_argument("--timeout", type=int, default=60)
    parser.add_argument("--min-mirrors", type=int, default=2)
    args = parser.parse_args()

    manifest_path = Path(args.manifest)
    if not manifest_path.is_file():
        raise SystemExit(f"没有清单：{manifest_path}")
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    tag = args.tag or f"v{manifest['versionName']}"
    asset = manifest["url"].split("/")[-1]
    apk_path = manifest_path.parent / asset
    if not apk_path.is_file():
        raise SystemExit(f"清单同目录没有包：{apk_path}")

    manifest_sha = hashlib.sha256(manifest_path.read_bytes()).hexdigest()
    canonical_manifest = f"https://github.com/{REPO}/releases/download/{tag}/manifest.json"
    canonical_apk = f"https://github.com/{REPO}/releases/download/{tag}/{asset}"

    manifest_urls = [canonical_manifest] + [p + canonical_manifest for p in MIRROR_PREFIXES]
    # 包体镜像：清单里写了就用清单的，没写（或只写了子集）就按前缀补全。
    # 「清单里没写」本身就是缺陷，但那是 check_update_channel.py 管的事；
    # 这里要回答的是「这几个地址现在能不能真的下到正确的字节」。
    apk_urls = [canonical_apk] + [p + canonical_apk for p in MIRROR_PREFIXES]
    for extra in manifest.get("mirrors", []):
        if extra not in apk_urls:
            apk_urls.append(extra)

    rows = []
    failures = 0
    mirror_ok = 0

    print(f"清单 {manifest_path.name} · {manifest['versionName']} · {manifest['sizeBytes']}B")
    print(f"tag  {tag}\n")

    for url in manifest_urls:
        try:
            size, sha, seconds = fetch(url, args.timeout)
            ok = sha == manifest_sha
            rows.append((ok, "清单", url, f"{size}B {seconds:.1f}s", "" if ok else "内容与本地清单不一致"))
        except (urllib.error.URLError, RuntimeError, OSError) as error:
            rows.append((False, "清单", url, "-", str(error)[:60]))

    for url in apk_urls:
        try:
            size, sha, seconds = fetch(url, args.timeout)
            ok = size == manifest["sizeBytes"] and sha == manifest["sha256"].lower()
            detail = "" if ok else f"size/sha 不符（{size}B）"
            rows.append((ok, "包体", url, f"{size}B {seconds:.1f}s", detail))
            if ok and url != canonical_apk:
                mirror_ok += 1
        except (urllib.error.URLError, RuntimeError, OSError) as error:
            rows.append((False, "包体", url, "-", str(error)[:60]))

    for ok, kind, url, metrics, detail in rows:
        print(f"  {'OK  ' if ok else 'FAIL'} {kind}  {metrics:<16} {url}")
        if detail:
            print(f"        └ {detail}")

    failures = sum(1 for ok, *_ in rows if not ok)
    canonical_ok = all(ok for ok, kind, url, *_ in rows if url.startswith("https://github.com/"))

    print()
    if not canonical_ok:
        print("失败：权威地址不可用，客户端内置源会整个失效")
        return 1
    if mirror_ok < args.min_mirrors:
        print(f"失败：可用镜像 {mirror_ok} 个，少于要求的 {args.min_mirrors} 个")
        return 1
    if failures:
        print(f"通过（权威 + {mirror_ok} 个镜像可用）。另有 {failures} 个地址失败，见上——"
              f"失败地址不影响发布，但要从清单里删掉，否则客户端每次都要白等一次超时。")
        return 0
    print(f"全部通过：权威地址 + {mirror_ok} 个镜像，字节数与摘要一致")
    return 0


if __name__ == "__main__":
    sys.exit(main())
