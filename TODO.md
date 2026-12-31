# GazeReel · 唯一待办清单

**真身就是本文件。** `docs/plan-2.10.md` 是 2.9.x 时期的旧待办页，其条目已全部落地或失效，
**只作历史**，不再往里加条；新条目一律加到这里。

规则：条目只增不删；每条必须有出口判据；状态只取 `待开工 / 进行中 / 待验收 / 已完成 / 挂账`；
开工、中途新增、收尾都要更新本表；同一批内的小改动合成一批做完，不按条拆批。

---

## 状态行

待办 21 · 进行中 0 · 待验收 3 · 已完成 17 · 挂账 0

---

## 一、先做（直接影响用户当下体感 / 欠账最明显）

| ID | 内容 | 依据（可复核） | 出口判据 | 状态 |
|---|---|---|---|---|
| TODO-01 | 亮度授权出口的「未授权可见性」：手机页未授权时「去允许」用强调色；进 VR 时若仍未授权，VR 内给一次轻提示（**不跳系统设置**，只说明退出后亮度不会自动跟随） | 2.10.6 补的出口在 `SetupActivity.kt` `lumAutoRow`；`VrActivity.restoreAutoBrightnessAfterVr()` 无权限时只写日志 | 机侧两图（未授权 / 已授权）+ 判据：未授权时 VR 内出现该提示、且提示分支里不含任何 `ACTION_*` 跳转 | 已完成 · 2.10.7 |
| TODO-02 | 性能基线：把渲染器常开的 `fps` / 帧均耗时落 `RunLog` 与 `dumpui.json`，建 idle / 播放 / 片库 / 设置页四态基线表，并加一支回归门禁（涨幅 > 20% 红） | `VrRenderer.kt:139` 注释「常开一行：fps、帧均耗时、UI 重绘次数」，`:464` 已有读数；`tools/` 下 33 支门禁无一支测性能；用户报过「CPU 都 100% 了」 | 四态读数写进 `docs/`；门禁对「故意把帧耗时乘 2」必须变红，对现状全绿 | 已完成 · 2.10.7 |

## 二、再做（结构性欠账，一次一批）

| ID | 内容 | 依据（可复核） | 出口判据 | 状态 |
|---|---|---|---|---|
| TODO-03 | VR 字号倍率链统一：现在同一类文字在不同页面落在不同倍率（`stageApply ×0.68` / 复位卡 `×0.8` / 片库 `×1.0`），按「落屏角」（字高 ÷ 距眼距离）反解，让同类文字跨页同角 | `VrType.applyScale`（50–200 区间）+ 各处手写倍率；用户已就字号提过四轮、至今无版本被认可 | 正文 / 标题 / 说明三类文字在四个页面的落屏角差 ≤ 10%，判据进 `check_format_and_view.py` | 已完成 · 2.10.9（两族统一到 `UiGrid.STAGE = DS × 0.96 = 0.768`：舞台族走 `stageApply`，六个画布直绘层 30 处字号改走新增的 `VrType.canvas()`；族间差 47% → 30% → **0%**，BODY 28 两族都是 1.89°。判据 54 项在 `tools/check_type_angle.py`，口径页 `docs/design/type-angle.md`；直绘六层比 2.10.8 小 23%，按用户 2026-12-26 的「我需要统一」执行） |
| TODO-07 | 片库令牌类的字号档不生效：`LIB_FS_NAV/CHROME/HEADLINE/SECTION/HINT` 是 `val`，类初始化时把 `VrType.BODY` 等快照走一次，之后 `applyScale` 改令牌它们不变 —— 用户拨字号档时片库导航/分区标题/空态不动 | `VrUiLayer.kt:281-285`（原 `private val LIB_FS_NAV = VrType.BODY`）；`VrType` 从 2.9.6 起是每帧 `var` | 五个名字改成 `get()`（每帧读当前令牌）；判据断言源码里不再有 `= VrType.` 的取值形态 | 已完成 · 2.10.8（五个全改 `get()`；判据 10 条双向断言） |
| TODO-04 | 对账缺口收口：4 份稿仍标「未核对」（`lib-photo` / `lib-placeholder` / `library-views` / `posture`），`phone-ui.html` 27 屏只守了 9 屏 | `docs/design/DRAFT-STATUS.md:50/51/55/57`、`:38`；`tools/parity/gate_phone.py` 采集 9 屏 | `DRAFT-STATUS` 里「未核对」计数 = 0；`gate_phone.py` 采集屏数 9 → 27 且全绿 | 已完成 · 已拆为 TODO-08…13（2026-12-26 实测：`phone-ui.html` 共 31 个 cap；有验收通道的屏已由 TODO-08 纳管，剩下的是实现缺口与另开通道的活，故全部拆成子条：08 成对证据扩容（3.0.0 已发）/ 09 首页四态缺形态 / 10 更新页四屏通道 / 11 横屏四屏对稿 / 12 浅色九屏 / 13 四份 VR 稿未核对） |

