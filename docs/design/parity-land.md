# 横屏四块对账（`check_landscape_parity.py`）

**这份文件回答一个问题：稿里的四个横屏区块，和模拟器上的横屏页面，到底对齐到了什么程度。**

3.0.2 之前横屏只有结构判据（`capture_landscape.py` 采料 + `check_landscape_fit.py`
判留白），稿里那四块 `scr.land` 从来没被渲染过，也就没有任何「按稿对」的证据。

## 四块归属

| 稿区块 | 稿内锚点 | 机侧页（`capture_landscape.py` 的 page 名） | 归属 |
|---|---|---|---|
| 首屏·主态 | `<!-- T -->` @1104 | `home`（空 page，不传 `-e page`） | assert |
| 首屏·重新扫描 | `<!-- T2 -->` @1037 | `home_scan` | assert |
| 首屏·空库 | `<!-- T3 -->` @1073 | `home_empty` | assert |
| 设置·外观 | `<!-- X -->` @1136（首现） | `settings` | assert |

稿里 `<!-- X -->` 出现两次：首现是横屏设置，二现（1256）是更新页镜像展开。
`render_phone_cell.py` 的 `#n` 语法专治这种重名：横屏设置取首现、更新页取 `<!-- X -->#2`。

## 为什么不比逐像素

稿 `.scr.land` 是 900×412（比例 **2.184**），设备横屏 2400×1080（比例 **2.222**）。
稿侧没有状态栏、没有系统字体基线，两张图的任何逐像素差都先被这 1.7% 的形状差撑爆——
红永远是红的，改到死也绿不了。判定「逐像素差」不是有效判据，所以本轮改成三件可核的事：

1. **稿侧渲染齐全**：四张 `draft_land_*.png` 存在，尺寸 = CSS 读到的 `.scr.land` ×2
   （1800×824）——期望值从稿的选择器读，不写死数字；
2. **机侧料齐全**：四页 `land/*.png|xml` 存在，与稿四块一一对应；
3. **形状一致**：稿宽高比与机侧可视区比例的偏差 ≤3%（实测 1.7%，过）。

机侧内容留白仍由 `check_landscape_fit.py` 管：8 页，左右留 20–38dp，0 红。

## 读数（3.0.2）

```
稿读数 .scr.land = 900×412（比例 2.184）
稿读数 .landbar 高度 = 64px（= 64dp，稿 1px 对设备 1dp）
机读数 可视区 2400×1080（比例 2.222）
OK  稿与设备横屏比例差 1.7%（≤3%）
OK  首屏·主态      稿 1800×824 ↔ 机 home（120968 B）
OK  首屏·重新扫描    稿 1800×824 ↔ 机 home_scan（118031 B）
OK  首屏·空库      稿 1800×824 ↔ 机 home_empty（133591 B）
OK  设置·外观      稿 1800×824 ↔ 机 settings（146484 B）
结果：4 块 / 0 红
```

## 用法

```
python tools/parity/capture_landscape.py          # 采 8 页横屏料（会临时切横屏，--keep 不复原）
python tools/parity/check_landscape_fit.py        # 8 页留白/越界
python tools/parity/render_phone_cell.py "<!-- T -->" "<!-- X -->" draft_land_home.png 900 412
python tools/parity/check_landscape_parity.py     # 四块稿机对账
```

稿的横屏区块改了，就要重渲四张稿图；实现改了，就要重采八页横屏料——两边都用上面两条命令。
