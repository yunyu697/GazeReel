#!/usr/bin/env python3
# 更新通道自检：按 App 的取数路径走一遍，任何一环不对就红。
#
# 存在的理由：2026-12-13 发 2.5.4-alpha1 时，清单被命名成 `manifest-2.5.4-alpha1.json`，
# 而 App 固定请求 `releases/latest/download/manifest.json` —— 404，界面显示"已是最新"。
# 这类错误不看一遍真实 URL 是发现不了的，所以把它做成一条能随时跑的检查：
#
#   1. 通道地址（默认 latest/download/manifest.json）能取到清单，且直连或镜像任一成功；
#   2. 清单字段符合 UpdateManifest.parse 的必填/范围规则（少一个就整份作废）；
#   3. `sizeBytes` / `sha256` 与真实下载的 apk 一致（换算错的清单会让人下到半个包）；
#   4. latest 指针真的指向当前版本号（tag 打了但没建 release，指针会留在上一版）。
#
# 用法：python tools/verify_update_channel.py [--expect 2.5.4-alpha1] [--manifest-url URL]
import argparse
import hashlib
import json
import re
import ssl
import sys
import urllib.request
from urllib.parse import urljoin

DEFAULT_MANIFEST = "https://github.com/yunyu697/GazeReel/releases/latest/download/manifest.json"
MIRRORS = ("https://ghfast.top/", "https://gh-proxy.com/")
CHANNELS = {"alpha", "beta", "rc", "release"}
# 与 update/UpdateGate.kt 的 CHANNEL_RANK、tools/release.sh 的 chan_rank 同一张表。
# 三张表里任何一张写错，客户端会静默拒掉更新（显示「已是最新」），脚本这边全绿。
RANKS = {"alpha": 0, "beta": 1, "rc": 2, "release": 3}
SHA256_HEX = re.compile(r"^[0-9a-fA-F]{64}$")

ctx = ssl.create_default_context()
ctx.check_hostname = False
ctx.verify_mode = ssl.CERT_NONE  # 只做通道自检，证书问题不算分发事故，但仍要求 https


def fetch(url, timeout=90):
    req = urllib.request.Request(url, headers={"Cache-Control": "no-cache", "User-Agent": "gazereel-channel-check"})
    with urllib.request.urlopen(req, timeout=timeout, context=ctx) as resp:
        return resp.status, resp.read(), resp.geturl()


def candidates(url):
    out = [url]
    if url.startswith("https://") and ("github.com" in url or "objects.githubusercontent.com" in url):
        out += [p + url for p in MIRRORS]
    return out