| TODO-08 | 对账缺口 A 段（本批 3.0.0）：把有验收通道的八屏（A 首屏主态 / E 添加片库 / F 局域网设备 / G 手动输入地址 / H 选择文件夹 / I 片库详情 / J 删除确认 / U 局域网未发现）纳进 `gate_phone` 成对证据；修 `render_phone_cell.py` 锚点重名（稿里「T2 横屏设置」用了 `<!-- X -->`，与「X 更新·镜像展开」撞名，按首现定位会渲染错屏）；产出 31 个 cap 的逐屏归属表 | `SetupActivity.debugOpenPage`（`picker`/`lan:mock:scan`/`lan:empty`/`manual`/`dialog:folder`/`edit`/`dialog:delete`）；`phone-ui.html` 锚点序列实测 31 个、`X` 出现两次 | 成对证据 9 → 17 屏全绿；每个 cap 在 `docs/design/parity-phone-27.md` 有一行归属（assert / stage / gap） | 已完成 · 3.0.0（成对证据 9 → 17 屏全绿；新增 `capture_phone_direct.py` 八屏直链采集与 `dialog:delete` 通道；`render_phone_cell` 支持 `X#2` 修掉稿里锚点重名；新增 `check_phone_cover.py` 10 项，反证改标签 → 3 红、复原即绿；逐屏结论 assert 17 / stage 2 / gap 12 落在 `docs/design/parity-phone-27.md`；`gate_phone` / `structure` / `controls` 三支同时列进 release 门禁链，此前它们只在人记得时手工跑） |
| TODO-09 | 首页四态缺形态：B「还没有片库」空态卡、C 52dp 重扫状态条（含「停止」与卡片同步变色）、D「连接失败 / 无响应 / 重试」错误条、Y 空片库卡的动作位——稿里有、代码里没有对应文案与渲染 | 稿 A/B/C/D/Y 区块；`strings.xml` 无「还没有片库 / 连接失败 / 无响应 / 重试」，`renderSources()` 2.7.3 明确「空库不再往列表里塞一行」与稿 B 现在的空态卡相反 | 四屏机侧图与稿一致，或按 `[稿→码]` 先改稿再改码，差异条数归零 || 已完成 · 3.0.2（`b_home_empty`/`c_home_scan`/`d_home_fail`/`y_home_emptylib` 四屏成对入库，gate_phone 25 屏绿） |
| TODO-10 | 更新页四屏：V 有新版 / W 下载中 / X 镜像展开 / AA 自定义地址——`-e page update` 只走真实检查，四态需补验收通道后再对稿 | `SetupActivity.setUpdate()` 状态机（AVAILABLE/DOWNLOADING + `offeredUpdate`/`updatePercent`）；`debugOpenPage` 目前只有 `update` 一个值 | 四屏可一条命令直达并成对入库 || 已完成 · 3.0.2（`v_upd_avail`/`w_upd_dl`/`x_upd_mirror`/`aa_upd_mirror_open` 四屏成对入库；下载中改可暂停） |
| TODO-11 | 横屏四屏：T 横屏首屏 / T2 横屏·状态在顶栏 / T3 横屏空库 / T2 横屏设置——现在只有结构判据（`capture_landscape.py` + `check_landscape_fit.py`），没有像素对稿 | `capture_landscape.py` 头注「横屏没有稿」；稿里 4 个 `scr.land` 区块 | 四屏成对证据入库，横屏判据从结构升级为对稿 || 已完成 · 3.0.2（8 页横屏料 0 红 + 稿侧四块渲染 1800×824 + `check_landscape_parity.py` 4 块 0 红、稿机比例差 1.7%） |
| TODO-12 | 浅色九屏从来没采过：`gate_phone.py check-light` 要求 `s_light_*.png` / `draft_light_*.png`，但 `output/shots` 里一张都没有、也没入过库，这条锁从建立起就永远红、没人跑 | `gate_phone.py cmd_check_light`；`git ls-files output/shots` 无任何 `*light*` 文件 | 采齐浅色九屏（设置切浅色 + 逐屏采集 + 稿侧 light 渲染）后 `check-light` 真绿，并把它加进 release 门禁链 || 已完成 · 3.0.2（`capture_phone_screens.py --light` 走系统夜模式真路径采齐九屏；`refresh-light` 一条命令出机侧 9 张 + 稿侧 9 张；`check-light` 全绿；新增亮像素占比判据） |
| TODO-13 | 四份 VR 稿仍标「未核对」（`lib-photo` / `lib-placeholder` / `library-views` / `posture`）：代码里找不到按名引用，要么补引用与对账，要么按 `[稿→码]` 改稿 | `DRAFT-STATUS.md:50/51/55/57`；`check_draft_direction.py` 只校验每份稿有一行，不校验那一行写的是「已核对」 | 四行不再出现「未核对」，每份有逐项读数（对稿文档 §一/§二 那样的形态） || 已完成 · 3.0.2（四行改「已核对」并给逐项读数与代码坐标；顺带订正缩略图裁剪 12→9） |
| TODO-14 | 真机观感确认（2.10.10 / 3.0.1 的证据链缺口）：退出 VR 不白闪、浮条进出不再一帧跳一档、浮条在场时进度条不出现又回来——这三条都只在模拟器用**时序与逐帧采样**证明过。模拟器没有真实背光、没有真实凝视命中，观感本身证明不了 | 2.10.10 的 `screen_brightness_mode` 回读 3/3、3.0.1 的 30ms 一格逐帧样本，都是间接证据；`probe_perf.py` 的真机性能基线也还缺 | 用户在真机上跑一遍这四条（退出不掉亮/跟随环境光、浮条进出不闪、浮条不被进度条干扰、真机 fps 基线一条）并给「可以 / 还有 X」；有一条不过就转成具体条目 | 待验收 |
| TODO-15 | 逐帧判据只有手工通道：`check_peek_timing.py` 的 8 项运行时判据要 `--log` 传入样本，而 `release.sh` 用通配跑 `tools/check_*.py`、不带参数 → 发版链只守得住静态那 30 项，逐帧那 8 项还是「人记得才跑」 | `tools/release.sh:113` 的 `for f in tools/check_*.py`；本批采的样本在 `%TEMP%` 里随手删了，没有入库 | 采一段合规样本存进仓库（如 `tools/fixtures/peek-timing.txt`）并在无参数时默认读它、缺文件才跳过，同时反证「把样本改坏必须变红」 || 已完成 · 3.0.2（`tools/fixtures/peek-timing.txt` 入库 2 段 44 帧；无参数默认读它；反证改坏一帧 → FAIL） |

