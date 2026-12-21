#!/usr/bin/env python3
"""稿改动方向门禁：让「改稿去迁就代码」这件事自己红掉。

为什么单独一支脚本（2026-12-20）：
    `bee68f6` 的说明是「画面与环境三档补『投影模式』行，**与实现对齐**」。
    方向反了：稿是基准，码是派生。稿一旦被改成码的样子，之后任何「码与稿一致」
    的检查都变成自证 —— 看上去全绿，其实基准已经没了。
    更麻烦的是，这种颠倒从提交说明上看是**一条正常提交**，没有任何东西会红。
    DPP 要求「数值只能来自设计稿」，而这条能被绕过的唯一口子就是改稿本身。

判据（全部只认 `docs/design/DRAFT-STATUS.md` 与 git 事实）：
  1) 台账存在，含 `guardSince: <sha>`，且该 sha 在仓库里解析得到
  2) `docs/design/*.html` 每一份在台账表格里有且只有一行（新增稿不登记 → 红）
  3) 工作树里 `docs/design` 没有未提交改动（改稿必须成提交，且带标记）
  4) `guardSince..HEAD` 之间动过 `docs/design` 的提交，说明里必须带方向标记：
       [稿→码]   正常方向：稿先改，同一提交里改代码
       [待批准]  码先有、稿后补（或相反），必须登记进台账「待批准」小节
     无标记 → 红
  5) 「待批准」小节非空 → 红（未裁决不许发版）
6) 例外：`## 已裁决（用户已确认方向）` 里登记的提交放行（打 `[已裁决]`，不沉默通过）。
   登记行的日期与理由必须都非空——改写历史补标记等于伪造时间线，但也不能因此把
   已发包、用户已按它继续工作的稿子判成违规。
  6) `[稿→码]` 提交里若只动了稿、没动 `app/`，打印警告（说明写的是稿→码，实际只有稿）

用法：
    python tools/check_draft_direction.py
    python tools/check_draft_direction.py --guard-since bee68f6~1   # 自检：把已知倒置的提交
                                                                    # 拉进检查范围，必须能红
"""

import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LEDGER = ROOT / "docs" / "design" / "DRAFT-STATUS.md"
DESIGN = ROOT / "docs" / "design"

MARK_FORWARD = "[稿→码]"
MARK_PENDING = "[待批准]"


def git(*args):
    return subprocess.run(
        ["git", *args], cwd=str(ROOT), capture_output=True, text=True, encoding="utf-8",
        errors="replace",
    )


def load_ledger():
    if not LEDGER.exists():
        return None, "台账不存在：docs/design/DRAFT-STATUS.md"
    text = LEDGER.read_text(encoding="utf-8")
    m = re.search(r"guardSince:\s*([0-9a-f]{7,40})", text)
    if not m:
        return None, "台账里找不到 `guardSince: <sha>`（没有起点就无法判断哪些提交该守规矩）"
    rows = re.findall(r"^\|\s*`([^`]+\.html)`\s*\|\s*([^|]+?)\s*\|", text, re.M)
    pending = re.search(r"## 待批准（未裁决[^）]*）\s*(.*?)(?=\n## |\Z)", text, re.S)
    pending_block = (pending.group(1) if pending else "").strip()
    pending_items = [
        ln for ln in pending_block.splitlines()
        if ln.strip() and not ln.strip().startswith(("暂无", "<!--", "|"))
    ]
    # 已裁决：历史提交漏了方向标记、但用户事后确认过方向。改写历史去补标记等于伪造
    # 时间线，所以登记在这里。每条必须有日期 + 为什么算「方向可接受」，空着不算数。
    decided_block = re.search(r"## 已裁决（用户已确认方向）\s*(.*?)(?=\n## |\Z)", text, re.S)
    decided = {}
    for ln in (decided_block.group(1) if decided_block else "").splitlines():
        m2 = re.match(r"^\|\s*`([0-9a-f]{7,40})`\s*\|\s*([^|]*?)\s*\|\s*([^|]*?)\s*\|", ln.strip())
        if m2 and m2.group(2) and m2.group(3) and not m2.group(3).startswith("为什么"):
            decided[m2.group(1)] = m2.group(3)
    return {
        "text": text,
        "guard_since": m.group(1),
        "rows": {name: status for name, status in rows},
        "pending": pending_items,
        "decided": decided,
    }, None


