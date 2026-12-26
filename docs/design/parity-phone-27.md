# 手机 31 屏逐屏归属（对账缺口收口）

**这份文件回答一个问题：`phone-ui.html` 里每一屏，门禁到底管没管它。**

2026-12-26 之前 `gate_phone.py` 只管 9 屏（设置九屏），稿里其余屏从来没被任何东西看着：
改坏了不会红，采不到也不会有声音。这份表把 31 个 cap 逐条摊开，每屏给一个归属，
`tools/check_phone_cover.py` 会核对「稿里有几屏、表里就要有几行、归属只能是三种之一」。

## 三种归属

| 归属 | 意思 | 判据要求 |
|---|---|---|
| `assert` | 已成对入库：稿侧渲染 + 机侧截图两张原图都在 `phone-pairs.json` 里 | 屏名必须出现在 `gate_phone.py` 的 `TAGS` 里 |
| `stage` | 模拟器能到，但这一轮还没拍（要切档 / 要特殊前置） | 必须写明卡在哪一步 |
| `gap` | **代码里没有这一形态**，不是取证问题而是实现缺口 | 必须写明承接它的 TODO 编号 |

## 表（31 屏，顺序即稿内顺序）

| # | 锚点 | 稿内说明 | 归属 | 依据 / 卡点 |
|---|---|---|---|---|
| 1 | `A` | 首屏 · 有片库（主态） | assert | `a_home`：直接起首页（模拟器自带 31 个视频的「手机里的视频」片库） |
| 2 | `B` | 首屏 · 空库 | assert | `b_home_empty` ← `-e page home:empty`（3.0.2：空库卡 + 「＋ 添加片库」说明已按稿落地） |
| 3 | `C` | 首屏 · 重新扫描 | assert | `c_home_scan` ← `-e page home:scanning`（3.0.2：52dp 状态条 + 卡片同步变色） |
| 4 | `D` | 首屏 · 连不上 | assert | `d_home_fail` ← `-e page home:failed`（3.0.2：错误条 + 重试动作） |
| 5 | `E` | 添加片库（选择方式） | assert | `e_add` ← `-e page picker` |
| 6 | `F` | 局域网设备 | assert | `f_lan` ← `-e page lan:mock:scan`（真机中间态只有几十毫秒，抓不到） |
| 7 | `G` | 手动输入地址 | assert | `g_manual` ← `-e page manual` |
| 8 | `H` | 选择文件夹 | assert | `h_folder` ← `-e page dialog:folder` |
| 9 | `I` | 片库详情 | assert | `i_detail` ← `-e page edit` |
| 10 | `J` | 删除确认 | assert | `j_delete` ← `-e page dialog:delete`（3.0.0 新开通道） |
| 11 | `K` | 设置（首页） | assert | `dir`（设置九屏，点击流采集） |
| 12 | `L` | 外观 | assert | `ap` |
| 13 | `M` | 画面与环境 | assert | `env` |
| 14 | `N` | 头部动作 | assert | `head` |
| 15 | `O` | 播放与显示 | assert | `show` |
| 16 | `P` | 界面与操作 | assert | `uiop` |
| 17 | `Q` | 更新 | assert | `upd` |
| 18 | `Q2` | 关于 | assert | `about` |
| 19 | `R` | 运行日志 | assert | `log` |
| 20 | `S` | 权限说明 | stage | 卡在入口：权限说明是设置内的子页，目前没有 `-e page` 通道，也不在九屏点击流里 |
| 21 | `T2` | 横屏首屏 · 状态在顶栏 | gap | TODO-11 + TODO-09：既要横屏对稿，其中的「扫描中 · 已找到 42 个 · 还剩 18 秒」状态条在手机上也没实现 |
| 22 | `T3` | 横屏首屏 · 空库 | gap | TODO-11：横屏只有结构判据（`check_landscape_fit.py`），没有像素对稿 |
| 23 | `T` | 横屏首屏 | gap | TODO-11：同上 |
| 24 | `X` | T2 横屏设置（**锚点与第 27 行重名**） | gap | TODO-11：稿里这一屏错用了 `<!-- X -->`，与「更新 · 镜像展开」撞名；`render_phone_cell.py` 3.0.0 起支持 `X#2` 取第二次出现，但该屏本身仍未拍 |
| 25 | `U` | 局域网 · 未发现设备 | assert | `u_lan_empty` ← `-e page lan:empty` |
| 26 | `V` | 更新 · 有新版 | assert | `v_upd_avail` ← `-e page update:available`（3.0.2：假清单，不联网） |
| 27 | `W` | 更新 · 下载中 | assert | `w_upd_dl` ← `-e page update:downloading`（3.0.2：进度行 + 暂停） |
| 28 | `X#2` | 更新 · 镜像展开（稿里与第 24 行共用 `<!-- X -->`，这是第二次出现） | assert | `x_upd_mirror` ← `-e page update:mirror` |
| 29 | `AA` | 更新 · 自定义地址 | assert | `aa_upd_mirror_open` ← `-e page update:mirror:open` |
| 30 | `Y` | 首屏 · 片库为空 | assert | `y_home_emptylib` ← `-e page home:empty-lib`（3.0.2：0 个视频时 chip 与副行按稿走） |
| 31 | `Z` | 画面与环境 · 鱼眼档 | stage | 卡在切档：`env` 屏默认是「2D 银幕」，鱼眼档要进页后点「鱼眼」tab，没有直达参数 |