| TODO-16 | 手机端明暗两档只有哈希判据，没有明暗判据：`cmd uimode night` 一直是 no，连续几轮采到的 `s_*.png`（号称深色）实际全是白底浅色（整图平均亮度 241–246），25 屏「深色成对证据」照样全绿 | `gate_phone.py check` 只比 sha256；`adb shell cmd uimode night` = no | 明暗读数进判据：深色稿亮像素 ≤0.02 / 深色机 ≤0.05，浅色稿 ≥0.10 / 浅色机 ≥0.80，并把深色 25 屏在夜模式 yes 下重采 | 已完成 · 3.0.2（重采后 `s_dir` 亮像素 0.013、`s_light_dir` 0.982；把浅色稿冒充深色 → check 1 红） |
| TODO-17 | 退出 VR 后亮度交接仍不生效：真机已授权「亮度跟随环境光」（`WRITE_SETTINGS`），退出后屏幕还停在 VR 那档，仍要手动捅一下系统自动亮度才跟环境光；现实现 `手动 → 90ms → 自动` 两下写完之后直接宣告成功，既没读回、也没等面板真的换值，OEM 把两次同值写合并或延迟采样时用户看到的就是「没反应」 | `SystemBrightness.restoreAutoMode()` 返回 Boolean 即 true 即成功；`VrActivity` 固定 260ms 遮挡，不校验落位 | 退出后 3s 内日志给出「切换前读数 → 切换后读数」；未落位必须明说；「系统自动亮度未开」单列一态（手机页那行给读数）；`check_exit_brightness.py` 覆盖新结构 | 待验收 · 3.0.3（日志实测：`已切回自动（模式回读 OK），2021ms 内亮度值未变 120→120`） |
| TODO-18 | 真机 fps 基线未入档：用户 3.0.3 反馈里给了 4 段 `[perf]` 读数（81.1 / 60.3 / 60.5 / 60.3，末段准星 121/302 帧＝跟手掉到 40%），此前没有基线文档可比 | 用户 2026-12-27 真机日志；`tools/fixtures/` 只有 peek 逐帧样本，无 perf 基线 | 建 `tools/fixtures/perf-baseline.txt` 收这两类读数（满帧 / 半帧）+ 判据：重绘≤199、画≤11.3ms、传≤4.3ms、准星命中率≥95%（末段 40% 记为已知劣化并写明成因） | 待开工 |
| TODO-19 | 电影海报部分能显示、部分不能：① 抽帧把 `PLANE_2D/...` 误判非 2D 而拒抽（`startsWith("2D")`）；② SD 卡目录 `poster.jpg` 因 `relDirOf` 剥不出相对路径退到 `File.listFiles()` 落空；③ 网络无扩展名 URL `substringBeforeLast('.')` 截到 IP 点、编码 stem 对不上解码 `.nfo`、目录判定漏扩展名且不排除 sample/trailer；④ DLNA 不读 `<upnp:albumArtURI>` 只能靠猜同名 `.jpg`；⑤ `trimFiles()` 按 200 张删仍被 DB `poster_path` 引用的海报文件；⑥ 竖版真海报被 `centerCrop` 裁成 16:9 横条；⑦ 补图只在冷启动跑一次，进 VR 打断后不续、图片权限缺时没补申请；⑧ 黑场判定只看 `avg<24` 把黑底亮网格/夜景灯光帧误杀；⑨ DLNA 无扩展名流 `<res>` 被 `MediaIndexer` 按扩展名整批漏掉不入库；⑩ 封面换代不清旧代退避账导致新代号首次失败即排 24h | `PosterRepository.kt`；`PosterRules.kt`；`MediaIndexer.kt`；`NetworkSources.kt`；`PosterRetryStore.kt`；`db/Entities.kt`/`AppDatabase.kt`（v5→v6 `art_url` 列迁移）；`ui/SetupActivity.kt` | JUnit `PosterLogicTest` 5/5 绿 + `tools/check_poster_pipeline.py` 15/15 绿、9/9 反证变红 + `check_format_and_view.py` 322/322 绿；模拟器分区存储（MANAGE_EXTERNAL_STORAGE=deny）9 项实测全中：2:3 红海报 320×480 mean(210,32,32)、带 sample 目录绿海报 320×480 mean(32,176,63)、PLANE_2D 与暗网格抽帧 `_g8r_` 320×180、DLNA albumArtURI 蓝海报 320×480 mean(26,64,207)、无扩展名 DLNA 三条全入库、无海报对照诚实 `_g8c_`；v5→v6 迁移 `play_progress` 2→2 未丢；发布 3.0.4 | 待验收 · 3.0.4 |
| TODO-20 | 已刮削电影（文件夹里有海报图片）同一库内部分显示、部分只出兜底色块：① 本地 `isMovieFolder` 只认 `正片数==1` 且 `BAD_SIBLING` 不含中文「预告/片花/花絮/特典」，多一个 `预告片.mp4` 或剪辑版就不认目录 `poster.jpg`；MediaStore 视频计数只查主卷 `EXTERNAL_CONTENT_URI`；② 网络 `FOLDER_POSTERS` 只有 `.jpg` 三个名（`poster.png`/`.webp` 不取），不试 `<目录名>-poster`，不读 `.nfo` 里 `<thumb>` 写的海报名；③ 网络先列目录才肯取 `poster.jpg`，列目录失败/部分为空时直接放弃直探；④ 图片解码无 `inSampleSize` 采样且候选循环内未单条 `runCatching` | 3.0.4 官方包模拟器分区存储（`MANAGE_EXTERNAL_STORAGE=deny`）+ 本地多形态刮削目录 + 5 个 WebDAV 刮削源 E2E：8 例仅 2 例过（标准 `poster.jpg` 与同名 `FilmH-poster.jpg` 通过；中文预告片伴生、双剪辑版伴生、`poster.png`、WebDAV 中文预告片、目录名海报、nfo `<thumb>` 6 例全部落成 `_g8c_` 色块图）。代码走查 `PosterRepository.kt:408-475/611-753`、`PosterRules.kt:18-20`；实测 Android 15 无所有文件权限时 `.nfo` 不在 `MediaStore.Files` 可见（本地不依赖读 `.nfo`，靠标准海报名+目录判据） | JUnit `PosterLogicTest` 扩充全绿；`check_poster_pipeline.py` 新增断言与反证全绿；同一 8 例模拟器 E2E 在 3.0.5 官方包上 8/8 命中对应颜色海报（`_g9r_` 而非 `_g9c_`）；发布 3.0.5（已完成实测读数：官方 3.0.5 包 versionCode=300059000 模拟器分区存储 deny 下 8/8 通过、全部命中预期颜色 _g9r_ 真海报；开发包基线前 2/8 → 修复后 8/8；启动补图本地非 g9 旧条目实测自动刷回 _g9r_；JUnit PosterLogicTest 10/10、全量 48/48；check_poster_pipeline.py 19/19 与反证 14/14 变红；提交 7cb40ab、tag 3.0.5，更新通道自检通过） | 已完成 |

