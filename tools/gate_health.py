#!/usr/bin/env python3
"""门禁体检：把「判据过期」和「包有问题」分开，且不让豁免变成永久后门。

为什么单独一支脚本（2026-12-20）：
`tools/release-gate-quarantine.txt` 从 2.6.x 起陆续挂了九条豁免，每次发版都
「QUARANTINED 打一行就过去了」——没人记得它们欠一次重定基线，也没人有办法
在两次发版之间发现「新红了一条」或「豁免的那条其实早绿了」。于是同一个坑
（发版前才发现一堆历史红灯、release.sh 死在门禁阶段）反复踩。

两条出口：
  python tools/gate_health.py           跑全部 tools/check_*.py，逐条分类
  python tools/gate_health.py --audit   只审名单本身（不跑判据，秒级，发版前用）

判红的三类：
  FAIL          没登记的失败 —— 真问题，必须修
  EXPIRED       豁免到期（到期版本 <= 当前版本）—— 不许再挂，要么修要么重定基线
  NO-EXPIRY     豁免没写到期版本 —— 违反名单规矩，直接判红
  STALE         （仅全量模式）豁免的那条现在已经是绿的 —— 提示删条目，不算失败
"""

import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TOOLS = ROOT / "tools"
QUARANTINE = TOOLS / "release-gate-quarantine.txt"


def parse_version(text):
    """2.7.0-rc1 -> (2, 7, 0)。段位后缀不参与比较：rc1 与 rc2 同段。"""
    m = re.match(r"\s*(\d+)\.(\d+)\.(\d+)", text)
    if not m:
        raise ValueError(f"读不出三段版本号：{text!r}")
    return tuple(int(g) for g in m.groups())


def current_version():
    for line in (ROOT / "version.properties").read_text(encoding="utf-8").splitlines():
        if line.startswith("version="):
            return line.split("=", 1)[1].strip()
    raise SystemExit("version.properties 里没有 version=")


def load_entries():
    """返回 [(脚本名, 原因, 到期三段版本 or None, 行号)]。"""
    entries = []
    for no, raw in enumerate(QUARANTINE.read_text(encoding="utf-8").splitlines(), 1):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        name, _, reason = line.partition(" ")
        m = re.search(r"到期\s*(\d+\.\d+\.\d+)", reason)
        entries.append((name, reason.strip(), parse_version(m.group(1)) if m else None, no))
    return entries


def run_check(path):
    """退回 (是否通过, 末尾几行)。check 脚本自己会打明细，这里只要结论。"""
    proc = subprocess.run(
        [sys.executable, str(path)],
        cwd=str(ROOT),
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    tail = [ln for ln in (proc.stdout + proc.stderr).splitlines() if ln.strip()][-3:]
    return proc.returncode == 0, tail


def audit(entries, cur):
    """只审名单：到期 / 缺到期。返回失败条数。"""
    bad = 0
    for name, reason, expiry, no in entries:
        if expiry is None:
            print(f"  NO-EXPIRY  L{no} {name}：没写「到期 X.Y.Z」，豁免不许无期限")
            bad += 1
        elif expiry <= cur:
            print(f"  EXPIRED    L{no} {name}：到期 {'.'.join(map(str, expiry))}"
                  f"，当前 {'.'.join(map(str, cur))} —— 重定基线或删条目")
            bad += 1
    return bad


def main():
    only_audit = "--audit" in sys.argv[1:]
    cur = parse_version(current_version())
    entries = load_entries()
    names = {e[0] for e in entries}

    print(f"版本 {current_version()}  豁免 {len(entries)} 条")
    print()
    print("── 名单 ──")
    if not entries:
        print("  （空）")
    bad = audit(entries, cur)

    if only_audit:
        print()
        print("结论：" + ("名单过期或有缺项，先处置再发版" if bad else "名单有效"))
        return 1 if bad else 0

    print()
    print("── 判据 ──")
    stale = []
    unlisted = []
    for path in sorted(TOOLS.glob("check_*.py")):
        ok, tail = run_check(path)
        if ok:
            print(f"  PASS        {path.name}")
            if path.name in names:
                stale.append(path.name)
        elif path.name in names:
            print(f"  QUARANTINED {path.name}")
            for ln in tail:
                print(f"              {ln.strip()}")
        else:
            print(f"  FAIL        {path.name}")
            for ln in tail:
                print(f"              {ln.strip()}")
            unlisted.append(path.name)

    print()
    if stale:
        print("STALE（已经绿了，条目该删）：" + " ".join(stale))
    print(f"未登记失败 {len(unlisted)} 条 / 名单问题 {bad} 条 / 陈旧条目 {len(stale)} 条")
    print("结论：" + ("可以发版" if not unlisted and not bad else "不可发版"))
    return 1 if (unlisted or bad) else 0


if __name__ == "__main__":
    sys.exit(main())
