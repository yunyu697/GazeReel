#!/usr/bin/env python3
"""校验「图标资源是否跟主题」与「弹层左缘是否只有两级」。

为什么单独一支（2.7.8）：

2.7.7 那一轮把「空动作可辨性」收到浅色主题上，方法上暴露出一个洞——
**此前九屏取证全在深色下做，浅色从来没人逐屏看过**。补看浅色的时候，
`dialog_add_picker` 的第三个入口「手动输入地址」图标几乎是空的。

根因不是颜色深浅，是**上色通道不一致**：
  ic_setup_phone / wifi / settings  → 根上 android:tint="?attr/gr_accent"
  ic_setup_link                     → 四条 android:strokeColor="#FFFFFFFF"，根上没 tint
而 picker 里引它的宿主是普通 `ImageView`（AppCompat 只给 ImageButton 自动上
?attr/colorControlNormal），白描边就直接铺在浅色的淡蓝图标块上，
对底亮度差不到 1.2:1 —— 深色下完全看不出来，一换浅色就没了。

判据一（矢量图标必须自带主题色通道）：
  res/drawable*/ 下所有 <vector>，只要路径里出现纯白 #FFFFFF（含 8 位），
  根节点就必须写 android:tint="?attr/…"；不写就是「定死在白」。
  定色的品牌图标允许例外，但必须在该文件注释里显式写 `theme-ignore:` 并说明理由，
  门禁把豁免名单连同理由一起打印出来，豁免不会变成没人知道的后门。

判据二（弹层左缘只有两级）：
  res/layout/dialog_*.xml 里 12sp 的说明文字，左右内距只允许四种情形：
  不写（继承父容器）、0dp、16dp、20dp。写 4dp 这种「父 20 + 4 = 24」的孤立值，
  会落在页级 20dp 与卡内 36dp 之间，视觉上比上方卡片标题凸出一截，
  读者会以为它掉出了内容区。2.7.8 把 add_source / edit_source 两处 4dp 收掉。

两条判据都是「改回去立刻 FAIL」的写法，不是描述性检查。
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / "app/src/main/res"

WHITE = re.compile(r"#(?:[Ff]{2})?[Ff]{6}")
PAINT = re.compile(r'android:(?:strokeColor|fillColor)\s*=\s*"(#[0-9A-Fa-f]+)"')
TINT = re.compile(r'android:tint\s*=\s*"[^"]*"')
IGNORE = re.compile(r"theme-ignore\s*[:：]")
PAD_ATTR = re.compile(r'android:padding(?:Start|Left|End|Right)\s*=\s*"([^"]+)"')
PAD_ALLOWED = {"0dp", "16dp", "20dp"}

fails = []


def rel(p: Path) -> str:
    return str(p.relative_to(ROOT)).replace("\\", "/")


def strip_comments(text: str) -> str:
    """去掉 XML 注释：注释里写「白色」不算画了白色。"""
    return re.sub(r"<!--.*?-->", "", text, flags=re.S)


def is_pinned_white(text: str) -> bool:
    """判据一的单文件判定：画了有色图形、却没有主题色通道 = 定死在某个颜色。

    为什么不只看「纯白」：同族的 phone / wifi 用品牌青 #67E8F9 占位、靠 tint 上色，
    青在浅色淡底上同样看不见。只盯白色会让「把路径改成青、却忘了 tint」蒙过去，
    也让「有人删掉 tint」这件事抓不到。所以判据是「有色就必须有 tint」，
    白色只是其中更明显的一类，单独报错方便定位。
    """
    body = strip_comments(text)
    if "<vector" not in body:
        return False
    paints = PAINT.findall(body)
    if not paints:
        return False
    return not TINT.search(body)


def is_all_white(text: str) -> bool:
    """路径全部是纯白：浅色下最典型的一种失效。"""
    return all(WHITE.fullmatch(v) for v in PAINT.findall(strip_comments(text)))


def ignore_reason(text: str) -> str:
    if not IGNORE.search(text):
        return ""
    tail = re.split(r"theme-ignore\s*[:：]", text, maxsplit=1)[1]
    tail = tail.split("-->", 1)[0]
    return " ".join(tail.split())[:60]


def check_vectors() -> list[str]:
    ignored = []
    for d in sorted(RES.glob("drawable*")):
        if not d.is_dir():
            continue
        for f in sorted(d.glob("*.xml")):
            text = f.read_text(encoding="utf-8", errors="replace")
            if not is_pinned_white(text):
                continue
            reason = ignore_reason(text)
            if reason:
                ignored.append(f"{rel(f)}  ← {reason}")
                continue
            if is_all_white(text):
                why = (
                    "路径全是纯白描边/填充，根节点没有 android:tint=\"?attr/…\"。"
                    "宿主若是普通 ImageView（AppCompat 只给 ImageButton 自动上色），"
                    "浅色主题下这块图形会在浅底上消失"
                )
            else:
                why = (
                    "路径是有色图形，根节点没有 android:tint=\"?attr/…\"：颜色被定死了，"
                    "换主题不会跟着变（浅色皮肤上尤其容易看不见）"
                )
            fails.append(f"{rel(f)}：{why}")
    return ignored


def bad_paddings(node: str) -> list[str]:
    """判据二的单节点判定：返回不在允许集合里的内距值。

    只认「整行说明」（layout_width=match_parent）。设置弹层里那些
    12sp 的行内数值（基准时长、对齐、瞳距的当前值）是 wrap_content 的小标签，
    自带 3dp 是为了和右侧留一口气，属于行内排版，不是页级说明段——
    拿页级左缘去要求它们会把判据拉宽成假红。
    """
    if 'android:textSize="12sp"' not in node:
        return []
    if 'android:layout_width="match_parent"' not in node:
        return []
    return [v for v in PAD_ATTR.findall(node) if v not in PAD_ALLOWED]


CARD_SPEC = re.compile(r'"c16g"\s*->\s*CardSpec\(([^)]*)\)')


def check_card_padding() -> None:
    """判据二之二：c16g 卡片容器自己不许再给内距。

    c16g 是「一整卡的容器」（白底 + 16 圆角），卡里的行各写 16dp。
    容器自己也给 16dp 的话，内容会被推到 52dp（页 20 + 卡 16 + 行 16），
    比稿 `.grp` + `.itm` 的两级深一层；卡外的页级说明留在 20dp，
    看起来就像掉出了内容区（实机 dump：标题 52dp、说明 21dp）。
    """
    kt = (ROOT / "app/src/main/java/com/gazereel/vr/ui/SetupActivity.kt").read_text(encoding="utf-8")
    m = CARD_SPEC.search(kt)
    if not m:
        fails.append("SetupActivity.kt 里找不到 \"c16g\" -> CardSpec(...)，卡片内距判据失效")
        return
    args = [a.strip() for a in m.group(1).split(",")]
    if len(args) < 5:
        fails.append(f"CardSpec(c16g) 参数不足 5 个：{m.group(1)}")
        return
    pad_h, pad_v = args[3], args[4]
    stroke = args[2]
    if pad_h != "0" or pad_v != "0":
        fails.append(
            f"SetupActivity.kt 的 c16g CardSpec 还在给内距（padH={pad_h}, padV={pad_v}）："
            "会和卡内行自带的 16dp 叠成两层，弹层内容比稿深一层，页级说明显得凸出"
        )
    if stroke == "0":
        fails.append(
            "SetupActivity.kt 的 c16g CardSpec 没给描边（stroke=0）：稿 `.grp` 是 "
            "border:1px solid var(--brd)，浅色下白卡压浅灰底只差 1.03:1，不给描边就只剩分隔线可看"
        )


def check_dialog_left_edge() -> None:
    for d in [RES / "layout", RES / "layout-land"]:
        if not d.is_dir():
            continue
        for f in sorted(d.glob("dialog_*.xml")):
            text = f.read_text(encoding="utf-8", errors="replace")
            for m in re.finditer(r"<TextView\b[^>]*?/>", text, re.S):
                node = m.group(0)
                bad = bad_paddings(node)
                if not bad:
                    continue
                tv_id = re.search(r'android:id="@\+id/(\w+)"', node)
                name = tv_id.group(1) if tv_id else "?"
                fails.append(
                    f"{rel(f)} 的说明文字 {name}：内距 {'/'.join(bad)} 落在页级 20dp 与卡内 36dp 之间"
                    "（父容器 20dp 再叠这个值），是个孤立缩进，视觉上比上方卡片标题凸出一截；"
                    "页级说明请留空或写 0dp"
                )


def self_probe() -> None:
    """拿已知坏样本过一遍判据，确认门禁会红。

    不做这一步的门禁很容易写成「永远绿」——判据写歪了也看不出来。
    """
    bad_vector = (
        '<vector xmlns:android="http://schemas.android.com/apk/res/android">'
        '<path android:strokeColor="#FFFFFFFF" android:strokeWidth="1.9" /></vector>'
    )
    good_vector = bad_vector.replace("<vector ", '<vector android:tint="?attr/gr_accent" ')
    ignored_vector = "<!-- theme-ignore: 品牌定色 -->" + bad_vector
    cyan_vector = '<vector><path android:strokeColor="#FF67E8F9" /></vector>'
    cyan_tinted = '<vector android:tint="?attr/gr_accent"><path android:strokeColor="#FF67E8F9" /></vector>'
    bad_node = '<TextView android:layout_width="match_parent" android:textSize="12sp" android:paddingStart="4dp" />'
    good_node = '<TextView android:layout_width="match_parent" android:textSize="12sp" android:paddingStart="16dp" />'
    inline_node = '<TextView android:layout_width="wrap_content" android:textSize="12sp" android:paddingStart="3dp" />'

    probe = [
        ("无 tint 的白描边必须判红", is_pinned_white(bad_vector) is True),
        ("带 tint 的白描边必须放行", is_pinned_white(good_vector) is False),
        ("有 theme-ignore 的白描边放行但留档", is_pinned_white(ignored_vector) is True),
        ("有色但没 tint 的占位色必须判红（不是只盯白色）", is_pinned_white(cyan_vector) is True),
        ("有色且带 tint 必须放行", is_pinned_white(cyan_tinted) is False),
        ("4dp 的整行说明必须判红", bad_paddings(bad_node) == ["4dp"]),
        ("16dp 的整行说明必须放行", bad_paddings(good_node) == []),
        ("行内数值（wrap_content）不套页级左缘", bad_paddings(inline_node) == []),
    ]
    broken = [name for name, ok in probe if not ok]
    if broken:
        for name in broken:
            print(f"FAIL 自检：{name} —— 判据本身写歪了")
        sys.exit(1)


def main() -> int:
    self_probe()
    ignored = check_vectors()
    check_dialog_left_edge()
    check_card_padding()

    for line in ignored:
        print(f"IGNORED  {line}")
    for line in fails:
        print(f"FAIL  {line}")

    if fails:
        print(f"\n结论：{len(fails)} 条不合格 —— 图标/说明没跟主题走")
        return 1

    vectors = sum(
        1
        for d in RES.glob("drawable*")
        if d.is_dir()
        for f in d.glob("ic_*.xml")
    )
    print(f"PASS  矢量图标 {vectors} 个：画了颜色的都已经 android:tint 上主题色（豁免 {len(ignored)} 条，均有 theme-ignore 理由）")
    print("PASS  弹层说明左缘：只有页级 20dp 与卡内 36dp 两级，无 4dp 类孤立缩进")
    print("结论：资源跟主题、左缘两级 —— 合格")
    return 0


if __name__ == "__main__":
    sys.exit(main())