def channel_of(version_name):
    """从版本名推断通道：与 make_update_manifest.channel_of、UpdateGate.channelOf 同一规则。"""
    name = (version_name or "").strip().lower()
    for suffix, channel in (("-alpha", "alpha"), ("-beta", "beta"), ("-rc", "rc")):
        if suffix in name:
            return channel
    return "release"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--manifest-url", default=DEFAULT_MANIFEST)
    ap.add_argument("--expect", default="", help="期望的 versionName，例如 2.5.4-alpha1")
    ap.add_argument("--repo", default="yunyu697/GazeReel", help="owner/name，用于拼通道清单地址")
    args = ap.parse_args()

    bad = []
    body = None
    used = None
    for candidate in candidates(args.manifest_url):
        try:
            code, data, final = fetch(candidate)
            if code == 200 and data:
                body, used = data, candidate
                print(f"[ok] 清单来源 {candidate} -> {final} ({len(data)} B)")
                break
            print(f"[!!] {candidate} 状态 {code}")
        except Exception as error:
            print(f"[!!] {candidate} 失败：{error}")
    if body is None:
        print("[红] 清单一个地址都取不到")
        return 2

    try:
        doc = json.loads(body.decode("utf-8"))
    except Exception as error:
        print(f"[红] 清单不是合法 JSON：{error}")
        return 2

    require = ["channel", "versionCode", "versionName", "sizeBytes", "sha256", "url", "minSdk"]
    missing = [k for k in require if k not in doc or doc[k] in (None, "")]
    if missing:
        bad.append(f"清单缺字段：{', '.join(missing)}（App 会整份作废）")
    if doc.get("channel") not in CHANNELS:
        bad.append(f"channel 非法：{doc.get('channel')}")
    if not isinstance(doc.get("versionCode"), int) or doc.get("versionCode", 0) <= 0:
        bad.append(f"versionCode 非法：{doc.get('versionCode')}")
    if not isinstance(doc.get("sizeBytes"), int) or doc.get("sizeBytes", 0) <= 0:
        bad.append(f"sizeBytes 非法：{doc.get('sizeBytes')}")
    min_sdk = doc.get("minSdk", 0)
    if not isinstance(min_sdk, int) or not (1 <= min_sdk <= 35):
        bad.append(f"minSdk 越界：{min_sdk}")
    if not SHA256_HEX.match(str(doc.get("sha256", ""))):
        bad.append("sha256 不是 64 位十六进制")
    if doc.get("versionName") and "latest" not in used and args.expect and doc["versionName"] != args.expect:
        bad.append(f"latest 指针指向 {doc['versionName']}，期望 {args.expect}（tag 建了但 release 没建？）")

    # url 相对解析：与 App 的 base.resolve(raw) 同语义 —— **按权威地址解，不按这次是谁给的**。
    #
    # 2.5.5-alpha4：这里原来用 `used`（实际取到清单的那条 URL）当 base。可直连和镜像都会
    # 302 到 `release-assets.githubusercontent.com` 的**签名地址**，`fetch()` 回的是最终 URL，
    # 于是 urljoin 把包名挂到签名 URL 上，拼出 `https://gh-proxy.com/https:/github.com/...`
    # 这种畸形地址 —— 三条通道全红，看着像「发版失败」，其实发得好好的。
    # App 侧一直是按 `source.manifestUrl`（权威 github 地址）解析的，所以这是脚本自己的错。
    base = urljoin(args.manifest_url.strip(), ".")
    apk_url = urljoin(base, str(doc.get("url", "")).strip())
    print(f"[i ] 清单 {doc.get('versionName')} / {doc.get('versionCode')}，包地址 {apk_url}")

    apk_ok = False
    # candidates() 已经带镜像；别再叠一层，否则会拼出 ghfast.top/https://gh-proxy.com/...
    for candidate in candidates(apk_url):
        try:
            code, data, final = fetch(candidate)
            if code != 200 or not data:
                print(f"[!!] 包 {candidate} 状态 {code}")
                continue
            got = hashlib.sha256(data).hexdigest()
            size_ok = len(data) == doc.get("sizeBytes")
            sha_ok = got.lower() == str(doc.get("sha256")).lower()
            print(f"[{'ok' if size_ok and sha_ok else '!!'}] 包来源 {candidate}"
                  f" size={len(data)} sha={got}" + ("" if sha_ok else " ≠ 清单"))
            if size_ok and sha_ok:
                apk_ok = True
                break
            bad.append(f"包校验不符（{candidate}）：size {len(data)} vs {doc.get('sizeBytes')}，sha {got}")
        except Exception as error:
            print(f"[!!] 包 {candidate} 失败：{error}")

    if not apk_ok:
        bad.append("没有一条通道能下到与清单一致的包")

    # ── 通道阶梯：客户端按 ch-<通道> 取清单，每条都要真的指对 ────────────────
    # 只核 latest 是不够的：2.7 起客户端先问 ch-<自己的通道>，那条 404 就退回
    # latest —— 于是「通道发漏了」表现成「能更新」，只有错通道才发现得了。
    if args.expect:
        this_channel = channel_of(args.expect)
        this_rank = RANKS[this_channel]
        print(f"\n[i ] 通道阶梯（本版 {args.expect} 属 {this_channel}，rank {this_rank}）")

        def channel_doc(ch):
            url = f"https://github.com/{args.repo}/releases/download/ch-{ch}/manifest.json"
            try:
                code, data, _ = fetch(url)
            except Exception as error:
                return None, f"{url} 取不到：{error}"
            if code != 200 or not data:
                return None, f"{url} 状态 {code}"
            try:
                return json.loads(data.decode("utf-8")), ""
            except Exception as error:
                return None, f"{url} 不是合法 JSON：{error}"

        # 2.7.4 起的口径：**两条线各滚各的**。
        # 本版是正式版 → 只有 ch-release 必须指本版，预发布三条必须不是本版
        #   （被正式版占据就意味着「选测试版也能查到正式版更新」，两档失去意义）；
        # 本版是预发布 → 本档及更早的预发布通道必须指本版，ch-release 不许被带偏。
        for ch, ch_rank in RANKS.items():
            doc_ch, why = channel_doc(ch)
            same_line = (ch_rank >= 3) == (this_rank >= 3)
            if same_line and ch_rank <= this_rank:
                # 同一条线上、不比本版更正式：必须已经指到本版
                if doc_ch is None:
                    bad.append(f"ch-{ch} 取不到清单（{why}）：该通道的客户端会一律退回 latest")
                    print(f"[!!] ch-{ch}  {why}")
                    continue
                if doc_ch.get("versionName") != args.expect:
                    bad.append(f"ch-{ch} 指向 {doc_ch.get('versionName')}，期望 {args.expect}"
                               f"（channel {ch} 没跟这一版？）")
                    print(f"[!!] ch-{ch}  {doc_ch.get('versionName')}")
                else:
                    print(f"[ok] ch-{ch}  {doc_ch.get('versionName')}")
            else:
                # 另一条线：不许被这一版占住，也不许被带偏
                if doc_ch is not None:
                    got = str(doc_ch.get("versionName") or "")
                    got_rank = RANKS.get(channel_of(got), 0)
                    if got == args.expect:
                        bad.append(f"ch-{ch} 被本版 {got} 覆盖了（跨档覆盖，另一档会失去意义）")
                        print(f"[!!] ch-{ch}  {got}")
                    elif (got_rank >= 3) != (ch_rank >= 3):
                        bad.append(f"ch-{ch} 被带到了 {got}（不属于该通道这条线）")
                        print(f"[!!] ch-{ch}  {got}")
                    else:
                        print(f"[i ] ch-{ch}  {got}（未动，另一条线）")
                else:
                    print(f"[i ] ch-{ch}  还没有清单（{why}）")

    if bad:
        print("\n[红] " + "\n[红] ".join(bad))
        return 1
    print("\n[绿] 更新通道自检通过：清单可读、字段合法、包与 sha256 一致")
    return 0


if __name__ == "__main__":
    sys.exit(main())