def main(argv):
    ok = True

    ledger, err = load_ledger()
    if err:
        print(f"[FAIL] {err}")
        return 1
    if "--guard-since" in argv:
        ledger["guard_since"] = argv[argv.index("--guard-since") + 1]
        print("（自检模式：guardSince 由命令行覆盖，不写回台账）")

    # 判据 1
    head = git("rev-parse", "--verify", ledger["guard_since"] + "^{commit}")
    if head.returncode != 0:
        print(f"[FAIL] guardSince 指向的提交解析不到：{ledger['guard_since']}")
        return 1
    print(f"guardSince = {ledger['guard_since'][:7]}（该提交之前不追溯）")

    # 判据 2
    drafts = sorted(p.name for p in DESIGN.glob("*.html"))
    missing = [d for d in drafts if d not in ledger["rows"]]
    extra = [d for d in ledger["rows"] if d not in drafts]
    print(f"稿 {len(drafts)} 份 · 台账登记 {len(ledger['rows'])} 条  "
          f"{'OK' if not missing and not extra else 'FAIL'}")
    if missing:
        print(f"  未登记的稿：{'、'.join(missing)}")
    if extra:
        print(f"  台账里有、磁盘上已不存在的稿：{'、'.join(extra)}")
    ok &= not missing and not extra

    # 判据 3（只看 .html 稿本身；台账与规则是 md，不算稿）
    st = git("status", "--porcelain", "--", "docs/design/*.html")
    dirty = [ln for ln in st.stdout.splitlines() if ln.strip()]
    print(f"工作树 docs/design {'干净' if not dirty else '有未提交改动'}  "
          f"{'OK' if not dirty else 'FAIL'}")
    for ln in dirty:
        print(f"  {ln.strip()}")
    ok &= not dirty

    # 判据 4 / 6
    log = git(
        "log", f"{ledger['guard_since']}..HEAD", "--name-only",
        "--pretty=format:@@%h@@%s", "--", "docs/design",
    )
    commits = []
    cur = None
    for ln in log.stdout.splitlines():
        if ln.startswith("@@"):
            _, sha, subject = ln.split("@@", 2)
            cur = {"sha": sha, "subject": subject, "files": []}
            commits.append(cur)
        elif ln.strip() and cur is not None:
            cur["files"].append(ln.strip())
    # 只关心 .html 稿本身：台账、规则这些 md 不产生「稿被改」的问题
    commits = [c for c in commits if any(f.endswith(".html") for f in c["files"])]

    print(f"guardSince 之后动过稿的提交：{len(commits)} 条")
    for c in commits:
        has_forward = MARK_FORWARD in c["subject"]
        has_pending = MARK_PENDING in c["subject"]
        code_changed = git("show", "--name-only", "--pretty=format:", c["sha"]).returncode == 0 and any(
            ln.startswith("app/")
            for ln in git("show", "--name-only", "--pretty=format:", c["sha"]).stdout.splitlines()
        )
        if not has_forward and not has_pending:
            if c["sha"] in ledger["decided"]:
                print(f"  [已裁决] {c['sha']} {c['subject'][:60]}")
                print(f"         台账：{ledger['decided'][c['sha']][:80]}")
                continue
            print(f"  [FAIL] {c['sha']} 无方向标记：{c['subject'][:60]}")
            print(f"         改的稿：{'、'.join(Path(f).name for f in c['files'])}")
            ok = False
            continue
        if has_forward and not code_changed:
            print(f"  [warn] {c['sha']} 标了 [稿→码] 但这次没动 app/：{c['subject'][:50]}")
        if has_pending and c["sha"] not in ledger["text"]:
            print(f"  [FAIL] {c['sha']} 标了 [待批准] 但台账里没有登记")
            ok = False
        print(f"  {'[ok]' if has_forward else '[待批准]'} {c['sha']} {c['subject'][:60]}")

    # 判据 5
    if ledger["pending"]:
        print(f"[FAIL] 台账「待批准」有 {len(ledger['pending'])} 条未裁决，发版必须停下：")
        for ln in ledger["pending"]:
            print(f"  {ln.strip()}")
        ok = False
    else:
        print("待批准：空  OK")

    print()
    if ok:
        print("[ok] 稿的改动方向有据可查")
        return 0
    print("[FAIL] 稿改动方向不合规：见上。正常方向是 [稿→码]（先改稿、同一提交改码），")
    print("       码先有稿后补必须标 [待批准] 并进台账等用户裁决。")
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