| TODO-21 | 扫片库速度慢 + 手机主界面扫片库状态有时一条有时两条（及多片源同时扫可选评估）：① `scanOnce` 同步跑完 `updatePosters`（串行拉网络海报/本地抽帧）才结束扫描，进度停在 N/N；海报抓取无目录级列表/图片缓存（同目录 N 部重复 PROPFIND 与下载），HTML 兜底列表不含图导致列表命中仍再发最多 20 条盲探，死源/慢源每个盲探吃满 connect 5s/read 8s 超时；② `rescan` 同时调 `setBusy(true)`（点亮顶部 `statusBar`）与 `homeScanJob`（点亮列表 `scanStrip`），失败时顶部 ERR 与列表错误条并存，而 `saveNew` 等只走顶部 `statusBar`（1 条），预览屏 `c_home_scan` 又不走 `setBusy`（所以门禁截图 1 条、真机 2 条）；`stopScan` 后顶部停在「正在处理…」；`rescan` 在已有扫描运行时静默 return 吞掉点击 | 代码走查 `MediaIndexer.kt:251-360`、`PosterRepository.kt:135-216/645-808`、`SetupActivity.kt:2412-2451/6335-6411/6749-6911`、`phone-ui.html` 稿 C L505-527「进行中的事只占一条 52dp 状态条」 | 首页任何入口扫描/失败/停止同屏状态条数 ≤ 1（真机 uiautomator 计数取证），预览屏对稿不回归；本地与 WebDAV 同规模片库扫描入库耗时、WebDAV 请求数相对 3.0.5 基线显著下降并有前后读数；扫描运行中点击其它片源不再静默丢弃（排队自动接续）；门禁全绿并走官方链发版 | 已完成 · 3.0.6（扫描与海报刷新解耦：`MediaIndexer.scan` 默认 `includePosters=false`，首页只等入库，海报由 `launchHomePosters` 后台按源去重补齐，全局 `posterMutex` 串行；`PosterRepository` 增 `RefreshSession` 目录列表/图片字节/nfo/本地目录缓存 + 权威空列表不再盲探 + 主机连续 2 次传输失败熔断；`HttpDirectoryScanner.list(includeExtras=true)` 带图/`.nfo` 条目。首页单条状态条：`rescan`/`saveNew`/`saveEdit`/`addLocalVideos`/`addDlnaServer` 统一走 `enqueueHomeScan`→`startNextHomeScan`，只画 `scanStrip` 不点亮 `statusBar`，`applyStatus`/`renderSources` 双保险隐藏顶部；`stopScan` 清队列并复位；单执行串行队列自动接续（同源去重、排队卡副行「正在准备」，不做多源并发：稿 C 只允许一条 52dp 状态条且手机网络/IO 并发互相拖慢）。实测（模拟器同一协议 A/B）：3.0.5 WebDAV 20 部无海报重扫 DB 入库 2.46s 但扫描条 200s 不消、顶部已报完成+列表仍在扫=同屏 2 条且残留，PROPFIND 21 次 / GET 404 400 次，停止后顶部仍「正在处理…」，扫描中点第二源被吞；3.0.6：WebDAV 20 部入库 2.88s / 列表条 3.48s 消失、PROPFIND 2 次 / GET 404 0 次，本地 78 部 2.61s / 3.21s 消失，慢源扫描中同屏仅 1 条（仅 stripTitle「正在重新扫描 BenchSlow」、statusTitle 0），失败/停止后 0 条且无「正在处理…」，扫描中点第二源入队自动接续执行。JUnit 49/49、`check_poster_pipeline.py` 24/24 + `--self-test` 19 条反证全红；`gate_phone.py refresh` 深色 25 屏 + `refresh-light` 浅色 9 屏全绿并刷新 `code_fp`，全量静态门禁 0 红） |

