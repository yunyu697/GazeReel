#!/usr/bin/env python3
"""GazeReel / 凝影 版本号工具。

唯一真相源是根目录的 version.properties。这个脚本负责两件事：
1. 按用户定的规则升版本，并在段位越界时自动进位（不会产出 1.11.11-alpha1）；
2. 校验现有版本号是否合法。

规则：
    major 无上限
    minor / patch 不得超过 10（不能出现 11）
    预发布三档，顺序固定：alpha（内部迭代）→ beta（功能封版）→ rc（候选发布）
    预发布编号无上限（受 versionCode 分段限制，见下）
    有重大更新时进位，预发布编号重新从 1 开始
    正式完工后去掉后缀（2.6.0-rc3 → 2.6.0）

versionCode 分段（32 位整数）：major(1e8) | minor(1e6) | patch(1e4) | tail
    tail = 1..2999        alpha<N>
    tail = 3001..5999     beta<N>   （3000 + N，N ≤ 2999）
    tail = 6001..8999     rc<N>     （6000 + N，N ≤ 2999）
    tail = 9000           正式版
    这样排序天然成立：alpha1 < … < beta1 < … < rc1 < … < 正式版，
    升级时不会出现「装了后一档就再也装不回前一档」的倒挂。

用法：
    python3 tools/bump_version.py               # 显示当前版本
    python3 tools/bump_version.py alpha         # 1.0.0-alpha1 → 1.0.0-alpha2（进了 beta/rc 就不许回去）
    python3 tools/bump_version.py beta          # 1.0.0-alpha3 → 1.0.0-beta1；已是 beta 则 beta2
    python3 tools/bump_version.py rc            # 1.0.0-beta2 → 1.0.0-rc1；已是 rc 则 rc2
    python3 tools/bump_version.py release       # 1.0.0-rc3 → 1.0.0（正式版，versionCode tail=9000）
    python3 tools/bump_version.py patch         # 1.0.0-rc1 → 1.0.1-alpha1
    python3 tools/bump_version.py minor         # 1.0.10-rc2 → 1.1.0-alpha1
    python3 tools/bump_version.py major         # 1.10.10-rc3 → 2.0.0-alpha1
    python3 tools/bump_version.py --check       # 只校验，不写文件
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
VERSION_FILE = ROOT / "version.properties"
PATTERN = re.compile(r"^(\d+)\.(\d+)\.(\d+)(?:-(alpha|beta|rc)(\d+))?$")

MAX_MINOR = 10
MAX_PATCH = 10
MAX_MAJOR = 21

# 预发布三档的 tail 基址与编号上限
STAGE_BASE = {"alpha": 0, "beta": 3000, "rc": 6000}
STAGE_MAX = {"alpha": 2999, "beta": 2999, "rc": 2999}
CODE_RELEASE = 9000
STAGE_ORDER = ["alpha", "beta", "rc"]


class Version:
    def __init__(self, major: int, minor: int, patch: int,
                 stage: str | None = None, num: int | None = None):
        self.major = major
        self.minor = minor
        self.patch = patch
        self.stage = stage
        self.num = num

    # 兼容旧调用方
    @property
    def alpha(self) -> int | None:
        return self.num if self.stage == "alpha" else None

    @classmethod
    def parse(cls, text: str) -> "Version":
        m = PATTERN.match(text.strip())
        if not m:
            raise SystemExit(
                f"版本号格式错误：{text!r}\n"
                f"应为 <major>.<minor>.<patch>[-alpha<N>|-beta<N>|-rc<N>]，例如 2.6.0-rc1"
            )
        major, minor, patch, stage, num = m.groups()
        return cls(
            int(major), int(minor), int(patch),
            stage or None, int(num) if num else None,
        )

    def __str__(self) -> str:
        base = f"{self.major}.{self.minor}.{self.patch}"
        if self.stage is None:
            return base
        return f"{base}-{self.stage}{self.num}"

    def version_code(self) -> int:
        # 必须与 app/build.gradle.kts 里的算法保持一致。
        if self.stage is None:
            tail = CODE_RELEASE
        else:
            tail = STAGE_BASE[self.stage] + self.num
        return self.major * 100_000_000 + self.minor * 1_000_000 + self.patch * 10_000 + tail

    def validate(self) -> list[str]:
        problems = []
        if not 1 <= self.major <= MAX_MAJOR:
            problems.append(f"major 必须在 1..{MAX_MAJOR}（versionCode 会溢出）：{self}")
        if not 0 <= self.minor <= MAX_MINOR:
            problems.append(f"minor 不能超过 {MAX_MINOR}（不能出现 11）：{self}")
        if not 0 <= self.patch <= MAX_PATCH:
            problems.append(f"patch 不能超过 {MAX_PATCH}（不能出现 11）：{self}")
        if self.stage is not None:
            cap = STAGE_MAX[self.stage]
            if not (self.num and 1 <= self.num <= cap):
                problems.append(f"{self.stage} 编号必须在 1..{cap}：{self}")
        return problems


def bump(current: Version, part: str) -> Version:
    major, minor, patch = current.major, current.minor, current.patch

    if part in STAGE_ORDER:
        cur = current.stage
        # 预发布只能单向前进。已经进了 beta 就不能再发 alpha5，
        # 否则同一个 base 里会出现「rc1 之后又冒出 beta3」这种读不懂的顺序。
        if cur in STAGE_ORDER and part in STAGE_ORDER:
            if STAGE_ORDER.index(part) < STAGE_ORDER.index(cur):
                raise SystemExit(
                    f"{current} 已经是 {cur}，不能再回到 {part}；请发 {cur} 或进位 patch/minor"
                )
        if cur == part:
            return Version(major, minor, patch, part, current.num + 1)
        return Version(major, minor, patch, part, 1)

    if part == "release":
        # 2026-12-20：正式版原来只能手改 version.properties（注释还写着「不要手改」），
        # 手改容易漏掉 versionCode 的 tail=9000 分段，装了 rc 就再也升不上去。
        if current.stage is None:
            raise SystemExit(
                f"{current} 已经是正式版；要再发请先 patch / minor 进位"
            )
        return Version(major, minor, patch, None, None)

    if part == "patch":
        patch += 1
        if patch > MAX_PATCH:
            patch, minor = 0, minor + 1
    elif part == "minor":
        patch, minor = 0, minor + 1
    elif part == "major":
        major, minor, patch = major + 1, 0, 0
    else:
        raise SystemExit(
            f"不认识的段位：{part}（可用：alpha / beta / rc / release / patch / minor / major）"
        )

    if minor > MAX_MINOR:
        minor, major = 0, major + 1

    return Version(major, minor, patch, "alpha", 1)


def read_version() -> Version:
    if not VERSION_FILE.exists():
        raise SystemExit(f"找不到 {VERSION_FILE}")
    for line in VERSION_FILE.read_text(encoding="utf-8").splitlines():
        stripped = line.strip()
        if stripped.startswith("version="):
            return Version.parse(stripped.split("=", 1)[1])
    raise SystemExit("version.properties 里没有 version= 这一行")


def write_version(version: Version) -> None:
    text = VERSION_FILE.read_text(encoding="utf-8")
    updated = re.sub(
        r"^version=.*$",
        f"version={version}",
        text,
        count=1,
        flags=re.MULTILINE,
    )
    VERSION_FILE.write_text(updated, encoding="utf-8")


def main(argv: list[str]) -> int:
    current = read_version()

    if not argv or argv[0] in ("show", "--show"):
        print(f"当前版本  {current}")
        print(f"versionCode  {current.version_code()}")
        problems = current.validate()
        if problems:
            print("\n有问题：")
            for p in problems:
                print(f"  · {p}")
            return 1
        return 0

    if argv[0] == "--check":
        problems = current.validate()
        if problems:
            for p in problems:
                print(f"版本号不合法：{p}", file=sys.stderr)
            return 1
        print(f"版本号合法：{current}（versionCode {current.version_code()}）")
        return 0

    part = argv[0]
    nxt = bump(current, part)
    problems = nxt.validate()
    if problems:
        for p in problems:
            print(f"进位后仍不合法：{p}", file=sys.stderr)
            return 1

    write_version(nxt)
    print(f"{current}  →  {nxt}")
    print(f"versionCode  {current.version_code()}  →  {nxt.version_code()}")
    print(f"\n下一步：git add version.properties && git commit，然后 git tag v{nxt} 标记版本")
    print(f"（本地 ./gradlew :app:assembleDebug 产出 GazeReel-{nxt}.apk）")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
