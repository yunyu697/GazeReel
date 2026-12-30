#!/usr/bin/env python3
"""3.0.4（TODO-19）：海报「有的显示、有的不显示」链路静态门禁 + 内存反证。

判据只钉刚修掉的真实根因，不钉无关排版；每条断言都在 `checks(src)` 里成对给出
变异文本，跑 `--self-test` 时逐条验证「把代码改回旧坏法必须判红」，防止判据写成恒真。
"""
from __future__ import annotations

import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
JAVA = ROOT / "app/src/main/java/com/gazereel/vr"


def load_sources() -> dict[str, str]:
    return {
        "repo": (JAVA / "data/PosterRepository.kt").read_text(encoding="utf-8"),
        "rules": (JAVA / "data/PosterRules.kt").read_text(encoding="utf-8"),
        "idx": (JAVA / "data/MediaIndexer.kt").read_text(encoding="utf-8"),
        "net": (JAVA / "data/NetworkSources.kt").read_text(encoding="utf-8"),
        "ent": (JAVA / "data/db/Entities.kt").read_text(encoding="utf-8"),
        "db": (JAVA / "data/db/AppDatabase.kt").read_text(encoding="utf-8"),
        "setup": (JAVA / "ui/SetupActivity.kt").read_text(encoding="utf-8"),
        "retry": (JAVA / "data/PosterRetryStore.kt").read_text(encoding="utf-8"),
    }


def run_checks(s: dict[str, str]) -> list[tuple[str, bool]]:
    out: list[tuple[str, bool]] = []

    def ck(name: str, cond: bool) -> None:
        out.append((name, bool(cond)))

    ck(
        "本地抽帧不再用 startsWith(\"2D\") 拒 PLANE_2D，改走 PosterRules.isFrameExtractable",
        'PosterRules.isFrameExtractable(fmt)' in s["repo"]
        and 'startsWith("2D", ignoreCase = true)' not in s["repo"]
        and 'proj == "PLANE_2D" || proj == "2D"' in s["rules"],
    )
    ck(
        "SBS/TAB 平面片抽帧先取左目/上目再 centerCrop",
        'PosterRules.stereoLayoutOf(fmt)' in s["repo"]
        and '"SBS" ->' in s["repo"] and '"TAB" ->' in s["repo"],
    )
    ck(
        "SD 卡相对路径剥卷根，imageIndex 用对应卷 content URI 拼图片 URI",
        'MediaStore.Images.Media.getContentUri(volume)' in s["repo"]
        and 'ContentUris.withAppendedId(imagesBase' in s["repo"]
        and 'folder.rel, folder.volume' in s["repo"]
        and '"/storage/emulated/0/"' in s["repo"],
    )
    ck(
        "真图片海报走 fitPoster 保比例，不再 centerCrop 竖海报",
        'private fun fitPoster(' in s["repo"]
        and 'fromIndex(index, base)?.let { return fitPoster(it) }' in s["repo"]
        and 'return fitPoster(bitmap)' in s["repo"],
    )
    ck(
        "网络 base 只剥最后一段扩展名（baseWithoutExt），不再整条 substringBeforeLast",
        'PosterRules.baseWithoutExt(url)' in s["repo"]
        and "substringBeforeLast('.')" not in s["repo"].split("private fun fetchNetworkPoster(")[1].split("/** SMB 的目录")[0],
    )
    ck(
        "网络目录 nfo 比对同时用解码后的 stemName，判定走宽表且排 sample/trailer",
        'val stemName = fileNameOf(stem)' in s["repo"]
        and 'it.equals("$stemName.nfo", true)' in s["repo"]
        and 'PosterRules.networkDirIsMovie(files)' in s["repo"],
    )
    ck(
        "DLNA 解析 upnp:albumArtURI，fetchNetworkPoster 优先取 artUrl",
        'name == "albumArtURI"' in s["net"]
        and 'artUrl = resolveArtUrl(res, art)' in s["net"]
        and 'if (artUrl.isNotBlank())' in s["repo"],
    )
    ck(
        "art_url 走 Room 5→6 ALTER 迁移且实体列名一致、进 addMigrations",
        "version = 6" in s["db"]
        and "MIGRATION_5_6 = object : Migration(5, 6)" in s["db"]
        and "ALTER TABLE media_item ADD COLUMN art_url TEXT NOT NULL DEFAULT ''" in s["db"]
        and "MIGRATION_4_5, MIGRATION_5_6" in s["db"]
        and 'ColumnInfo(name = "art_url") val artUrl: String = ""' in s["ent"],
    )
    ck(
        "重扫增量判据包含 detectedFormat 与 artUrl，scanOnce 落库 artUrl",
        "old.detectedFormat == remembered" in s["idx"]
        and "old.artUrl == entry.artUrl" in s["idx"]
        and "artUrl = entry.artUrl" in s["idx"],
    )
    ck(
        "trimFiles 只删无 DB 引用孤儿文件，绝不按 200 张删仍被引用的海报",
        "fun trimFiles(protectedPaths: Set<String>)" in s["repo"]
        and "file.absolutePath !in protectedPaths" in s["repo"]
        and "files.size <= MAX_FILES" not in s["repo"]
        and "posters.trimFiles(referenced)" in s["idx"],
    )
    ck(
        "补封面 onResume 续跑、防重入，图片权限缺失时走专用 launcher 而非 addLocalVideos",
        "private var posterRefreshRunning = false" in s["setup"]
        and "posterImagePermission.launch(arrayOf(imagePerm))" in s["setup"]
        and "settingsRenderLumAuto?.invoke()\n        renderSources(currentSources)\n        // 3.0.4" in s["setup"],
    )
    ck(
        "封面代号已进位到 g8（旧 g7 错封面与兜底图升级后自动重取）",
        'private const val GENERATION = "g8"' in s["repo"],
    )
    ck(
        "黑场判定要求又无亮部（isBlankFrame：有亮部的暗帧不丢）",
        'PosterRules.isBlankFrame(avg, minL, maxL)' in s["repo"]
        and 'if (avgLuma < 24.0 && maxLuma < 48) return true' in s["rules"],
    )
    ck(
        "DLNA 无扩展名流地址不被 MediaIndexer 按后缀过滤掉",
        'source.type != SourceType.DLNA.name' in s["idx"]
        and 'source.type == SourceType.DLNA.name || hasVideoExtension(it.path)' in s["idx"],
    )
    ck(
        "封面代号换代清空旧代退避账（syncGeneration 接进 refresh）",
        'retry.syncGeneration(GENERATION)' in s["repo"]
        and 'fun syncGeneration(generation: String)' in s["retry"],
    )
    return out