统计：**assert 17 · stage 2 · gap 12**。

## 已知未覆盖（同批发现，登记不做事）

- **浅色九屏从来没有采过**：`gate_phone.py check-light` 要求 `s_light_*.png` / `draft_light_*.png`，
  但 `output/shots` 里一张都没有、也没入过库，所以这条锁从建立起就永远 10 红、没人跑。
  它不是本批引入的问题；本批只把它记下来（TODO-12），不假装它绿。
- **七屏弹层的浅色档**：本批新纳的七屏只有深色成对证据，`TAGS_LIGHT` 仍是设置九屏。

## 用法

```
python tools/check_phone_cover.py     # 稿里有几屏、表里几行、归属合法、assert 都在 TAGS 里
python tools/parity/gate_phone.py check
```

改稿增删屏时：先在本表补一行（或删一行），再跑 `check_phone_cover` —— 两边对不上就红。

## 浅色九屏（TODO-12，3.0.2 补上）

`check-light` 要的 `s_light_*.png` / `draft_light_*.png` 以前一张没有，这条锁从建立起
就永远红。3.0.2 把它接成与深色同一套采集器，只换两件事：

- **机侧走真路径**：`adb shell cmd uimode night no`，app 默认档 `phone_look=system`
  自己就变浅——不去 `run-as` 改 prefs（那等于绕过判据，改完还得靠重启才生效）。
  `capture_phone_screens.py --light` 采完把原夜模式设回去，否则下一轮深色采集会
  在浅色系统上跑。
- **稿侧**：同一组锚点加 `light` 参数重渲染，出 `draft_light_<tag>.png`。

**明暗读数进判据**（本轮新增）：哈希只能证明「图和清单是同一张」，证明不了
「这张是深色」。现场就抓到过：`cmd uimode night` 一直是 `no`，连续几轮采到的
`s_*.png` 号称深色、实际全是白底浅色（整图平均亮度 241–246），25 屏成对证据照样全绿。
现在判据是**亮像素（>200）占比**——深度出图 1948×4800 里 `scr` 只占左上 824×1830，
整图平均亮度会被渲染画布底色拉平（浅稿 57 / 深稿 20，几乎分不开），占比是 0.167 / 0.002：

| 侧 | 深色 | 浅色 | 实测 |
|---|---|---|---|
| 稿侧 `draft_*` | ≤0.02 | ≥0.10 | 0.002 / 0.167 |
| 机侧 `s_*` | ≤0.05 | ≥0.80 | 0.013 / 0.982 |

反证：把 `draft_light_dir.png` 冒充 `draft_dir.png` → `check` 立刻 1 红。