## 三、记账（已知、有价值，但优先级低于上面）
| ID | 内容 | 依据（可复核） | 出口判据 | 状态 |
|---|---|---|---|---|
| TODO-05 | 退出 VR 的亮度 toggle 会让屏幕闪一下：`restoreAutoMode()` 写「手动 → 自动」，两次写值必然带动一次面板跳变。改成先判断「当前面板亮度与种子值差 > 阈值」才 toggle，否则直接交给系统 | `SystemBrightness.restoreAutoMode()`（`Thread.sleep(90)` 段）；调用点在 `VrActivity.onStop` 已避开 `onPause` | 机侧连续帧无可见白闪（退出 VR 录屏 3 次）；功能回读仍为「已恢复自动」 | 已完成 · 2.10.10（不删 toggle、换顺序：`onPause` 先起 toggle 再押后 260ms 撤覆盖，把两跳压在窗口覆盖底下。机侧 3/3 次「自动亮度 → 已重新触发」早于「窗口亮度 → 交还系统」149/162/237ms，2.10.9 对照包是同向晚 968ms；`screen_brightness_mode` 3/3 = 1。模拟器无真实背光，录屏看不出面板亮度，故以时序 + 模式回读取证。判据 `tools/check_exit_brightness.py` 26 项 + 反证） |
| TODO-06 | 浮条让位时序复核（本批 3.0.1）：根因不是曲线，而是**缓动没人逐帧推进** —— `animating()` 只覆盖凝视与落值浮条，`peekA` 从未挂进去，实测 200ms 退场只被画两三帧（采样间隔 1050ms），屏幕上是「透明度一帧跳一档」。修法：`animating()` 认 `peekA/progressA` 与两个窗口；让位改**同帧硬置零**（收的 60ms 一试行就出双实影 1.0），只有接手走 80ms 三段 ease-out；新增 `peektrace` 逐帧采样（攒内存、一次落盘） | `VrUiLayer.kt` `animating()`；`peekShown = suppress \|\| visible \|\| peekA > 0.30f`；`drawConsole` 两处 `if (!peekShown)` 改 `if (progressA > 0.004f)` + `saveLayerAlpha` | 机侧逐帧：`max(peekA × progressA) ≤ 0.10`、浮条在场帧进度条恒 0（让位同帧）、接手 ≤200ms 且采到中间值（不是硬切）、浮条归零后 ≤200ms 进度条 ≥0.98；判据 `tools/check_peek_timing.py` 带 selftest 反证 | 已完成 · 3.0.1（提交 `c768641` + `a467bb0`，tag `v3.0.1`，Release apk 36,273,430 B / sha256 `9a05cd89…e6debd`；机侧逐帧读数：双实影 `max(a×p)` **0.006**（旧 1.000）、浮条在场帧 `p` 恒 0.000、退场 161ms 走完 5 个中间帧（`1.000→0.614→0.343→0.166→0.047→0.007`）、接手 61ms 采到 0.797 / 0.993；判据 `check_peek_timing.py` 静态 30 项 + 运行时 8 项 + selftest 通过；`check_format_and_view.py` 里钉旧表达式的那条同步改口径） |

---

## 四、已定不做

- 片库卡片 / 海报 / 列表内部字号（用户已定不动）；
- 手机 APP 界面字号（用户已定不动）；
- alpha 通道（维护期只发 patch 正式版）。