MUTATIONS = [
    ("拒抽帧复原成 startsWith 2D", "repo",
     'if (!PosterRules.isFrameExtractable(fmt)) return null',
     'if (fmt.isNotEmpty() && !fmt.startsWith("2D", ignoreCase = true)) return null', 0),
    ("图片 uri 退回主卷", "repo",
     'ContentUris.withAppendedId(imagesBase, c.getLong(idCol))',
     'ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(idCol))', 2),
    ("网络 base 退回整条截最后一点", "repo",
     'val base = PosterRules.baseWithoutExt(url)',
     "val base = url.substringBefore('?').substringBefore('#').substringBeforeLast('.')", 4),
    ("去掉 artUrl 优先下载", "repo",
     'if (artUrl.isNotBlank())', 'if (false)', 6),
    ("迁移不注册", "db",
     'MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6',
     'MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5', 7),
    ("trimFiles 退回删被引用文件", "repo",
     'file.absolutePath !in protectedPaths', 'true', 9),
    ("黑场判定退回只看 avg", "repo",
     'PosterRules.isBlankFrame(avg, minL, maxL)', 'avg < 24.0', 12),
    ("DLNA 退回按后缀过滤", "idx",
     'source.type != SourceType.DLNA.name', 'false', 13),
    ("换代不清旧退避账", "repo",
     'retry.syncGeneration(GENERATION)', '// removed', 14),
]


def main() -> int:
    base = load_sources()
    if "--self-test" in sys.argv:
        failures = 0
        for label, key, old, new, expect_idx in MUTATIONS:
            assert old in base[key], f"变异锚点不存在：{label}"
            mutated = dict(base)
            mutated[key] = base[key].replace(old, new, 1)
            red = [i for i, (_, ok) in enumerate(run_checks(mutated)) if not ok]
            if expect_idx not in red:
                print(f"[FAIL] 变异未变红：{label} → 红项 {red}，预期含 {expect_idx}")
                failures += 1
            else:
                print(f"[ok] 反证变红：{label} → 命中第 {expect_idx + 1} 项")
        return 1 if failures else 0

    results = run_checks(base)
    bad = 0
    for name, ok in results:
        print(f"[{'ok' if ok else 'FAIL'}] {name}")
        if not ok:
            bad += 1
    print(f"poster pipeline: {len(results) - bad}/{len(results)} passed")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
