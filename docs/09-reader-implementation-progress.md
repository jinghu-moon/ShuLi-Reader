# 09 · 阅读器重构执行进度与恢复记录

更新时间：2027-01-01。
任务清单唯一来源：[08 · TDD 任务计划](08-reader-tdd-plan.md)；验证证据汇总：[02 · 前后验证](02-reading-experience-validation.md)。

## 当前状态

- **当前阶段**：阶段 3（断行、装页、进度与阅读视图）
- **当前任务**：阶段 4 验收全部通过（Q01–Q05、T01–T04、O01–O02 共 15 项；全量门禁、严格门禁记录、46 类 57 项真机累计回归均已完成）；正在提交本阶段改动、推送 `origin/main` 并核对远端，随后进入阶段 5
- **最后完成**：阶段 4 验收（JVM 350 项/8 历史跳过/0 失败；严格 `--v3` 8 项中 7 失 1 过并如实记录；真机 46 类 57 项全部 OK；阶段 4 提交哈希待下阶段 09 登记）
- **最后代码提交**：`1e96db21973db218d6955237d6e5ab58fc0c82a1`（阶段 3），已推送 `origin/main` 并核对远端一致
- **工作区**：阶段 4 新增 `WindowSearch.kt`/`WindowSearchTest.kt`/`SentenceCursor.kt`/`SentenceCursorTest.kt`/`ProjectionSearch.kt`/`SearchHost.kt`/`ProjectionSearchTest.kt`/`TtsFollowSession.kt`/`TtsFollowHost.kt`/`TtsFollowSessionTest.kt`/`SearchStream.kt`/`SearchStreamHost.kt`/`SearchStreamTest.kt`/`TtsInterruptionSession.kt`/`TtsInterruptionHost.kt`/`TtsInterruptionSessionTest.kt`/`AutoReadClock.kt`/`AutoReadHost.kt`/`AutoReadClockTest.kt`/`ReaderSelectionSession.kt`/`SelectionHost.kt`/`SelectionSessionTest.kt`/`BookmarkSession.kt`/`BookmarkHost.kt`/`BookmarkSessionTest.kt`/`data/TxtExport.kt`/`ui/reader/TxtExportHost.kt`/`TxtExportGoldenTest.kt`/`ConsumerReadAudit.kt`/`ConsumerReadBudgetTest.kt`/`androidTest/.../ProjectionSearchDeviceTest.kt`/`androidTest/.../PlaybackDeviceTest.kt`/`androidTest/.../SearchStreamDeviceTest.kt`/`androidTest/.../TtsInterruptionDeviceTest.kt`/`androidTest/.../AutoReadClockDeviceTest.kt`/`androidTest/.../SelectionDeviceTest.kt`/`androidTest/.../BookmarkDeviceTest.kt`/`androidTest/.../TxtExportDeviceTest.kt`/`androidTest/.../ConsumerReadBudgetDeviceTest.kt` 与 02/08/09 修改待阶段 4 验收后提交；阶段 0–3 已提交推送（阶段 3 提交 `1e96db2`）；仅用户修改的 `AGENT_EXECUTION.md`、`docs/README.md` 与新增 `docs/agent-execution-rules.md` 保持不动

## 第 7 轮进展记录（2027-01-02）

- **本轮完成并已记录证据**：O02 只读消费者普查（J+D+P，最小桩红灯→实现绿→整章摘要负对照→恢复；真机 `ConsumerReadBudgetDeviceTest` 对真实 `.slb3` 文件审计 `OK (1 test)`）。02/08/09 已同步，阶段 4 工作区未提交。
- **阶段 4 当前状态**：Q01–Q05、T01–T04、O01–O02 全部实现并各有任务级证据（具体归档见下表与 02）；**进入阶段 4 阶段验收**：需运行全量门禁（`python tools/check_reader.py`）、阶段 4 全部新设备套件与阶段 0–3 累计设备回归、按 01 §2 核对旧 v2 整章调用点仍为 9 文件 28 处（留 R02 清零）、更新 08/02/09 阶段验收记录，仅提交本阶段文件、推送并核对远端，然后进入阶段 5。
- **阶段 4 设备套件（新增 9 类）**：ProjectionSearchDeviceTest、PlaybackDeviceTest、SearchStreamDeviceTest、TtsInterruptionDeviceTest、AutoReadClockDeviceTest、SelectionDeviceTest、BookmarkDeviceTest、TxtExportDeviceTest、ConsumerReadBudgetDeviceTest；另需累计复跑阶段 0–3 的既有设备套件。
- **验收注意**：严格门禁 `--v3` 当前仍预期为 8 项 v3 历史红灯（阶段 6 R01 才转绿）；运行真机测试前应确认测试机已唤醒解锁（用户已授权），避免宿主 Activity 被锁屏暂停导致 `host activity RESUMED` 失败。环境限制：`vercel-token-pass` 不在当前子 Agent 可选模型设置内，本轮继续由主 Agent 接管。
- **本轮结束原因**：完成 O02 并保存进度后接近本轮上下文上限，目标保持 active，下一轮自动接续阶段 4 验收；未执行阶段提交或推送。

## 第 6 轮进展记录（2027-01-02）

- **本轮完成并已记录证据**：O01 原文与阅读版导出（J+D，空输出流桩断言红灯→首轮实现绿→正文叠缩进负对照→恢复；真机 `TxtExportDeviceTest` 在设备解锁后 `OK (1 test)`）。02/08/09 已同步，阶段 4 工作区未提交。
- **阶段 4 当前状态**：Q01–Q05、T01–T04、O01 已完成；**仅剩 O02 只读消费者普查**。阶段 4 全部完成后才执行阶段验收、提交、推送与远端核对。
- **下一轮首选**：O02 只读消费者普查（J+D+P，`allReadOnlyConsumersUseRanges`，前置 O01、Q03、Q05、T03、T04 已满足）。按 TDD 先写失败测试：在搜索摘要（Q02/Q03）、全书抽样与标题补名（C07 补名/抽样）、朗读（T01/T02 句子游标输入）、选区（Q04）、重分章（C05/C06/结构草稿）、批量导出（O01 导出）等只读路径放置“拒绝整章请求”的计数读端；绿：逐个替换 `readChapter`/`readChapterInto`/隐式整章 String 拼接，标题快照走目录索引，抽样只读选定窗口，流式顺序扫描允许读完整本但保留内存不随章长增长，记录每入口最大请求、总读取量、取消时延；重构：对照 01 §2 调用点清单逐项登记，新增 `ConsumerReadBudgetTest`（JVM）与真机消费者测试，负对照后恢复并更新 02/08/09。
- **之后（阶段 4 验收）**：`python tools/check_reader.py`（含文档/工具/夹具/JVM 全量）、严格门禁当前预期仍为 8 项 v3 历史红灯（阶段 6 R01 才转绿，按规则记录不掩盖）、阶段 4 全部设备测试套件复跑（ProjectionSearch/Playback/SearchStream/TtsInterruption/AutoReadClock/Selection/Bookmark/TxtExport 及阶段回归），全部通过后更新 08 阶段 4 完成记录、02 阶段 4 验收段落、09 提交记录，仅提交本阶段相关文件并推送 `origin/main`、核对远端一致，然后进入阶段 5（E/B）。
- **设备说明**：本轮多次真机测试因测试机锁屏/回桌面导致宿主 Activity 到达 RESUMED 后立即被系统暂停而失败于 `host activity RESUMED`；用户已授权在需要时唤醒解锁测试机（密码不写入仓库文档）。真机运行前应确认设备处于解锁前台状态。
- **模型路由**：与第 1–5 轮相同，`vercel-token-pass` 仍不在当前子 Agent 可选模型设置内，按规则由主 Agent 接管，未使用其他提供方子 Agent。
- **本轮结束原因**：完成 O01 并保存进度后接近本轮上下文上限，目标保持 active，下一轮自动接续；未执行阶段提交或推送。

## 第 5 轮进展记录（2027-01-02）

- **本轮完成并已记录证据**：Q05 书签增删和定位（D+J，最小桩红灯→首轮实现绿→只点亮首行起点的负对照→恢复；真机 `BookmarkDeviceTest` 用真实 SQLite 持久化 + Compose 宿主首轮 `OK (1 test)`）。02/08/09 已同步，阶段 4 工作区未提交。
- **阶段 4 当前状态**：Q01–Q05、T01–T04 已完成；O01、O02 未完成。阶段 4 全部完成后才执行阶段验收、提交、推送与远端核对。
- **下一轮首选**：O01 原文与阅读版导出（J+D，`exportSnapshotIsByteStable`，前置 Q04、S04、C04 已满足）。按 TDD 先写失败测试：含真实标题、虚拟分节、作者附言、双空行、混合缩进和目标编码不可表示字符；固定同一不可变版本分别输出语义原文与阅读版，控制标题不缩进、正文两格、LF 或 CRLF，编码失败按既有策略完整回退 UTF-8，逐字节对照黄金文件；导出执行中重分章不混版；导出不插入虚拟标题；无原始字节时不承诺字节复原。入口为 `BookReader`/导出消费者与 `TextContentFile`/`TextSnapshot` 范围读（S01/S02/S04）、`BasicReadingFormatter`/`OriginalTextNormalizer`（F02/I03）、`TocFallback` 虚拟节（C04），新增 `TxtExportGoldenTest` 与真机导出测试；负对照后恢复并更新 02/08/09。
- **之后**：O02 只读消费者普查（J+D+P，`allReadOnlyConsumersUseRanges`，前置 O01、Q03、Q05、T03、T04 全部满足后），完成后运行阶段 4 全量 JVM/工具/文档门禁、阶段 4 全部设备回归，再按第十一节提交推送并核对远端，然后进入阶段 5（E/B）。
- **模型路由**：与第 1–4 轮相同，`vercel-token-pass` 仍不在当前子 Agent 可选模型设置内，按规则由主 Agent 接管，未使用其他提供方子 Agent。
- **本轮结束原因**：完成 Q05 并保存进度后接近本轮上下文上限，目标保持 active，下一轮自动接续；未执行阶段提交或推送。

## 第 4 轮进展记录（2027-01-02）

- **本轮完成并已记录证据**：Q04 跨页选区（D + 追加 JVM 选区模型测试，最小桩红灯→首轮实现绿→错误方向提交负对照→恢复；真机 `SelectionDeviceTest` 使用真实 `android.graphics.Paint` 字形宽度，首轮 `OK (1 test)`）。02/08/09 已同步，阶段 4 工作区未提交。
- **阶段 4 当前状态**：Q01、Q02、Q03、Q04、T01、T02、T03、T04 已完成；Q05、O01、O02 未完成。阶段 4 全部完成后才执行阶段验收、提交、推送与远端核对。
- **下一轮首选**：Q05 书签增删和定位（D+J，`bookmarkWithinVisibleRangeLightsUp`，前置 Q04、N05 已满足）。按 TDD 先写失败测试：同页第 41 字之后设书签，改字号后书签仍亮；同屏两个书签分别删除不错删；优先采用明确选区，否则取可见首行；按页源范围/可见行判定高亮；真实保存、重开、过滤与重分章后定位；分页与滚动跳回同一句；正文重复不确定时要求核对；复用 `ContentMetadataStore`/`ContentBookmark`/S05 位置（修订+绝对偏移）与 F04 映射，新增 JVM+真机 `BookmarkDeviceTest`，负对照后恢复并更新 02/08/09。
- **另一可开工项**：O01 原文与阅读版导出（J+D，`exportSnapshotIsByteStable`，前置 Q04、S04、C04 已满足）：固定同一不可变版本分别输出语义原文与阅读版，标题不缩进、正文两格、LF/CRLF、编码不可表示时按既有策略完整回退 UTF-8，逐字节对照黄金文件，导出中重分章不混版，虚拟标题不进入导出，无原始字节时不承诺字节复原；新增 `TxtExportGoldenTest` 与真机导出测试。O02 只读消费者普查待 Q05、O01 完成后进行（前置 O01、Q03、Q05、T03、T04）。
- **模型路由**：与第 1–3 轮相同，`vercel-token-pass` 仍不在当前子 Agent 可选模型设置内，按规则由主 Agent 接管，未使用其他提供方子 Agent。
- **本轮结束原因**：完成 Q04 并保存进度后接近本轮上下文上限，目标保持 active，下一轮自动接续；未执行阶段提交或推送。

## 第 3 轮进展记录（2027-01-02）

- **本轮完成并已记录证据**：T04 自动阅读时钟（J+D，桩红灯→目标绿→提交计时负对照→恢复；真机 `AutoReadClockDeviceTest` `OK (1 test)`）。02/08/09 已同步，阶段 4 工作区未提交。
- **阶段 4 当前状态**：Q01、Q02、Q03、T01、T02、T03、T04 已完成；Q04、Q05、O01、O02 未完成。阶段 4 全部完成后才执行阶段验收、提交、推送与远端核对。
- **下一轮首选**：Q04 跨页选区（D，`selectionSurvivesPageEdges`，前置 V06、Q02 已满足）。需要真实设备/Compose 宿主与平台字形框测试：分页和滚动双向拖出视口、跨隐藏区域/软断/组合字符的选区延展，复制结果与黄金样本逐字一致；手柄锚定源范围、字形框仅负责命中与高亮，边缘翻页延展；支持原文/显示文本复制、分享与纠错入口；超大选区走导出入口避免整本 String；旋转、退后台、取消后无悬空手柄。按规则先写失败测试（无有效红灯不得算完成），复用 `SourceProjectionMap`（F04）、`ProjectionSearch` 源/显示映射（Q02）、`NewReaderSession`（V06）与 `ContinuousScrollHost`/`ScrollLineGroups`（V03）；新增 JVM 可实现部分与 `SelectionDeviceTest`，负对照后恢复并更新 02/08/09。
- **后续顺序**：Q04 → Q05 书签（D+J，`bookmarkWithinVisibleRangeLightsUp`）与 O01 导出（J+D，`exportSnapshotIsByteStable`）→ O02 只读消费者普查（J+D+P，`allReadOnlyConsumersUseRanges`）→ 阶段 4 验收、提交推送。阶段 5–12（E/B/R/G/U/K/M/X/Y/Z）未开始。
- **模型路由**：与第 1/2 轮相同，`vercel-token-pass` 仍不在当前子 Agent 可选模型设置内，按规则由主 Agent 接管，未使用其他提供方子 Agent。
- **本轮结束原因**：完成 T04 并保存进度后接近本轮上下文上限，目标保持 active，下一轮自动接续；未执行阶段提交或推送。

## 第 2 轮进展记录（2027-01-02）

- **本轮完成并已记录证据**：Q03 全书和跨书结果流（J+D，桩红灯→绿+Q01 回归→取消/失效负对照→恢复；真机 `SearchStreamDeviceTest` 真实 SQLite 书架 `OK (1 test)`）；T03 播放中断和睡眠设置（J+D，桩红灯→绿→单策略负对照→恢复；真机 `TtsInterruptionDeviceTest` `OK (1 test)`）。02/08/09 已同步，阶段 4 工作区未提交。
- **阶段 4 当前状态**：Q01、Q02、Q03、T01、T02、T03 已完成；Q04、Q05、T04、O01、O02 未完成。阶段 4 全部完成后才执行阶段验收、提交、推送与远端核对。
- **下一轮首选**：T04 自动阅读时钟（J+D，`autoReadWaitsForVisibleCommit`，前置 T02、V03 已满足）。按 TDD 先写失败测试（慢预读、不同刷新率、打开菜单、拖动、选字、设置、进入后台不得造成连续跳页；滚动按帧间隔计位移，分页从可见提交后重新计时；朗读跟随与自动阅读互斥），入口复用 `TtsFollowSession`/`NewReaderSession`/`ContinuousScrollSession` 与 `RapidSettingsSession` 思路，新增独立会话与宿主、JVM+真机测试、负对照后恢复并更新 02/08/09。
- **其余候选**：Q04 跨页选区（D，`selectionSurvivesPageEdges`，前置 V06、Q02 已满足）；Q05（待 Q04）、O01（待 Q04）、O02（待 O01/Q03/Q05/T03/T04）。E/B/R/G/U/K/M/X/Y/Z 未开始。
- **模型路由**：与第 1 轮相同，`vercel-token-pass` 仍不在当前子 Agent 可选模型设置内，按规则由主 Agent 接管，未使用其他提供方子 Agent。
- **本轮结束原因**：完成 Q03、T03 并保存进度后接近本轮上下文上限，目标保持 active，下一轮自动接续；未执行阶段提交或推送。

## 本轮续作记录（2027-01-02，第 1 轮结束）

- **本轮完成并已记录证据**：Q02 显示搜索与原文搜索（J+D，JVM 目标/负对照/恢复 + 真机 `ProjectionSearchDeviceTest` `OK (1 test)`）；T02 跟随与手动浏览（J+D，最小桩红灯→目标绿→负对照→恢复 + 真机 `PlaybackDeviceTest` `OK (1 test)`）。02/08/09 已同步，`python tools/check_reader.py --docs-only` 通过（133 个本地链接）。
- **阶段 4 当前状态**：Q01、Q02、T01、T02 已完成（工作区未提交）；Q03、Q04、Q05、T03、T04、O01、O02 未完成。阶段 4 全部完成后才执行阶段验收、提交、推送与远端核对。
- **下一轮首选**：Q03 全书和跨书结果流（J+D，`cancelledSearchCannotPublish`，前置 Q02、S06 已满足）。按 TDD 先写失败测试（2M 章中间改词、切书、锁定隐私书后旧结果晚到；分批发布首个结果与后续命中、按实际扫描量报告进度、取消传播到读窗口、当前章/全书/跨书限域），入口复用 `ContentShelf`/`ShelfSessionBinding`（S06）、`ProjectionSearch`（Q02）、`WindowSearch`（Q01）与 `NewReaderSession`（V06）；新增独立会话/宿主与 JVM/真机测试，负对照后恢复并更新 02/08/09。
- **可并行/顺序候选**：Q04 跨页选区（V06、Q02 已满足，D）、T03 播放中断和睡眠设置（T02 已满足，J+D）、T04 自动阅读时钟（T02、V03 已满足，J+D）；O01 导出待 Q04，Q05 书签待 Q04，O02 只读消费者普查待 O01/Q03/Q05/T03/T04。
- **模型路由说明**：本轮调用 `list_subagent_models(provider="vercel-token-pass")` 返回“provider not allowed by the current subagent model selection setting”，无参数列表仅返回 `xingchen`；按 `docs/agent-execution-rules.md` 第一节无法指定/确认同一模型时由已选对模型的主 Agent 接管，未使用其他提供方的子 Agent。
- **本轮结束原因**：上下文接近本轮可用上限前保存现场，目标保持 active，下一轮自动接续；未执行阶段提交或推送。

## 阶段 0 提交记录

- 提交：`9806377ac6ce57f39fcbdc48532d3c7ec8fcb075`
- 说明：`test(reader): 完成阶段 0 回归基线与测试设施`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/9806377ac6ce57f39fcbdc48532d3c7ec8fcb075>
- 交付：A01–A08 全部实现；46 项工具测试、188 项 JVM 普通门禁、8 项严格红灯、A05/A07/A08 真机测试均归档；A06 10 次/100 次基线归档并记录 30/500 缺口

## N01 提交记录

- 提交：`ab27a4d59c80f2efee9d4725badae08d348a6eff`
- 说明：`feat(reader): 完成 N01 源坐标基础模型`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/ab27a4d59c80f2efee9d4725badae08d348a6eff>
- 证据：`SourceAnchorTest` 4 项；完整 JVM 门禁 192 项、8 skip、0 fail，归档 `build/acceptance/20270101T090652Z-normal`

## A06 基准提交记录

- 提交：`a9e747a1de11f669cc7a390e88c356a10dc86e6b`
- 说明：`test(reader): 完成 A06 真书 30 次与 500 次翻页基准`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/a9e747a1de11f669cc7a390e88c356a10dc86e6b>
- 证据：真书 30 次首屏测量归档 `build/acceptance/a06-benchmark-full-real2`；500 次真实翻页提交 `PageCommitCount=500`，归档 `build/acceptance/a06-pageturn-500-commits`

## N02 提交记录

- 提交：`f1ff112da0f8a2b68c3d2b9c234b1d6c3a050f56`
- 说明：`feat(reader): 完成 N02 同章绝对跳转与请求竞争保护`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/f1ff112da0f8a2b68c3d2b9c234b1d6c3a050f56>
- 证据：JVM 全量门禁 195 项、8 skip、0 fail（`build/acceptance/20270101T110431Z-normal`）；真机分页 `latestSameChapterRequestWins`、滚动 `latestSameChapterRequestWinsInVerticalReader` 各 1 项通过

## N03 提交记录

- 提交：`e0c2fbc9f32b9c762217233745f299f4543ad6d1`
- 说明：`feat(reader): 完成 N03 翻页会话与取消保护`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/e0c2fbc9f32b9c762217233745f299f4543ad6d1>
- 证据：JVM `PageTurnSessionTest` 9 项；全量门禁 204 项、8 skip、0 fail（`build/acceptance/20270101T112013Z-normal`）；真机 `interruptedTurnNeverCommitsTwice` 通过（`build/acceptance/20270101T111937Z-device-ReaderPageTurnDeviceTest`）；N02 分页设备回归通过（`build/acceptance/20270101T112040Z-device-ReaderNavigationDeviceTest`）

## N04 提交记录

- 提交：`9f687b0dcb7345551f103ee06099dfa44f960042`
- 说明：`feat(reader): 完成 N04 跳转预览与回退历史`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/9f687b0dcb7345551f103ee06099dfa44f960042>
- 证据：JVM `ReaderJumpSessionTest` 11 项；全量门禁 215 项、8 skip、0 fail（`build/acceptance/20270101T112649Z-normal`）；真机 `previewDoesNotChangeHistory` 通过（`build/acceptance/20270101T112715Z-device-ReaderJumpPreviewDeviceTest`）；N03 翻页设备回归通过（`build/acceptance/20270101T112615Z-device-ReaderPageTurnDeviceTest`）

## N05 提交记录

- 提交：`426de4b418e562679ec5ed08a2e8c57df6a56c13`
- 说明：`feat(reader): 完成 N05 可见位置持久化与旧保存保护`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/426de4b418e562679ec5ed08a2e8c57df6a56c13>
- 证据：JVM `ReaderProgressSessionTest` 8 项；全量门禁 223 项、8 skip、0 fail（`build/acceptance/20270101T113219Z-normal`）；真机 `lastVisibleWinsAfterRestart` 通过（`build/acceptance/20270101T113151Z-device-ReaderProgressPersistenceDeviceTest`）；N04 设备回归通过（`build/acceptance/20270101T113300Z-device-ReaderJumpPreviewDeviceTest`）

## N06 提交记录

- 提交：`abf4739f1312294fbd91776fd0dddcb04e8a010e`
- 说明：`feat(reader): 完成 N06 可见范围计量与显式完成语义`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/abf4739f1312294fbd91776fd0dddcb04e8a010e>
- 证据：JVM `ReadingSessionLedgerTest` 8 项；全量门禁 231 项、8 skip、0 fail（`build/acceptance/20270101T114243Z-normal`）；真机 `jumpsDoNotInflateReading` 通过（`build/acceptance/20270101T114203Z-device-ReaderReadingAccountingDeviceTest`）；N05 设备回归通过（`build/acceptance/20270101T114317Z-device-ReaderProgressPersistenceDeviceTest`）

## N07 / 阶段 1 提交记录

- 提交：`2fba04df4ffaa4d113f875ff75d4f57d3d606053`
- 说明：`feat(reader): 完成 N07 同句换版式与阶段 1 验收`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/2fba04df4ffaa4d113f875ff75d4f57d3d606053>
- 证据：JVM `RelayoutFocusSessionTest` 6 项；全量门禁 237 项、8 skip、0 fail（`build/acceptance/20270101T114939Z-normal`）；真机 `relayoutKeepsOriginalFocus` 通过（`build/acceptance/20270101T114701Z-device-ReaderRelayoutFocusDeviceTest`）；阶段 1 累计 10 个设备套件通过，A05 竞态修复后通过（`build/acceptance/20270101T114915Z-device-ReaderDeviceSuiteTest`）

## S01 提交记录

- 提交：`93c97ad768601166f854577e6488cece2fbf9576`
- 说明：`feat(storage): 完成 S01 范围读契约`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/93c97ad768601166f854577e6488cece2fbf9576>
- 证据：JVM `TextSnapshotContractTest` 7 项；全量门禁 244 项、8 skip、0 fail（`build/acceptance/20270101T120230Z-normal`）

## S02 提交记录

- 提交：`e6dd5a2816936293c18d29923c3c49a1e78c0504`
- 说明：`feat(storage): 完成 S02 连续正文与校验`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/e6dd5a2816936293c18d29923c3c49a1e78c0504>
- 证据：JVM `TextContentFileTest` 6 项；全量门禁 250 项、8 skip、0 fail（`build/acceptance/20270101T120525Z-normal`）

## S03 提交记录

- 提交：`5a32f4a8937bdce988bc97202d7a9f65a6f075bc`
- 说明：`feat(storage): 完成 S03 SQLite 元数据事务与版本根`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/5a32f4a8937bdce988bc97202d7a9f65a6f075bc>
- 证据：真机 `ContentMetadataDeviceTest` 3 项通过（`build/acceptance/20270101T121836Z-device-ContentMetadataDeviceTest`）；CAS 负对照失败后恢复复验通过；JVM 250 项、8 skip、0 fail（`build/acceptance/20270101T121857Z-normal`）

## S04 提交记录

- 提交：`11458ef116837285795ac01bd649751c18d27cb4`
- 说明：`feat(storage): 完成 S04 快照租约与并发门`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/11458ef116837285795ac01bd649751c18d27cb4>
- 证据：JVM `SnapshotLeaseManagerTest` 4 项；真机 `ContentLeaseDeviceTest.leasedReadersSurviveEviction` 1 项（`build/acceptance/20270101T122204Z-device-ContentLeaseDeviceTest`）；全量门禁 254 项、8 skip、0 fail（`build/acceptance/20270101T122228Z-normal`）；负对照允许 LRU 淘汰被租用条目后 2 项 JVM 失败，恢复后通过

## S05 提交记录

- 提交：`5a04a27071f01cbe2930fb5087943b2d02c047f1`
- 说明：`feat(storage): 完成 S05 版本与位置分离`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/5a04a27071f01cbe2930fb5087943b2d02c047f1>
- 证据：JVM `ContentPositionTest` 2 项红转绿；真机 `ContentPositionDeviceTest.structuralChangeLeavesSourceUntouched` 1 项红转绿（`build/acceptance/20270101T122803Z-device-ContentPositionDeviceTest`）；全量门禁 256 项、8 skip、0 fail（`build/acceptance/20270101T122823Z-normal`）

## S06 提交记录

- 提交：`13033d3663448638c09c7d88cf315cdeca797a53`
- 说明：`feat(storage): 完成 S06 书架与会话绑定`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/13033d3663448638c09c7d88cf315cdeca797a53>
- 证据：真机 `ShelfBindingDeviceTest.shelfReflectsCommittedVersionOnly` 1 项红转绿（`build/acceptance/20270101T123305Z-device-ShelfBindingDeviceTest`）；全量门禁 256 项、8 skip、0 fail（`build/acceptance/20270101T123336Z-normal`）；关联复跑 ShelfCategoryTest 5 项、ShelfOrderMathTest 9 项、PrivacyLockStoreTest 6 项通过

## I01 提交记录

- 提交：`f59fa29d72a90376eb49550f0e7b5b85e237c008`
- 说明：`feat(import): 完成 I01 单次打开与探测字节回放`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/f59fa29d72a90376eb49550f0e7b5b85e237c008>
- 证据：JVM `SingleOpenImportSourceTest` 2 项红转绿；真机 `SingleOpenImportSourceDeviceTest` 2 项红转绿（`build/acceptance/20270101T123950Z-device-SingleOpenImportSourceDeviceTest`）；旧版导出设备回归 `LegacyV2ExitDeviceTest` 2 项通过（`build/acceptance/20270101T123910Z-device-LegacyV2ExitDeviceTest`）；全量门禁 258 项、8 skip、0 fail（`build/acceptance/20270101T124007Z-normal`）

## I02 提交记录

- 提交：`6a3a713ba037a8888adc1485156d4388c4583a7b`
- 说明：`feat(import): 完成 I02 坏字节诊断与编码重选`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/6a3a713ba037a8888adc1485156d4388c4583a7b>
- 证据：JVM `ImportDecodeSessionTest` 3 项红转绿；真机 `ImportDecodeDeviceTest.decodeFailureIsNotEof` 1 项红转绿（`build/acceptance/20270101T124853Z-device-ImportDecodeDeviceTest`）；全量门禁 261 项、8 skip、0 fail（`build/acceptance/20270101T124915Z-normal`）

## I03 提交记录

- 提交：`e9b760023e52ea12e4aad96db39c117ac3913b10`
- 说明：`feat(import): 完成 I03 原文规范化边界`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/e9b760023e52ea12e4aad96db39c117ac3913b10>
- 证据：JVM `OriginalTextNormalizerTest` 3 项红转绿；全量门禁 264 项、8 skip、0 fail（`build/acceptance/20270101T125133Z-normal`）；本任务 J 级，无新增真机项

## I04 提交记录

- 提交：`b87a7f1b2f9d3c00d1c9299a6da8d3fe332a4f85`
- 说明：`feat(import): 完成 I04 物理行增量事件`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/b87a7f1b2f9d3c00d1c9299a6da8d3fe332a4f85>
- 证据：JVM `PhysicalLineScannerTest` 3 项红转绿（含 `oversizedLinesFlushBeforeNewline`）；4,000,000 码元两行超长文本实测 83 ms、978 个 ≤4096 片段；全量门禁 267 项、8 skip、0 fail（`build/acceptance/20270101T125433Z-normal`）；本任务 J+P，无新增真机项

## I05 提交记录

- 提交：`25fa0e301cac5bb3eed48f66a22dc638c1b5f775`
- 说明：`feat(import): 完成 I05 稳定前缀交接`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/25fa0e301cac5bb3eed48f66a22dc638c1b5f775>
- 证据：JVM `StablePrefixImportTest` 3 项红转绿；真机 `StablePrefixImportDeviceTest.firstWindowDoesNotWaitForChapterEnd` 1 项红转绿（`build/acceptance/20270101T125732Z-device-StablePrefixImportDeviceTest`）；全量门禁 270 项、8 skip、0 fail（`build/acceptance/20270101T125756Z-normal`）

## I06 提交记录

- 提交：`13f72cf46859c593e7064c6ca1258ae998d14226`
- 说明：`feat(import): 完成 I06 取消重试与封存`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/13f72cf46859c593e7064c6ca1258ae998d14226>
- 证据：JVM `ContentImportTransactionTest` 2 项通过（四故障点 + 取消/来源变化重建；负对照切根故障后移导致 `interruptedImportPreservesActiveRoot` 失败后恢复）；真机 `ImportTransactionDeviceTest` 2 项通过（`build/acceptance/20270101T130259Z-device-ImportTransactionDeviceTest`）；schema v3 后 S03/S05/S06 真机回归 3/1/1 项通过（`build/acceptance/20270101T130323Z-device-ContentMetadataDeviceTest`、`...130326Z-device-ContentPositionDeviceTest`、`...130328Z-device-ShelfBindingDeviceTest`）；全量门禁 272 项、8 skip、0 fail（`build/acceptance/20270101T130353Z-normal`）

## C01 提交记录

- 提交：`29e491042432608f0da6e5d08e22e2d83cb408e8`
- 说明：`feat(toc): 完成 C01 容忍编号空白`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/29e491042432608f0da6e5d08e22e2d83cb408e8>
- 证据：JVM `ChapterSpacingTest.chapterNumberSpacesStayOnOneLine` 红转绿；全量门禁 273 项、8 skip、0 fail（`build/acceptance/20270101T131047Z-normal`）；J 级无新增真机项

## C02 提交记录

- 提交：`ee40d51f2200e98512eb19a5d7fe533387b81f81`
- 说明：`feat(toc): 完成 C02 重复标题组`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/ee40d51f2200e98512eb19a5d7fe533387b81f81>
- 证据：JVM `ChapterGroupingTest` 2 项红转绿（`adjacentEquivalentHeadingsOnly` 等）；全量门禁 275 项、8 skip、0 fail（`build/acceptance/20270101T131346Z-normal`）；J 级无新增真机项

## C03 提交记录

- 提交：`902b1ef261ab8deba1bf1452a4bed0e24ca4b872`
- 说明：`feat(toc): 完成 C03 真实章节不按字数拆分`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/902b1ef261ab8deba1bf1452a4bed0e24ca4b872>
- 证据：JVM `ChapterSegmentationTest` 2 项红转绿（`recognizedLongChapterKeepsIdentity`、`massiveSingleChapterStreamsWithoutSplitting`）；41,500,000 码元流式处理实测 302 ms；全量门禁 277 项、8 skip、0 fail（`build/acceptance/20270101T131807Z-normal`）；J+P 无新增真机项

## C04 提交记录

- 提交：`c87a298f94470999d3325b2433ff13caead20759`
- 说明：`feat(toc): 完成 C04 无标题回退`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/c87a298f94470999d3325b2433ff13caead20759>
- 证据：JVM `TocFallbackTest` 2 项红转绿（`noTocDecisionWaitsForSeal`、`fallbackSectionsPreferParagraphThenSentenceThenSafeGraphemeBoundary`）；全量门禁 279 项、8 skip、0 fail（`build/acceptance/20270101T132003Z-normal`）；J 级无新增真机项

## C05 提交记录

- 提交：`051f5d16ce01b4a6074191dad7141592bffc95c2`
- 说明：`feat(toc): 完成 C05 同一份识别规格`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/051f5d16ce01b4a6074191dad7141592bffc95c2>
- 证据：JVM `SegmentationSpecTest` 2 项红转绿；真机 `SegmentationSpecDeviceTest.previewUsesAppliedSpec` 1 项通过（`build/acceptance/20270101T132309Z-device-SegmentationSpecDeviceTest`）；全量门禁 281 项、8 skip、0 fail（`build/acceptance/20270101T132336Z-normal`）

## C06 提交记录

- 提交：待阶段 2 全部任务验收后统一提交
- 说明：`feat(toc): 完成 C06 重分章与手工修正`
- 证据：JVM `StructureDraftTest.staleStructureDraftCannotCommit` 通过（实现后补测试，负对照禁用 `StructureDraftPolicy.staleReason` 后失败，恢复后通过）；真机 `StructureDraftDeviceTest.staleStructureDraftCannotCommit` 通过（`build/acceptance/20270101T231445Z-device-StructureDraftDeviceTest`）；全量门禁 282 项、8 skip、0 fail（`build/acceptance/20270101T231615Z-normal`）

## C07 提交记录

- 提交：待阶段 2 全部任务验收后统一提交
- 说明：`feat(toc): 完成 C07 目录诊断与交互`
- 证据：真机 `TocListDeviceTest.filteredTocKeepsStableSelection` 通过（`build/acceptance/20270101T231837Z-device-TocListDeviceTest`）；12,000 条 × 100 次筛选/切片/滚动实测 88 ms（总 186 ms，读取 24 次，logcat 记录）；本任务 D+P，无新增 JVM 测试

## C08 提交记录

- 提交：待阶段 2 全部任务验收后统一提交
- 说明：`feat(toc): 完成 C08 实书目录审计`
- 证据：JVM `RealNovelTocAuditTest.realNovelBoundariesMatchAnnotations` 通过（合成标注样本 + 本地实书；实书全量 534,520 行审计 582 ms、13,875 边界、13,880 候选、13,660 展示组、末章号 10,488）；全量门禁 283 项、8 skip、0 fail（`build/acceptance/20270101T232421Z-normal`）；J+H，无新增真机项

## F01 提交记录

- 提交：待阶段 2 全部任务验收后统一提交
- 说明：`feat(projection): 完成 F01 投影游标`
- 证据：JVM `ReadingProjectionTest.cursorDoesNotInventParagraphEnd` 通过（实现后补测试；片段边界不产生伪段尾、缓冲复用后事件不变、开放尾 finish 才关闭、标题/正文/对白/分场/作者附言/分隔符角色、映射与断行提示、emoji 序列不软断）；全量门禁 284 项、8 skip、0 fail（`build/acceptance/20270101T232724Z-normal`）；J 级无新增真机项

## F02 提交记录

- 提交：待阶段 2 全部任务验收后统一提交
- 说明：`feat(projection): 完成 F02 基础整理与原文模式`
- 证据：JVM `BasicReadingFormatterTest.basicFormatIndentsExactlyOnce` 通过（04 §1 样例、原始 2 全角缩进只加一次、100 空行折叠、标题后两空行→一个间隔、对白/分场/分隔符/书信/作者附言保留、原文模式与导出不变、Basic 二次格式化不叠加、Basic→Original→Basic 文本一致）；真机 `FormattingDeviceTest.basicFormatIndentsExactlyOnce` 通过（`build/acceptance/20270101T232939Z-device-FormattingDeviceTest`，含导出文件字节不变）；全量门禁 285 项、8 skip、0 fail（`build/acceptance/20270101T233001Z-normal`）

## F03 提交记录

- 提交：待阶段 2 全部任务验收后统一提交
- 说明：`feat(projection): 完成 F03 不可见字符分类`
- 证据：JVM `InvisibleTextProjectionTest.invisibleCharactersCarrySemantics` 通过（实现后补测试；17 种受保护码点保留并映射源范围、7 种 NUL/控制符仅投影隐藏并计数、NBSP/202F/2060 前后不可断、ZWJ emoji 序列不拆、ZWSP/软连字符可断、U+FFFD 保留）；全量门禁 286 项、8 skip、0 fail（`build/acceptance/20270101T233131Z-normal`）；J 级无新增真机项

## F04 提交记录

- 提交：待阶段 2 全部任务验收后统一提交
- 说明：`feat(projection): 完成 F04 源范围双向映射`
- 证据：JVM `SourceProjectionMapTest.hiddenCollapsedInsertedRanges` 通过（实现后补测试；04 §6 隐藏缩进/甲/三点/乙映射、整组替换回映 [3,6)、乙书签源偏移 6、插入缩进 [2,2) 零长度边界 affinity=After、隐藏控制符与尾随隐藏空区间、折叠空行空区间、👩‍🚀 代理对与 ZWJ 整体往返与码元偏移、源基线 50 平移一致、runs 单调合法）；全量门禁 287 项、8 skip、0 fail（`build/acceptance/20270101T233537Z-normal`）；J 级无新增真机项

## F05 提交记录

- 提交：待阶段 2 全部任务验收后统一提交
- 说明：`feat(projection): 完成 F05 配置与局部索引`
- 证据：JVM `ProjectionIndexCacheTest.mappingCacheCanBeDiscarded` 通过（实现后补测试；按书覆盖全局/清除/更新、key 含 mode/indent/simplified/wordList/rules 且 theme 不进 key、10,000 段普通缩进只加一次、异常与稀疏重放点缓存、小上限 50 条/4166 字节/拒绝 967、热解析命中 50 次、2KiB 字节上限 25 条/2024 字节/拒绝 9976、删除缓存后显示/映射/人工修正一致、日夜切换不变、简繁只转一次、原文导出不变）；全量门禁 288 项、8 skip、0 fail（`build/acceptance/20270101T233822Z-normal`）；J+P 无新增真机项，性能为桌面 JVM 计数/命中率证据

## 阶段 2 验收记录

- 任务：阶段 2 共 25 项（S01–S06、I01–I06、C01–C08、F01–F05）全部完成并有任务级测试证据；完成状态以 08 复选框与上表为准
- JVM 全量：**288 项，8 项 v3 历史验收跳过，0 失败**，归档 `build/acceptance/20270101T233822Z-normal`
- 文档：本地链接 131 个通过；`docs-only` 通过
- 真机累计回归（同一最新 APK，12 类 16 项全部通过）：ContentMetadataDeviceTest 3 项（`20270101T233927Z`，schema v4 与 v1→v4 迁移）、ContentPositionDeviceTest 1 项（`20270101T233954Z`）、ShelfBindingDeviceTest 1 项（`20270101T233957Z`）、ContentLeaseDeviceTest 1 项（`20270101T233959Z`）、SingleOpenImportSourceDeviceTest 2 项（`20270101T234001Z`）、ImportDecodeDeviceTest 1 项（`20270101T234004Z`）、StablePrefixImportDeviceTest 1 项（`20270101T234006Z`）、ImportTransactionDeviceTest 2 项（首次因旧断言期望 schema 3 失败，更新为 4 后重跑通过：`20270101T234034Z`）、SegmentationSpecDeviceTest 1 项（`20270101T234012Z`）、StructureDraftDeviceTest 1 项（`20270101T234014Z`）、TocListDeviceTest 1 项（`20270101T234017Z`）、FormattingDeviceTest 1 项（`20270101T234020Z`）
- 性能/计数证据：I04 4M 码元两行 83 ms/978 片段；C03 41.5M 码元流式 302 ms；C07 12,000 条×100 次设备 88 ms（总 186 ms）；C08 实书 534,520 行审计 582 ms（13,875 边界、13,880 候选、13,660 展示组、末章号 10,488）；F05 10,001 段小上限 50 条/4166 字节/拒绝 967、2KiB 上限 25 条/2024 字节/拒绝 9976、删缓存后显示/映射/人工修正一致
- 已知边界：Wi‑Fi HTTP 上传未单独启动；I02 按书编码选择仅在内存；I06 低存储用 IOException 注入；C06 结构草稿/导入事务只交付 v3 数据层；v3 读端/导入入口切换与 8 项 v3 历史验收转绿留阶段 6 及后续
- 下一步：提交并推送阶段 2，核对远端后进入阶段 3 L01

## 阶段 2 提交记录

- 提交：`ba6a899cda2f794a1eb730f44ee776b40e2cff28`
- 说明：`feat(storage): 完成阶段 2 正文范围导入目录与基础整理`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/ba6a899cda2f794a1eb730f44ee776b40e2cff28>
- 范围：阶段 2 剩余任务 C06–C08、F01–F05 及阶段 2 验收文档（C01–C05 已在更早的任务级提交中推送）
- 证据：JVM 288 项、8 项 v3 历史验收跳过、0 失败（`build/acceptance/20270101T233822Z-normal`）；阶段 2 累计真机 12 类 16 项通过（见阶段 2 验收记录）；文档链接 133 个通过

## L01 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(layout): 完成 L01 统一有效版心`
- 证据：JVM `LayoutInputsTest.sharedLayoutInputsUsePixels` 通过（实现后补测试；有效 px、四消费者同一输入、21 键翻转消费者记录、纵向翻转保持水平断行输入、页眉保留仅高度变化、仅标题翻转正文不变）；真机 `LayoutInputsDeviceTest.sharedLayoutInputsUsePixels` 通过（`build/acceptance/20270101T234433Z-device-LayoutInputsDeviceTest`，真机 density=2.75/fontScale=1.0 → 正文 49.5px、标题 66px、版心 1036×2232px、段距 39.6px，logcat 记录；fontScale×1.3 分页/滚动段距一致）；全量门禁 289 项、8 skip、0 fail（`build/acceptance/20270101T234502Z-normal`）

## L02 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(layout): 完成 L02 普通段逐行等价`
- 证据：JVM `OrdinaryLineBreakerTest.ordinaryLinesMatchLegacyProjection` 通过（实现后补测试；四宽 300/340/350/420 对冻结黄金逐行一致，行数/触发 60/0、51/0、51/0、47/1，首分歧均无；L01 派生配置复现 width=300；负对照改一行 endOffset 且总行数不变被精确报告；九种版式标志翻转与直接 `ParagraphLayouter` 行断点及触发一致）；全量门禁 290 项、8 skip、0 fail（`build/acceptance/20270101T234828Z-normal`）；J 级无新增真机项

## L03 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(layout): 完成 L03 字素和窄屏保底`
- 证据：JVM `GraphemeBreakTest.emergencyBreakAlwaysAdvances` 通过（实现后补测试；负对照禁用 `isGraphemeBoundary` 后失败于簇内断点，恢复后通过；ZWJ emoji 簇/组合音标/旗帜对/破折号省略号对/NBSP 与词连接符/引号对/长 URL 与字母串/合法软断优先/1..60em 宽度穷举均无零长行或簇内断点且复制范围完整，超宽簇计数与码点范围正确）；真机 `GraphemeBreakDeviceTest.emergencyBreakAlwaysAdvances` 通过（`build/acceptance/20270101T235440Z-device-GraphemeBreakDeviceTest`，1..48em 混合穷举）；全量门禁 291 项、8 skip、0 fail（`build/acceptance/20270101T235507Z-normal`）

## L04 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(layout): 完成 L04 巨段有界贪心`
- 证据：新增 `ParagraphStreamLayout.kt`（`ParagraphLayoutPath`/`ParagraphLineRange`/`StreamingParagraphLayouter`）与 `ParagraphLayouter.layoutWindow`；JVM `StreamingLineTest.longParagraphIndependentOfReadSize` 红转绿（红灯在整段缓冲桩上因 601 码点未走有界路径/未增量发射/峰值超预算失败；负对照不保留末两行后失败于末行 `isParagraphEnd` 与修补范围，恢复后通过）；599/600/601 码点路由正确，5 种读块逐行一致；7 种 10k 模式在窗口 256/1024、块 1/13/1024/65536 下与完整贪心参考一致；601 字末两行 9+2 修补；500k 长英文 13,514 行、2M 无标点 100,001 行，峰值缓冲 4096、含上下文工作区 4160 码点，桌面 JVM 流式 26–40 ms / 45–48 ms（整段参考 45/91 ms）；关联回归 `ParagraphLayouterTest`/`GraphemeBreakTest`/`OrdinaryLineBreakerTest` 合计 16 项通过，归档 `build/acceptance/20270102T035229Z-L04-jvm`；尚未接入分页/滚动/计页消费者

## L05 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(layout): 完成 L05 同一行流三种输出`
- 证据：新增 `LineStream.kt`（`ParagraphBreakSummary`/`ParagraphLineSink`/`LineCountSink`/`LinePlanSink`/`ParagraphBreakPlan`/`ParagraphLineStreamSession`）；`ParagraphLayouter` 增加 `layoutRanges`/`lastLineElastic`/`materializePlannedLines`，`ParagraphLineRange` 增加 `elasticPerMark`，`StreamingParagraphLayouter` 增加 `lineConsumer`/`retainLines`/`visibleLineRange`；JVM `LineStreamTest.countPlanAndDrawUseSameBreaks` 红灯（空桩计数 0/计划空/未物化）转绿，负对照 `LineCountSink` 忽略首行后测试在 `expected:<501> but was:<500>` 失败，恢复后通过；body-long 501 行、body-short、title-long、title-short 四例计数=计划=独立断行；计划只重放可见行且 offsets/boxLeft/widths/drawLeft/squeeze/autoGap 与完整实排一致；损坏计划 endOffset-1 重放得到 endOffset-1；显示会话只物化 visibleLines（2..4），计数/计划会话 0 物化；100k 码点 4,763 行计数摘要=计划=参考、显示 50..53 仅 4 行、计数 14 ms；开放摘要非精确、finish 后精确；关联回归合计 17 项通过，归档 `build/acceptance/20270102T040343Z-L05-jvm`；分页/滚动/计页消费者接入留 P、H、V

## P01 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(layout): 完成 P01 共享垂直状态机`
- 证据：新增 `PageAssembler.kt`（`PageBlockRole`/`PageBlock`/`PageBreakpoint`/`PageSlice`/`PageAssembly`/`PageAssembler.assemble/countPages`）；单一循环同时生成页切片、页数、页首断点，页顶不重复段距、标题 keep-with-next、三行短段、≥2 行段、0.01px 精度、寡妇回带恢复游标/行数/y、高标题/超大行放宽不空页；JVM `PageAssemblerTest.pageAssemblyMatchesCount` 红灯（29.98px 被朴素桩拆成 2+1，期望 1+2）转绿，负对照禁用寡妇回带后再次失败于 1+2 vs 2+1，恢复后通过；46px 标题跟随 3 页、34px 三行短段 3 页、50px 寡妇回带切片 `0[0..0]+1[0..1] / 1[2..3] / 2[0..2]`、关闭控制变 2 页、高标题 6 页、100px 单行 1 页、分场段距只加一次、30px 跨页续段 4 页；与 L04/L05 合计 3 项通过，归档 `build/acceptance/20270102T041441Z-P01-jvm`；本任务 J 级无真机项，生产入口替换留 P02/P03/R02

## P02 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(layout): 完成 P02 页归属与反查`
- 证据：新增 `PageSourceMap.kt`（`PageSourceSpan`/`PageDrawRange`/`HiddenNode`/`ChapterPageDraws`/`ZeroPageNodeOwnership`/`PageSourceInterval`/`PageSourceMap`/`PageSourceIndex.build`）；归属与绘制分离、相邻页半开边界、章末归属、可读章各自起页、零页章/隐藏节点声明归属、整书无重漏；JVM `PageSourceMapTest.pageSourceIntervalsPartitionChapter` 通过（测试与实现同批，未取得初始红灯；负对照令归属=绘制失败于 `hidden node 1 in ch-a is not owned by any page`，恢复后通过）；ch-a 页首 0/10/23、偏移 22 归页 1、偏移 23 归页 2；逐码元 0..139 正反查唯一、隐藏前缀/间隔/空白尾归属非绘制；ch-c/ch-e/ch-h 零页章归属页 4/5/7、ch-d 隐藏前缀归页 4、ch-f 仅标题章占页 5、ch-g 跨块两页；8 页归属 [0,140) 连续、零页节点键与归属逐项一致、无 `unownedRanges`；全隐藏书 0 页/`unownedRanges=[0,20)`/节点 -1；重叠/越章/不连续章节拒绝；与 P01/L05 合计 3 项通过，归档 `build/acceptance/20270102T042206Z-P02-jvm`；J 级无真机项，接入分页缓存/跳页留 H02/P04/P06

## P04 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(layout): 完成 P04 可恢复检查点`
- 证据：新增 `CheckpointReplay.kt`（`ReplayLayoutKey`/`ChapterParagraph`/`ChapterReplayDocument`/`PlannedLineRef`/`ChapterPageInfo`/`PageCheckpoint`/`ReplayLookup`/`ReplayOutcome`/`ChapterPaginationResult`/`CheckpointCodec`/`ChapterReplayPager`）；检查点保存版本/完整布局键/页序号/段落与行游标/源偏移/安全重放点/段行数/前两行 pendingTail/标点奇偶/拉丁词状态/开放段与首行标志，`CheckpointCodec` 支持关闭重开；`replay` 只重排当前段剩余行与后续段落、从检查点页序号起用 P01 装配并逐行映射，不回读顺序页；V1 编码层；JVM `CheckpointReplayTest.checkpointReplayEqualsSequential` 通过（测试先于实现写好；实现中修复首块剩余行越界与合法段首检查点负例；负对照忽略行游标从段首重排失败于 `replay page count 1 expected:<77> but was:<78>`，恢复后通过）；标题 + 6,851 码点巨段（306 行）+ emoji/组合字符巨段 + 两个短段共 78 页、61 个段中巨段页首；78 个检查点 encode/decode 往返相等并逐一回放，后续全部页的页序号/起止源偏移/起始段落与行/逐行引用与顺序排版一致，78 次回放合计约 101 ms；源偏移缺失/pendingTail 错 → Mismatch，布局键/文本修订/版本/章变化 → Stale；`lineCountOnlyLookup` 返回 NeedsPlan；合法段首检查点回放页首变为段首；与 P01/P02 合计 3 项通过，归档 `build/acceptance/20270102T043401Z-P04-jvm`；J 级无真机项，缓存预算/坏点恢复留 P05，窗口重放加速留 K06

## L06 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(layout): 完成 L06 可变资源所有权`
- 证据：新增 `LayoutResources.kt`（`DEFAULT_SCRATCH_BUDGET_BYTES=256KiB`、`LayoutCancelSignal`）；`ParagraphScratch` 增加 `retainedBytes/peakBytes/trimToBudget`；`ParagraphLayouter` 增加 `retainedScratchBytes/peakScratchBytes`、取消信号与取消检查（65536 码点/64 行），7 个顶层入口 try/finally 收缩，`lastLineElastic` 改由 layouter 自有捕获；子 Agent 红灯 `20270102T043432Z-L06-red-jvm`（retained 16924800>262144、elastic 2.5 vs 0.0）、第二红灯 `20270102T043641Z-L06-red2-jvm`（取消 checks=0）；绿灯 `20270102T043733Z-L06-green-jvm`（2/2）、回归 `20270102T044406Z-L06-final-regression-jvm`（45 项）、扩展回归 `20270102T044513Z-L06-extended-regression-jvm`（17 项）、负对照 `20270102T043835Z-L06-neg1-no-shrink-jvm`/`20270102T043902Z-L06-neg2-shared-scratch-jvm`、恢复复验 `20270102T044233Z-L06-restored-valid-jvm`；JVM 主线程 400k 峰值 16,924,800→84,992 B、worker 2M 峰值 84,097,664→84,992 B（100,001 行/51 ms）、取消后 84,992 B、1/2/4 线程断点一致；主 Agent 在最新树集成复验 51 项 JVM 全部通过（归档 `build/acceptance/20270102T045836Z-phase3-L06-H02-P05-jvm`）；真机子 Agent 归档 `20270102T044250Z-device-LayoutOwnershipDeviceTest`，主 Agent 最新树重跑归档 `20270102T045844Z-device-LayoutOwnershipDeviceTest`，`OK (1 test)`（0.554s），500k 峰值 21,024,800→84,992 B；已知边界：直接整段入口瞬时峰值仍 O(n)，保留容量已受 256KiB 预算约束，生产流式入口用 L04 窗口

## H02 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(layout): 完成 H02 前缀空洞和反查`
- 证据：新增 `PageProgress.kt`（`PageProgressIndex`、`PageLocation`、`LocalPageProgress`）；未知 `null` 与已知零页 `0` 分离、`prefixKnown`+`Math.addExact` 防溢出、正查 `globalPageOf`、反查 `locateGlobalPage` 二分跳过零页章、局部 `localPageProgress`；JVM `PageProgressTest.unknownIsDifferentFromZero` 通过（测试与实现同批，未取得初始红灯；负对照未知按 0 处理失败于 `prefix after unknown chapter is unknown expected null but was:<8>`，恢复后通过）；`[3,0,5,?]` 前缀 `[0,3,3,8,null]`、`globalPageOf(2,1)=5`、`locateGlobalPage(4)=PageLocation(2,0)`、未知/零页/空洞/越界均空、`[3,0,5,?,7]` 局部可用全局非精确、动态未知↔0、`[Long.MAX_VALUE,1,0]` 溢出保护、空书与非法负数拒绝；主 Agent 集成 51 项 JVM 通过（归档 `20270102T045836Z-phase3-L06-H02-P05-jvm`）；J 级无真机项

## P05 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(layout): 完成 P05 预算和坏点恢复`
- 证据：新增 `CheckpointStore.kt`（`CheckpointStoreLimits`/`CheckpointStore`/`CheckpointPutResult`/`CheckpointGetResult`/`CheckpointStoreStats`）；16 页间隔、单条 1KiB、每书 4MiB、全局 32MiB（含 64B 索引开销）、超限绝不截断并回退安全点、远端间隔 16/32/64/128/256/512 加倍、触发过淘汰的书后续失配远端不写入、损坏/错键移除并返回更早检查点或 -1、统计命中率/字节/重放行数；JVM `CheckpointBudgetTest.oversizeCheckpointNeverTruncates` 通过（测试与实现同批，未取得初始红灯；负对照允许超限写入失败于 `oversized must be skipped: Stored(costBytes=1116, evicted=0)`，恢复后通过）；损坏/错键统计 `hits=1 misses=1 stale=1 corrupt=2 hitRate=0.200 replayLines=120`；100k 页（1000 章×100）保留 4217 条/4,187,155 B/淘汰 3783/尾点 1000/非尾 3217 全合格；单章 100k 候选 6250→320 条/间隔到 512/321,693 B/19 ms；9 书 45,000 尾点后 33,768 条/33,497,040 B/淘汰 11,232/每书≤4MiB/16.1 s（初版 86.6 s 已优化）；主 Agent 集成 51 项 JVM 通过（归档 `20270102T045836Z-phase3-L06-H02-P05-jvm`）；J+P 无真机项，落盘清单校验留 H07

## H01 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(reader): 完成 H01 位置和进度范围`
- 证据：新增 `PageInfo.kt`（`PageVersion`/`PageResumeAnchor`/`ScreenLineReference`/`TailProgress`/`ChapterPageProgress`/`GlobalPageProgress`/`BookPageInfo`/`BookPageInfoRequest`/`BookPageInfoFactory` 与 `PageConfidence`/`PageReadingMode`/`ProgressDisplay`）；锚点/屏尾比例/章页/全书页分离，100% 仅封存末屏、首屏 0%、单页首开 0%、完成标志不改百分比、导入中/未封存不发布全书页、同版本才能相除、索引不一致扣留全书字段、滚动参考页/无版心退回百分比；子 Agent 红灯 `20270102T051643Z-H01-red3-jvm`（15/15 失败：锚点 120→300、未知/导入中/单页 fraction 1.0、滚动 GLOBAL_RANGE 非 REFERENCE_PAGE），绿灯 `20270102T052024Z-H01-green3-jvm`（15/15），恢复回归 `20270102T052153Z-H01-restored-regression-jvm`（41 项），负对照 `20270102T052054Z-H01-neg1-anchor-tail-jvm`（9 失败）与 `20270102T052118Z-H01-neg2-unknown-total-100-jvm`（1 失败）恢复后通过；主 Agent 整合树复验 44 项 JVM 通过（归档 `20270102T052512Z-phase3-H01-P03-jvm`）；J 级无真机项，页眉脚接入留 H03

## P03 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(layout): 完成 P03 按需取页和预取`
- 证据：新增 `PageWindowCache.kt`（`ChapterTextSource`/`InMemoryChapterSource`/`PageWindowKey`/`PageWindow`/`PageWindowCacheStats`/`PageWindowCache`）；段落懒扫描（4 段/批）、稳定页前不 materialize、`knownPageCount` 不自扫、L05 计数 + P01 装配、页内 TextLine 与 y、按文本/行/图片字节计费、远端页淘汰并保护当前±1、预取同章±2/下一章首页/小前章末页、`trimMemory` 释放远端并挂起预取、`resumePrefetch` 恢复；JVM `PageWindowCacheTest.firstPageDoesNotTriggerComplete` 通过（测试与实现同批，未取得初始红灯；负对照关闭淘汰失败于 `cache bytes 12144 <= budget 10560 after page 3`，恢复后通过）；500k+ 章节首屏只读 4 段/306 字符、4 行、pageBytes=2260、3 ms、knownPageCount=null 且读取计数不变；同章 0/1/2、下一章首页、小前章末页缓存（cacheBytes=11300/cachedPages=5/prefetchLoads=4）；单巨段 600k 仅喂 4096 字符发射 172 行；关闭后台预取只取当前页；紧凑预算 pageBytes=2640/budget=10560 连续 7 页 ≤budget、页 0 淘汰、当前页 6 保留；trim 从 5 页释放 4 页只留当前页 2704 B 与图片字节并挂起预取，恢复后重新预热；与 H01 等整合复验 44 项通过（`20270102T052512Z-phase3-H01-P03-jvm`）；边界：PageWindowCache 页装配按段落行数，单巨段首屏行有界由 L04 证明，精确页索引接入流式页装配留 V01/H04；J+P 无真机项

## P06 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(reader): 完成 P06 无缓存冷跳`
- 证据：新增 `ColdJumpSession.kt`（`ColdJumpKey`/`LocalPageWindow`/`ExactPageResult`/`ColdJumpFrame`/`PersistedJumpPosition`/`ColdJumpSession`）；冷跳即时临时窗口、目标高亮与源百分比先行、局部前后翻可逆、消费边界保留、临时页号不可持久化；精确结果后台到达不改当前帧，下一次主动导航才切换；热跳直接精确；JVM `ColdJumpSessionTest.localJumpStaysStableWhenExactPagesArrive` 通过（测试与实现同批，未取得初始红灯；负对照精确到达立即应用失败于 `exact arrival must not change the current frame`，恢复后通过）；临时页首 1600/精确页首 900/target 1700/percent 56.6667%、局部可逆、冷精确后与热帧相等、next/prev 一致、目标位置不变；与 P03/P01/P04/H01/N04 回归合计 29 项通过，归档 `build/acceptance/20270102T053347Z-P06-jvm`；真机 `ColdJumpDeviceTest.localJumpStaysStableWhenExactPagesArrive`（真实 Android FontMetrics 行边界生成局部/精确不同页界）归档 `build/acceptance/20270102T053354Z-device-ColdJumpDeviceTest`，`OK (1 test)`（0.04s）；UI 接入留 V01/V06

## P07 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(reader): 完成 P07 跨章回翻`
- 证据：新增 `CrossChapterBackSession.kt`（`CrossChapterKey`/`CrossChapterFrame`/`CrossChapterTailRequest`/`CrossChapterTailResult`/`CrossChapterOutcome`/`CrossChapterTailSource`/`CrossChapterBackSession`）；仅章首页请求上一章、已知章尾即时零扫描、未知章尾保持旧 frame/百分比/持久位置并后台精确顺排、匹配 token 且 exact 才提交、取消/换目标保持旧帧并让迟到完成失效、next 从末页回下一章首页；JVM `CrossChapterBackSessionTest.previousLastPageIsExact` 通过（测试与实现同批，未取得初始红灯；负对照未知章尾返回倒凑 non-exact 失败于 `expected Pending but was Immediate(...499000...)`，恢复后通过）；5000 页前章冷末页精确到 `pageIndex=4999/pageStart=499_900`（不等于倒凑 499_000），scanLines=25000/elapsed=43ms，旧 frame/进度保持，取消不跳书首、retarget/失败/边界覆盖；JVM 相邻回归 19 项通过，归档 `build/acceptance/20270102T053950Z-P07-jvm`；真机 `CrossChapterBackDeviceTest.previousLastPageIsExact`（真实 Android FontMetrics 实测末页行起点）归档 `build/acceptance/20270102T053956Z-device-CrossChapterBackDeviceTest`，`OK (1 test)`（0.045s）

## H03 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(reader): 完成 H03 页眉脚状态`
- 证据：新增 `FooterStatus.kt`（`FooterState`/`FooterRetry`/`FooterEstimate`/`FooterReservedArea`/`FooterLayoutHints`/`FooterStatusRequest`/`FooterStatus`/`FooterStatusFactory`）；可信度只取 sealed/版式有效/版本一致/模式匹配且 EXACT 的 H01 字段，参考页只取 REFERENCE；导入/空书/滚动/暂停失败/估算/仅总数/仅当前/计页中/仅本章/百分比状态优先级；宽度不足限定词退回百分比而菜单保留完整；页眉脚保留高度与等宽数字槽稳定；子 Agent 红灯 `20270102T053845Z-H03-red-jvm`（5/5 失败）、绿灯 `20270102T054106Z-H03-green-jvm`（5/5）、回归 `20270102T054319Z-H03-regression-jvm`（26 项）；负对照窗口当页 `20270102T054405Z-H03-neg1-window-as-page-jvm`（2 失败）与仅当前冒充全精确 `20270102T054436Z-H03-neg2-current-as-exact-jvm`（4 失败）恢复后通过；真机 `FooterStatusDeviceTest.footerNeverLiesAboutDenominator` 归档 `20270102T054621Z-device-FooterStatusDeviceTest`，`OK (1 test)`，128 组合保留高度 104px/数字槽 303px/内容区不变，宽窄屏文案正确；主 Agent 整合复验 29 项 JVM 0 失败（`20270102T054912Z-H03-H04-jvm`）；UI 接入留 V 组，时间/电量固定槽，估算仅 M06 入口占位

## H04 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(pagination): 完成 H04 按需后台计页`
- 证据：新增 `PaginationScheduler.kt`（`PageDemandKind`/`PageDisplayNeed`/`PageCountKey`/`PageCountDemand`/`BatchCost`/`PageCountWork`/`PageRequestResult`/`PageJobState`/`PageCountJob`/`BatchExecution`/`SchedulerTickResult`/`PaginationScheduler`）；同键多 slot 合并单 job/单 work/单执行流、优先级 current>adjacent>speech>target>remaining、CPU/IO 独立 tick 预算、批次取消检查、暂停/后台不阻塞翻页提交、缓存章 AlreadyKnown、封存仅调度缺失章、无 waiter 取消；JVM `PaginationSchedulerTest.overlappingDemandsShareOneJob` 通过（测试与实现同批，未取得初始红灯；负对照禁用同键合并失败于 waiter/单 work 断言，恢复后通过）；三 slot 3 批非 9 批、CPU-only+IO-only 同 tick 各推进、mixed 下一 tick、优先级顺序、batch checkpoint/ tick 间取消、显式暂停不被前台恢复、缓存/封存/隐藏 waiter 全通过；与 H03/P03/P04/P05/P06/P07/H01/H02 相邻回归 29 项 JVM 通过，归档 `build/acceptance/20270102T054912Z-H03-H04-jvm`；J+P 无真机项，UI 槽位接入留 V 组

## H05 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(reader): 完成 H05 连续调参防串写`
- 证据：新增 `RapidSettingsSession.kt`（`SettingsLayoutSpec`/`RenderOnlySpec`/`SettingsAnchor`/`SettingsFrame`/`FooterSnapshot`/`SettingsChangeOutcome`/`SettingsStartOutcome`/`SettingsResultOutcome`/`RapidSettingsSession`）；锚点整 burst 固定、每轮 requestSeq+1、先查内存命中立即发布否则登记防抖、松手/稳定仅启动一次、防抖 500–800ms、仅最新 seq/key/anchor 结果写页脚/清单、换色不改 layout key/不启计算；JVM `RapidSettingsSessionTest.rapidSettingsOnlyPublishLastKey` 通过（测试与实现同批，未取得初始红灯；负对照跳过过期校验失败于 `old round must be ignored`，恢复后通过）；10 次 18→24 字号变更期间 0 启动、599ms 不启动/600ms 仅启动一次、锚点 120 固定、旧结果忽略、最终 footer lines=123/清单仅 final key、同刻松手/防抖两种顺序各一次、提前松手立即一次、内存命中立即发布/后续 miss 等待、新 burst 旧结果过期、防抖 499/801 拒绝；与 FooterStatus/PaginationScheduler/PageInfo/ColdJump 回归合计 23 项通过，归档 `build/acceptance/20270102T055608Z-H05-jvm`；真机 `RapidSettingsDeviceTest.rapidSettingsOnlyPublishLastKey`（真实 Android FontMetrics 最终行数与换色前后行数一致）归档 `build/acceptance/20270102T055615Z-device-RapidSettingsDeviceTest`，`OK (1 test)`（0.046s）；UI 设置页接入留 V04/V06

## H07 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(pagination): 完成 H07 当前版式持久化`
- 证据：新增 `PaginationCacheStore.kt`（`PageCacheKey`/`ChapterBoundary`/`PageCacheEntry`/`PageCacheManifest`/`ManifestLoad`/`ChapterStoreResult`/`ChapterCacheLoad`/`PaginationCacheStore`）；完整 key 派生目录+manifest 重复全字段与 SHA-256、分片 tmp+fsync+原子 rename、manifest 原子发布、分片 SHA-256/元数据/检查点一致校验、shard-only 未发布不可见、tmp 清理、坏片单删并重写 manifest、KeyMismatch/旧版本/篡改清单识别、invalidateAll 只删缓存、无缓存重算逐章一致；JVM `PaginationCacheStoreTest.partialCacheIsNotExact` 通过（测试与实现同批，未取得初始红灯；负对照 `wholeBookExact=entries.isNotEmpty()` 失败于 `partial cache must not be whole-book exact`，恢复后通过）；部分清单/孤儿分片/坏 B 单删 A/C 仍 Hit/删 A 分片单删/异键清单 KeyMismatch/篡改/旧头/Delete 缓存保留书库 24/14/17 字节文件/重算 counts={ch-a=1,ch-b=1,ch-c=1}；与 H05 等回归合计 8 项通过，归档 `build/acceptance/20270102T061346Z-H07-jvm`；真机 `PaginationCacheDeviceTest.partialCacheIsNotExact`（设备 cacheDir/filesDir 真实文件）归档 `build/acceptance/20270102T061357Z-device-PaginationCacheDeviceTest`，`OK (1 test)`（0.119s）

## V01 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(reader): 完成 V01 可交互首帧`
- 证据：新增 `ReaderFirstFrame.kt`（`ReaderFirstFrameController`、`Loading/Failed/Ready/EndOfBook`、`FirstFrameAction`、`FirstFrameTrace`、`FirstFrameBook/Font/Geometry`）与 `ReaderFirstFrameHost.kt`（独立 Compose 宿主、工作线程状态投递、加载/失败重试/书尾/就绪视图）；三路并行根/字体/尺寸、单线程只排当前目标、Ready 提交后才 `onFirstFrameCommitted`/预热/afterFirstFrame、晚到目录/计页不挪当前页/锚点；子 Agent 红灯 `20270102T055153Z-V01-red-jvm`（3/3 失败：仅占位/root 未启动/失败与书尾不区分）、绿灯 `20270102T055807Z-V01-green-jvm`（3/3）、负对照 `20270102T061951Z-V01-neg-precommit-jvm`（Ready 前启动后台 `expected:<0> but was:<1>`）、恢复 `20270102T062000Z-V01-restored-jvm` 3/3、回归 `20270102T062023Z-V01-regression-jvm`（18 类 88 项）；主 Agent 整合复验 27 项 JVM 通过（`20270102T062501Z-V01-integrated-jvm`）；真机 `ReaderFirstFrameDeviceTest` 3 项归档 `20270102T062118Z-device-ReaderFirstFrameDeviceTest` `OK (3 tests)`（真实 Activity+Compose+帧回调+设备字体，首帧前 12 段/416 字符、章 182,877 字符/4,001 段、ready 85.1ms/commit 129.0ms 单轮、目录/计页/写回/预取门闩首帧前不完成、正文与三点击同帧、晚到目录不挪页、失败重试与书尾/空书区分）；边界：独立首帧路径/宿主，尚未接入正式 `ReaderScreen`/`PagedReader`/`ReaderVerticalView` 打开入口与真实任务；首次设备挂起为 MIUI instrumentation 启动 ComponentActivity，改用 `createEmptyComposeRule`+`am start` 已有 exported Activity 后连续 4 轮通过

## H06 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(reader): 完成 H06 精确跳页`
- 证据：新增 `ExactJump.kt`（`ExactJumpController` 及值/结果类型）；已知前缀二分、未计前缀保持当前页只为第一缺失章提交 `TARGET_PREFIX` job（H04 合并/取消旧 job）、旧 job/replay 结果忽略、最后一页重放、越界 OutOfRange 保持原页、总页未知时拖动预览目标 null/松手才解析、一次成功只一条历史、switchKey 取消旧任务、反查不触发重放；子 Agent 红灯 `20270102T061238Z-H06-red-jvm`（2/2 失败：未计前缀平均页直接提交、g=11/total=10 夹到 9）、目标绿灯 `20270102T062502Z-H06-target-final-jvm`、25 项回归 `20270102T062511Z-H06-regression-final-jvm`、负对照 `20270102T061842Z-H06-negA-estimate-jvm`/`20270102T061918Z-H06-negB-clamp-jvm`/`20270102T062010Z-H06-negC-drag-commit-jvm`、恢复 `20270102T062034Z-H06-restored-jvm`；主 Agent 整合 25 项 JVM 通过（归档 `20270102T062704Z-H06-integrated-jvm`）；真机 `ExactJumpDeviceTest`（真实 AndroidFontMetrics 章页数 [4,0,15,2]、总页 21、ch-2 页首 [0,7,41]、ch-3 页首 [0,23]、拖动 6 tick/松手 1 条历史）归档 `20270102T062403Z-device-ExactJumpDeviceTest`，`OK (1 test)`（0.041s）；UI 接入留 V 组

## V02 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(reader): 完成 V02 七种翻页`
- 证据：新增 `PageTransition.kt`（七种效果/统一手势与按键提交/冻结页面/取消与重复迟到计数/降级策略，复用 PageTurnPhysics）与 `PageTransitionHost.kt`（独立 Android/Compose 宿主，withFrameNanos 动画与生命周期中断）；子 Agent 中途 AUTH 失败，主 Agent 接管完成并修复后台设备测试（HOME 前手动推进 Compose 帧至少一帧且动画仍在途）；负对照让动画立即提交，`PageTransitionSessionTest.everyTransitionCommitsOnce` 失败 73 场景（`tap must not commit before its animation finishes`），归档 `build/acceptance/20270102T095635Z-V02-neg-immediate`，恢复后通过；最终 JVM `PageTransitionSessionTest` 通过（与 V03 等合计 28 项归档 `20270102T095635Z-V02-V03-final-jvm`，恢复后 5 项 `20270102T095843Z-V02-V03-restored-jvm`）；真机 `PageTransitionDeviceTest` 5 项 (`everyTransitionCommitsOnce`/`degradedPoliciesStillCommitOnce`/`lateNeighborWaitsThenCommitsOnce`/`backgroundMidAnimationCancelsWithZeroMovement`/`backAtBookStartExitsInsteadOfTurning`) 归档 `build/acceptance/20270102T094205Z-device-PageTransitionDeviceTest`，`OK (5 tests)`（43.231s）；独立转场宿主，正式 ReaderScreen/PagedReader 接入留 V06

## V03 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(reader): 完成 V03 连续滚动`
- 证据：新增 `ScrollLineGroups.kt`（有限行组/稳定源键/源锚点行号+行内位移/重开/前插/跨章/章导航/布局变化丢弃旧组）与 `ContinuousScrollHost.kt`（独立 Compose LazyColumn 宿主）；主 Agent 修复 `refreshWindowInternal` 预取忽略已存在后续组导致越滚发现越多（最终 570 组/读章尾）的缺陷，修复宿主 `syncing` 取消未复位屏蔽手势的缺陷；测试修正（短书翻页 1 步、重开组上限按深度派生、设备起始巨段 index=4、B 章加长、B 章 id、导航前定位 B 章首页）；负对照重开忽略保存行偏移失败于 `expected:<590> but was:<0>`，归档 `build/acceptance/20270102T095635Z-V03-neg-reopen`，恢复后通过；JVM `ContinuousScrollTest` 4 项通过（120k 巨段 20 屏 anchorLine=590/source=11971、discoveredGroups=81/materializedGroups=7/lines=56/evictions=72/whole=0；重开精确；跨章拼接；500k 单段 readCalls=1/charsRead=500000/whole=0/reopen 537.7ms；布局变化 rebuilds=2/reusedOld=0），归档 `20270102T095635Z-V02-V03-final-jvm` 与恢复 `20270102T095843Z-V02-V03-restored-jvm`；真机 `ContinuousScrollDeviceTest.scrollingWithinOneParagraphRestoresLine` 最终归档 `build/acceptance/20270102T095643Z-device-ContinuousScrollDeviceTest`，`OK (1 test)`（7.97s），20.51 屏/26 次滑动/恢复 line=555 source=11265 intra=10.399994/前插 anchorUnmoved/跨章 swipedIntoB/500k readCalls=1 elapsedMs=392.4/总 6.83s；独立滚动宿主，正式 ReaderVerticalView 接入留 V06

## V04 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(reader): 完成 V04 预设和显示环境`
- 证据：新增 `DisplayEnvironment.kt`（`DisplayInsets`/`DisplayGeometry`/`DisplayAppearance`/`DisplayPresetStore`/`DisplayReflowSession`/`DisplayReflowDelta`/`DisplayReflowCounts`）、`DisplaySystemController.kt`（真实 Activity window 亮度/常亮/系统栏颜色/明暗/可见性保存恢复）、`DisplayAccessibilityHost.kt`（Miuix TextButton 交互宿主与状态显示）；JVM `DisplayEnvironmentTest.settingsReflowOnlyOnGeometryChanges` 与实现同批、首轮通过（未取得初始红灯；修复 `DisplayReflowDelta` repaginated 误用 vertical 的缺陷）；负对照把纸纹加入正文键失败于 `texture/image/brightness must not reflow`，归档 `build/acceptance/20270102T100703Z-V04-V05-neg`，恢复后绿灯 `20270102T100703Z-V04-V05-jvm`/`20270102T100753Z-V04-V05-restored-jvm`；证据：日夜/纸纹/自定义图/亮度只重绘，仅标题 title=1/body=0/repag=1，宽度/系统字体缩放重排，仅高度只重装，同名字体内容指纹变化只重排对应角色，大屏 2560px/insets80/max640dp→内容宽 1280px 居中 left=640，宽至 3000px 不再重排，书级覆盖/全局/清覆盖正确；日志 `bodyReflows=3 titleReflows=4 repaginations=6 redraws=9 largeWidth=1280 left=640`；真机 `DisplayEnvironmentDeviceTest.settingsReflowOnlyOnGeometryChanges` 归档 `build/acceptance/20270102T100943Z-device-DisplayEnvironmentDeviceTest`，`OK (1 test)`（2.389s），日志 `V04 body=2 title=3 repag=4 redraw=7 width=832 left=44 theme=Night texture=Image titleSize=26 scale=1.3 bright=0.4 keepOn=true bars=false systemApplied=false systemRestored=true last=systemRestored originalBrightness=-1 originalKeepOn=false`；真机应用后亮度 0.4/常亮，恢复后亮度、常亮、状态/导航栏颜色、状态栏可见性全部恢复；独立宿主，正式 ReaderSettingsSheet/ReaderScreen 控件接入留 V06

## V05 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(reader): 完成 V05 基础可访问性`
- 证据：新增 `AccessibilitySemantics.kt`（`SemanticSourceRow`/`AccessibleNode`/`SafeTouchBounds`/`AccessibilityPreferences`/`ReaderAccessibility`：可见层过滤/逻辑顺序/WCAG 对比度/48dp/安全区/字体缩放）与 `DisplayAccessibilityHost.kt` 的 `AccessibleReaderHost`（只组成当前页可见节点与语义，预取页不进入树；7 个 48dp 操作；日/夜主题；1.5x/2x 字体；减少动态/触控/振动开关；safeDrawingPadding）；JVM `AccessibilitySemanticsTest.onlyVisibleContentIsAnnounced` 与实现同批、首轮通过；负对照包含隐藏/预取行失败于 `only visible rows are announced expected:<3> but was:<5>`，归档 `build/acceptance/20270102T100703Z-V04-V05-neg`，恢复后通过 `20270102T100753Z-V04-V05-restored-jvm`；证据：可见3/hidden2、逻辑顺序、标题前缀、全隐藏/空白零节点、所有 ReaderBackground 日/夜对比度≥4.5（PaperWhite 16.48/Night 8.88）、最小触控132px（131px失败，fontScale 2仍132px）、1080×2200/insets 60,80,60,120 的活动区(866,1926,998,2058)在安全区且48dp、行高79.2→118.8、支持1–2x字体缩放；真机 `ReaderAccessibilityDeviceTest.onlyVisibleContentIsAnnounced` 归档 `build/acceptance/20270102T100913Z-device-ReaderAccessibilityDeviceTest`，`OK (1 test)`（2.483s），日志 `V05 ACCESSIBLE READER page=1 visibleNodes=1 hiddenRows=1 contrast=8.88 minTouchPx=132 fontScale=2.0 dayNight=dark reduceMotion=true touch=false haptics=false safeInsets=0/0/0/0 safeActionPx=836,1606,968,1738 density=2.75 screen=1080x2276`；设备验证当前页节点/顺序、预取/旧页节点不存在、日夜对比≥4.5、7操作在1x/1.5x/2x均≥132px且在屏幕内、三开关切换；边界：未启用真实 TalkBack 人工 H、未在刘海/折叠屏验证；safeInsets 为0因 Activity 内容区已由系统栏避让；正式 ReaderScreen 语义接入留 V06/X05

## V06 提交记录

- 提交：待阶段 3 全部任务验收后统一提交
- 说明：`feat(reader): 完成 V06 新读端贯通`
- 证据：新增 `NewReaderSession.kt`（`V06ViewMode`/`V06Chapter`/`V06Persisted`/`V06ShelfStore`/`V06PageInfo`/`V06FooterInfo`/`NewReaderSession`）与 `NewReaderHost.kt`（独立 Compose 新读端宿主）；整合 C07 目录（导入中/书签筛选/稳定 ID）、P03/P04 分页、V03 滚动、P07 跨章回翻、H06/H07 版本与异步计页 token 校验、书级持久锚点/会话 fence；规则/结构/版式/视图切换保持原文锚点并递增 generation，旧代/旧会话结果拒绝；封存补齐目录且不移动锚点；冷末页 pending 保持原页/锚点、扫描交付落上一章最后页；JVM `NewReaderSessionTest.newReaderReplaysNavigationJourney` 与实现同批、首轮断言修正后通过（未取得初始红灯），负对照绕过 session/generation/token 拒绝校验失败于 `old-generation count rejected`，归档 `build/acceptance/20270102T101600Z-V06-neg-fences`，恢复后绿灯 `build/acceptance/20270102T101530Z-V06-jvm`；日志 `[V06] anchor=115 anchorSaved=1117 layout=layout-3 mode=PAGED stale=5 reopenedAnchor=1117`；真机 `NewReaderJourneyDeviceTest.newReaderReplaysNavigationJourney`（真实 Activity+Compose+AndroidFontMetrics）归档 `build/acceptance/20270102T101644Z-device-NewReaderJourneyDeviceTest`，`OK (1 test)`（2.226s），日志 `[V06-device] V06 NEW READER chapter=ch-dev-a page=1/4 anchor=27 layout=layout-device-1-scroll-paged mode=PAGED importing=false exact=false total=? stale=0 toc=3 selected=- revision=12 savedAnchor=27 savedLayout=layout-device-1-scroll-paged savedMode=PAGED savedStructure=st-device-2 oldSessionRejected=true`；边界：统一 v3 新读端会话与独立宿主，未替换正式 ReaderScreen 旧入口（R02 阶段 6），未做实书/巨段 30 次 P50/P95 专项基准（R04/Z03）

## 阶段 3 提交记录

- 提交：`1e96db21973db218d6955237d6e5ab58fc0c82a1`
- 说明：`feat(reader): 完成阶段 3 断行装页与阅读视图`
- GitHub：<https://github.com/jinghu-moon/ShuLi-Reader/commit/1e96db21973db218d6955237d6e5ab58fc0c82a1>
- 范围：L01–L06、P01–P07、H01–H07、V01–V06 共 26 项与阶段 3 文档/测试/设备证据
- 证据：全量门禁退出 0（文档 133 链接、工具 47 项、8 夹具、JVM 339 项/8 历史 v3 跳过/0 失败，`build/acceptance/20270102T101745Z-normal`）；同一最新 APK 真机 37 类 48 项全部 OK（阶段 3 15 类 21 项 + 阶段 0–2 22 类 27 项，日志 `build/acceptance/phase3-device-*.log`）；远端 `refs/heads/main` 已核对与本地 HEAD 一致，工作区仅剩用户文件

## 任务状态

| 任务 | 状态 | 证据 / 说明 |
|---|---|---|
| A01 固定可复跑的起点 | 已实现，主 Agent 已复验 | `tools/check_reader.py`、`tools/test_check_reader.py`；默认门禁 188 项、8 skip、0 fail；严格门禁 8 项失败，见 `build/acceptance/20270101T085719Z-v3` |
| A02 字符和目录黄金样本 | 已实现，主 Agent 已复验 | `AnnotatedNovelAudit.kt`、`NovelBoundaryAnnotationTest.kt`、`app/src/test/resources/annotated/`；已覆盖可提交短样本，真实书本标注只在本地存在时运行 |
| A03 冻结排版参考 | 已实现，主 Agent 已复验 | `LegacyProjectionGoldenTest.kt`、`LegacyReference.kt`、`legacy_projection_input.txt`、`legacy_layout_golden.tsv` |
| A04 建立有界读取证据 | 已实现，主 Agent 已复验 | `ReadBudgetHarness.kt`、`ReadBudgetTest.kt`、`tools/LimitedHeapReadProbe.java` |
| A05 接通 Android 测试 | 已完成 | `ReaderDeviceSuiteTest.kt` + `tools/run_device_tests.py`；真机 `dc39c31d` 运行 1 项通过，报告 `build/acceptance/20270101T072751Z-device-ReaderDeviceSuiteTest/` |
| A06 建立首屏与翻页基线 | 已完成（真书 30 次首屏 + 500 次真实翻页提交） | 30 次首屏：`build/acceptance/a06-benchmark-full-real2`；500 次翻页严格审计 `PageCommitCount=500`：`build/acceptance/a06-pageturn-500-commits`；TTID/帧/探针口径见 02 §6.3 |
| A07 注入并发与故障 | 已完成 | `FaultInjection.kt`、`OrderedFailureTest.kt`（5 项 JVM）、`OrderedFailureDeviceTest.kt`（真机 1 项）；JVM 5/5、设备 `OK (1 test)`，证据 `build/acceptance/a07-final-20270101T160402Z`、`build/acceptance/20270101T080039Z-device-OrderedFailureDeviceTest` |
| A08 守住旧校对出口 | 已完成 | `LegacyV2Exit.kt` 4 项 JVM 通过；`LegacyV2Archive.kt` + `ProfilePage`/`BackupRestoreSheet` 旧版导出入口已接入；真机 2 项通过（`editedBookWithoutSourceCanExitV2`、`legacyLibraryArchiveIncludesCurrentTextAndManifest`），报告 `build/acceptance/20270101T090002Z-device-LegacyV2ExitDeviceTest`；SAF 目标选择为人工入口，未把 API/设备测试等同于人工操作 |
| N01 定义源坐标 | 已完成（J） | `SourcePosition.kt`：`TextAnchor`、左闭右开 `SourceRange`、`AnchorAffinity`、`ChapterSpan`/`SourceAnchorIndex`（Long 偏移 + 二分定位）；`SourceAnchorTest` 4 项红绿，覆盖重分章、空章、末界、超 Int 与非法输入 |
| N02 同章绝对跳转 | 已完成（J+D） | `ReaderNavigationGate` 单调请求号；`PagedReader`/`ReaderVerticalView` 旧请求丢弃，发布页数缓存前校验当前请求；JVM `ReaderNavigationTest` 3 项通过；分页真机 `latestSameChapterRequestWins`、滚动真机 `latestSameChapterRequestWinsInVerticalReader` 各 1 项通过，归档 `build/acceptance/20270101T110347Z-device-ReaderNavigationDeviceTest`、`20270101T110413Z-device-ReaderNavigationVerticalDeviceTest` |
| N03 翻页与取消 | 已完成（J+D） | `PageTurnSession` 冻结邻页、单待办方向、token 一次性提交、触摸/后台/绝对跳转取消；JVM `PageTurnSessionTest` 9 项通过；真机 `interruptedTurnNeverCommitsTwice` 1 项通过，归档 `build/acceptance/20270101T111937Z-device-ReaderPageTurnDeviceTest`；JVM 全量 204 项、8 skip、0 fail（`build/acceptance/20270101T112013Z-normal`）；N02 分页回归通过（`build/acceptance/20270101T112040Z-device-ReaderNavigationDeviceTest`） |
| N04 跳转预览和回退 | 已完成（J+D） | `ReaderJumpHistory` + `JumpPreviewSession`；拖动锁定口径并冻结起点，预览不入栈不改正式进度，松手单次入栈，取消不入栈，返回按当前章界重新解析源偏移；JVM `ReaderJumpSessionTest` 11 项通过；真机 `previewDoesNotChangeHistory` 1 项通过，归档 `build/acceptance/20270101T112715Z-device-ReaderJumpPreviewDeviceTest`；JVM 全量 215 项、8 skip、0 fail（`build/acceptance/20270101T112649Z-normal`）；N03 设备回归通过（`build/acceptance/20270101T112615Z-device-ReaderPageTurnDeviceTest`） |
| N05 可见位置持久化 | 已完成（J+D，v2 页首/段首锚点） | `ReaderProgressSession` 只推进已绘制可见锚点、后台/退出刷新最新快照、旧保存拒绝；`LocalBook.lastReadSeq` 持久化，`updateProgress` 序号校验；JVM `ReaderProgressSessionTest` 8 项通过；真机 `lastVisibleWinsAfterRestart` 1 项通过，归档 `build/acceptance/20270101T113151Z-device-ReaderProgressPersistenceDeviceTest`；JVM 全量 223 项、8 skip、0 fail（`build/acceptance/20270101T113219Z-normal`）；N04 设备回归通过（`build/acceptance/20270101T113300Z-device-ReaderJumpPreviewDeviceTest`） |
| N06 阅读量与完成语义 | 已完成（J+D，v2） | `ReadingSessionLedger` 按可见源区间并集计字数、跳转缺口与回读不重复计；`LocalBook.isFinished` 显式完成标志并与百分比分离，分页越界/自动阅读末尾/元数据状态写入；`ChapterFile.markComplete` 通知封存；JVM `ReadingSessionLedgerTest` 8 项通过；真机 `jumpsDoNotInflateReading` 1 项通过，归档 `build/acceptance/20270101T114203Z-device-ReaderReadingAccountingDeviceTest`；JVM 全量 231 项、8 skip、0 fail（`build/acceptance/20270101T114243Z-normal`）；N05 设备回归通过（`build/acceptance/20270101T114317Z-device-ReaderProgressPersistenceDeviceTest`） |
| N07 同句换版式 | 已完成（J+D，v2 页/段锚点组合） | `RelayoutFocusSession` 首次变更锁定焦点、900 ms burst 合并、旧 generation 拒绝与取消恢复；分页按冻结锚点 `pageOf`、滚动重定位焦点段落；JVM `RelayoutFocusSessionTest` 6 项通过；真机 `relayoutKeepsOriginalFocus` 1 项通过，归档 `build/acceptance/20270101T114701Z-device-ReaderRelayoutFocusDeviceTest`；JVM 全量 237 项、8 skip、0 fail（`build/acceptance/20270101T114939Z-normal`）；阶段 1 累计 10 个设备套件通过，A05 竞态修复后重跑归档 `build/acceptance/20270101T114915Z-device-ReaderDeviceSuiteTest` |
| S01 范围读契约 | 已完成（J） | `TextSnapshot`/`TextRangeSource`/`BoundedTextSnapshot`/`TextSnapshotCursor`/`TextSnapshotTruncatedException`；开放尾 0、封存尾 -1、短读实量、溢出安全与截断异常；JVM `TextSnapshotContractTest` 7 项通过；JVM 全量 244 项、8 skip、0 fail（`build/acceptance/20270101T120230Z-normal`） |
| S02 连续正文与校验 | 已完成（J+P 计数证据） | `TextContentFile`：40 字节头 + 分块 SHA-256 表 + UTF-16LE 正文 + 84 字节尾（整文/源摘要与封存长度）；热开不扫正文、窗口读取校验触及块、`verifyAll` 全量校验；JVM `TextContentFileTest` 6 项通过（含 `rangeReadRejectsCorruptedMiddle`）；JVM 全量 250 项、8 skip、0 fail（`build/acceptance/20270101T120525Z-normal`） |
| S03 元数据事务 | 已完成（D） | `ContentMetadataStore`：schema v2 全部核心表与索引、私有路径/文件已提交上界/片段与章节连续性校验、`publishRoot` 事务 CAS、`readRoot` 一致快照、v1→v2 迁移；真机 `ContentMetadataDeviceTest` 3 项通过，归档 `build/acceptance/20270101T121836Z-device-ContentMetadataDeviceTest`；负对照移除两级 CAS 后 `revisionRootPublishesOnce` 失败，恢复复验通过；JVM 250 项、8 skip、0 fail（`build/acceptance/20270101T121857Z-normal`） |
| S04 租约和并发 | 已完成（J+D） | `SnapshotLeaseManager`：引用计数租约、LRU 只淘汰空闲、删除拒绝被租用句柄、释放/管理器关闭幂等、opener 异常无残留；`PerBookSerialGate` 同书串行、跨书并行；JVM `SnapshotLeaseManagerTest` 4 项通过；真机 `ContentLeaseDeviceTest.leasedReadersSurviveEviction` 通过（`build/acceptance/20270101T122204Z-device-ContentLeaseDeviceTest`）；JVM 全量 254 项、8 skip、0 fail（`build/acceptance/20270101T122228Z-normal`） |
| S05 版本和位置分离 | 已完成（J+D） | `ContentReadingPosition`/`ContentBookmark`/`PositionWritePolicy` + `ContentMetadataStore` 位置书签 API：仅存 book+revision+绝对 UTF-16 偏移+affinity+writeSequence，不存页码/章序；只接受当前修订、严格递增序号与 CAS 更新，旧修订/迟到保存拒绝，越界抛错；书签按修订锚定、删书签只删关联；JVM `ContentPositionTest` 2 项、真机 `ContentPositionDeviceTest.structuralChangeLeavesSourceUntouched` 1 项红转绿（`build/acceptance/20270101T122803Z-device-ContentPositionDeviceTest`）；2 章改 4 章后 `.slb3` 字节/长度/SHA-256 不变，位置书签仍命中原句；JVM 全量 256 项、8 skip、0 fail（`build/acceptance/20270101T122823Z-normal`） |
| S06 书架与会话绑定 | 已完成（D，v3 数据层绑定；UI 接入留阶段 6） | `ContentShelf`：`ShelfBookMetadata`/`ShelfImportTask`/`ShelfBookEntry`/`ShelfSnapshot`/`ShelfSession`/`ShelfSessionBinding`；仅由已提交根或显式任务产生行，失败/仅元数据书不显示为 Ready；绑定继续阅读（仅匹配活动修订的位置）、分组、排序、封面与锁定/隐藏组；锁定或切组/隐藏组/根变更使旧会话失效；真机 `ShelfBindingDeviceTest.shelfReflectsCommittedVersionOnly` 1 项红转绿（`build/acceptance/20270101T123305Z-device-ShelfBindingDeviceTest`）；关联复跑 ShelfCategoryTest 5 项、ShelfOrderMathTest 9 项、PrivacyLockStoreTest 6 项通过；JVM 全量 256 项、8 skip、0 fail（`build/acceptance/20270101T123336Z-normal`） |
| I01 单次打开和样本回放 | 已完成（J+D） | `SingleOpenImportSource`：`ImportEncodingProbe`（BOM 优先、UTF‑16 无 BOM 启发式、UTF‑8 校验/GB18030 回退）+ `SingleUseTextSource` 单次打开 + `ProbedTextStream` 原字节回放与一次性解码 Reader；`BookRepository.import` 接入同一路径，`BookOpener.buildFromReader` 替代旧 `buildFromStream`；JVM `SingleOpenImportSourceTest` 2 项、真机 `SingleOpenImportSourceDeviceTest` 2 项（含 7 种编码、真实 `BookRepository.import` 4 种编码与 `importBatch` 批量导入）红转绿，归档 `build/acceptance/20270101T123950Z-device-SingleOpenImportSourceDeviceTest`；`LegacyV2ExitDeviceTest` 2 项回归通过（`build/acceptance/20270101T123910Z-device-LegacyV2ExitDeviceTest`）；JVM 全量 258 项、8 skip、0 fail（`build/acceptance/20270101T124007Z-normal`） |
| I02 坏字节和编码重选 | 已完成（J+D，只读解码层） | `ImportDecodeSession`：`SourceDecodeSession` 区分块尾等待、EOF 截断（`TruncatedTail`）与流内坏字节（`MalformedBytes`），报告绝对字节偏移/数量/处理方式；非最终与最终批次主动保留尾部未完整前缀（UTF‑8 后缀、UTF‑16 代理对对齐、GB18030 序列扫描），坏字节起点候选探测兼容 JVM/Android 位置差异；`ImportEncodingCandidates` 低置信度候选片段与 BOM High 候选；`BookEncodingSelections` 按书重选并重试；JVM `ImportDecodeSessionTest` 3 项、真机 `ImportDecodeDeviceTest.decodeFailureIsNotEof` 1 项红转绿，归档 `build/acceptance/20270101T124853Z-device-ImportDecodeDeviceTest`；JVM 全量 261 项、8 skip、0 fail（`build/acceptance/20270101T124915Z-normal`）；尚未接入写草稿/切根导入事务（I06） |
| I03 原文规范化边界 | 已完成（J） | `OriginalTextNormalizer`：`SourceTextNormalizer` 只去文件头 BOM、CRLF/CR→LF 且跨块挂起 CR，保留缩进/空行/内部 BOM/连接符/组合音标/代理对；`sourceUtf16Length` 按原始 UTF‑16 码元、UTF‑16LE SHA‑256 流式摘要、`NormalizedOffsetMap` 绝对源偏移映射；JVM `OriginalTextNormalizerTest` 3 项红转绿（含 `originalTextKeepsJoinersAndWhitespace`、1/2/3/5/整段步长下文本/摘要/每个规范化偏移完全一致、仅文件头 BOM 删除）；JVM 全量 264 项、8 skip、0 fail（`build/acceptance/20270101T125133Z-normal`）；跨块搜索由 Q02 后续复验 |
| I04 物理行增量事件 | 已完成（J+P，桌面 JVM 计数证据） | `PhysicalLineScanner`：`LineStartedEvent`/`LineFragmentEvent`/`LineEndedEvent`、`WhitespaceEvidence`；固定 4096 码元片段与 64 码元标题证据，超长行/全空格行换行前冲刷；源区间、缩进、宽度、空白计数/范围、空白行与标题候选；JVM `PhysicalLineScannerTest` 3 项红转绿（含 `oversizedLinesFlushBeforeNewline`，2M 甲行/2M 空格行/2000 硬折行/标题截断与空白范围）；全量门禁 267 项、8 skip、0 fail（`build/acceptance/20270101T125433Z-normal`）；4,000,000 码元实测 83 ms、978 个片段；无新增真机项 |
| I05 稳定前缀交接 | 已完成（J+D，前缀交接层） | `StablePrefixImport`：`PrefixImportBuffer` 文件追加 UTF‑16LE、`PrefixTextSnapshot` 固定 `readableEnd`/`sealed` 与开放尾 0/封存尾 -1、`PrefixSnapshotHandle` 包装 S04 租约、`PrefixImportSession` 发布 `generation/sourceBytes/readableCodeUnits/confirmedTitles/sealed/failure`；`awaitChange` 用 `CompletableDeferred` 挂起、按批唤醒并返回最新状态，`appendBatch` 一批一个代；旧快照文本与尾语义稳定；JVM `StablePrefixImportTest` 3 项（首窗不等章尾、慢源挂起、空书/失败与 EOF 区分、批合并、旧快照稳定）、真机 `StablePrefixImportDeviceTest.firstWindowDoesNotWaitForChapterEnd` 1 项红转绿（`build/acceptance/20270101T125732Z-device-StablePrefixImportDeviceTest`）；JVM 全量 270 项、8 skip、0 fail（`build/acceptance/20270101T125756Z-normal`）；尚未接入 I06 取消/重试/封存事务与 UI |
| I06 取消、重试与封存 | 已完成（J+D） | `ContentImportTransaction` + SQLite schema v3 `import_drafts`：草稿独立持久化、`beginOrResume` 来源核对/重建/续作、`ImportFaultPoint` 样本/正文/校验/切根故障注入保留旧根、`cancel` 保留草稿、`TextContentFiles.writeFromNormalizedFile` 有界流式封存、`verifyAll` 后由 `commitImportedBook` 单事务登记文件+修订+结构+根 CAS、成功清理且二次 finalize 不重发、根已是目标时恢复清理；真机 `ImportTransactionDeviceTest` 2 项、JVM `ContentImportTransactionTest` 2 项通过（负对照切根前故障后移导致活动根被改、测试失败后恢复）；真机归档 `build/acceptance/20270101T130259Z-device-ImportTransactionDeviceTest`；S03/S05/S06 真机回归通过（`...130323Z`/`...130326Z`/`...130328Z`）；JVM 全量 272 项、8 skip、0 fail（`build/acceptance/20270101T130353Z-normal`）；低存储以 IOException 注入模拟，未做真实磁盘耗尽；尚未接入 UI 导入入口 |
| C01 容忍编号空白 | 已完成（J） | `ChapterMatchView` 1:1 匹配视图（全角数字/横向空白规范化、修剪后候选范围与长度）；`ChapterTitles.matches` 压缩视图；`TextPreprocessor`/`TocRuleStore.preview`/`chooseTocRule` 共用候选与规范化并映回原行；内置规则允许 `第` 后/数字间/单位前空白不跨行，补序言/尾声/番外空白形式；JVM `ChapterSpacingTest` 红转绿，覆盖 6949–6951、缩进长度、特殊标题、正文引用、换卷重置与相邻标题不吞并；JVM 全量 273 项、8 skip、0 fail（`build/acceptance/20270101T131047Z-normal`）；无新增真机项 |
| C02 重复标题组 | 已完成（J） | `ChapterHeadingGrouping`/`ChapterHeadingGrouper`：规范化标题键（全角数字/空白/前导零/分隔符/副标题标点）仅合并相邻、同卷、等价且前一标题无有效正文的标题，保留全部逻辑章与源范围，同卷同号未合并报冲突待复核，特殊标题独立；JVM `ChapterGroupingTest` 2 项红转绿（`adjacentEquivalentHeadingsOnly` 12→9 组；相邻 0001 合并、第 3 章异副标题冲突、第 5 章各有正文不合并、隔卷不冲突、链式合并且 ID 顺序不变）；实书第 10/11、93/94 行仅本地读取核对模式并以合成标题覆盖，未入库真实原文；JVM 全量 275 项、8 skip、0 fail（`build/acceptance/20270101T131346Z-normal`）；无新增真机项 |
| C03 真实章节不按字数拆分 | 已完成（J+P，桌面 JVM 流式证据） | `ChapterSegmentation`/`LongChapterSegmenter`：标题行结束即 `ChapterOpened`（不等整章/封存），下一标题/finish 关闭；章范围/正文范围按绝对 UTF‑16 偏移无缝覆盖，长前言与无标题全文成前言章；>25k 仅 `suspectedMissingHeading` 不续章；稳定 ID `ch-N`；JVM `ChapterSegmentationTest` 2 项红转绿（10k/30k/500k/2M 单章 1 个身份；长前言+短长短 4 章按 1/17/4096/全文切块范围覆盖，首章提前开放，旧 v2 仍拆 30k 章；流式 13M+28.5M 码元单章保持 1 章，实测 302 ms）；JVM 全量 277 项、8 skip、0 fail（`build/acceptance/20270101T131807Z-normal`）；无新增真机项 |
| C04 无标题回退 | 已完成（J） | `TocFallback`：发现标题优先、零命中未封存不决定、后半本标题覆盖按节请求并提示替换；封存零标题可按整篇或显式 10k 虚拟节；段落尾/句尾/安全字素边界切点，避免拆代理对/组合音标/ZWJ emoji；虚拟节 `virtual=true` 不导出、范围连续、原文长度不变；JVM `TocFallbackTest` 2 项红转绿，覆盖 35k 四节、60k 六节、段尾/句尾/emoji 优先级；JVM 全量 279 项、8 skip、0 fail（`build/acceptance/20270101T132003Z-normal`）；无新增真机项 |
| C05 同一份识别规格 | 已完成（J+D） | `SegmentationSpec`/`SegmentationEngine`/`SegmentationSpecCodec`：初导/抽样/全文预览/应用/重开共用规格；默认整行、捕获组源范围映射、可选捕获回退、手动规则优先、非法正则/越界捕获/缺失规则拒绝、长度边界、digest 包含有效规则/选项使旧预览 stale、抽样 `completeScan=false` 不可应用；JVM `SegmentationSpecTest` 2 项与真机 `SegmentationSpecDeviceTest.previewUsesAppliedSpec` 1 项红转绿，归档 `build/acceptance/20270101T132309Z-device-SegmentationSpecDeviceTest`；JVM 全量 281 项、8 skip、0 fail（`build/acceptance/20270101T132336Z-normal`）；v2 旧入口隔离，接入切换留阶段 6 |
| C06 重分章与手工修正 | 已完成（J+D，未提交） | `StructureDraft`/`StructureDraftEditor`/`StructureDraftPolicy` + SQLite v4 `structure_drafts`/`structure_draft_chapters`/`structure_draft_mappings`：完整草稿绑定 book/revision/baseStructure/specDigest；忽略/拆分/合并/改名/撤销；未变 ID 保留、拆分与合并映射记录；`commitStructureDraft` 单事务校验新鲜度（修订/结构/规则）并仅切 active_structure，正文文件/修订/摘要/位置/书签不变；JVM `StructureDraftTest.staleStructureDraftCannotCommit` 通过（实现后补测试；禁用 staleReason 负对照失败后恢复通过）；真机 `StructureDraftDeviceTest.staleStructureDraftCannotCommit` 通过（`build/acceptance/20270101T231445Z-device-StructureDraftDeviceTest`）；全量门禁 282 项、8 skip、0 fail（`build/acceptance/20270101T231615Z-normal`）；按新规则未单独提交 |
| C07 目录诊断与交互 | 已完成（D+P，设备计时证据） | `TocListController`/`TocTitleBackfill`：稳定 ID 选择跨筛选/滚动/补名保持；切片可见行；补名仅每空白标题一次有界 `readInto`（首个有效正文片段，可取消）；诊断缺号/倒序/重复/空章/疑似漏章；批量改名预览可取消/应用/撤销且不删条目；真机 `TocListDeviceTest.filteredTocKeepsStableSelection` 通过（`build/acceptance/20270101T231837Z-device-TocListDeviceTest`，12,000 条、24 次补名读取、取消只填 1 条、改名前后 12,000 条）；12,000 条 × 100 次操作实测 88 ms（总 186 ms）；未新增 JVM 测试 |
| C08 实书目录审计 | 已完成（J+H） | `RealNovelTocAuditor`：编号/标题/卷号/首部密集目录/全书分布评估；空格与全角编号、中文卷号、`body-reference` 与 `front-matter-toc` 拒绝、相邻等价标题合并、同号异副标题冲突诊断；`AnnotatedNovelAudit.kt` 移至主源集；JVM `RealNovelTocAuditTest.realNovelBoundariesMatchAnnotations` 通过（合成标注样本 33 边界、6950–6976 共 27 个带空格边界及相邻正文、10/11 合并、93/94 冲突、同数同末章号错误边界仍被 diff 报出；实书 534,520 行审计 582 ms、13,875 边界、13,880 候选、13,660 组、末章号 10,488）；全量门禁 283 项、8 skip、0 fail（`build/acceptance/20270101T232421Z-normal`）；无新增真机项 |
| F01 投影游标 | 已完成（J） | `ReadingCursor`/`ReadingProjection`：事件（opened/content/closed）携带角色/源范围/映射/断行提示；仅 LF 或 `finish` 结束段落、片段尾不造伪段尾；事件文本复制不受缓冲复用影响；六种段落角色；JVM `ReadingProjectionTest.cursorDoesNotInventParagraphEnd` 通过（实现后补测试；经编译与源偏移断言修正）；全量门禁 284 项、8 skip、0 fail（`build/acceptance/20270101T232724Z-normal`）；无真机项 |
| F02 基础整理与原文模式 | 已完成（J+D） | `BasicReadingFormatter`：普通段隐藏原缩进并只加一次用户缩进（不叠加）、100 空行折叠且无空段、标题后空行→1 语义间隔、对白/分场/分隔符/书信/作者附言行保留不合并、原文模式保留原缩进、`renderOriginal` 原文导出不变、格式化幂等且 Basic↔Original 切换无累积；JVM `BasicReadingFormatterTest.basicFormatIndentsExactlyOnce` 与真机 `FormattingDeviceTest.basicFormatIndentsExactlyOnce` 通过（`build/acceptance/20270101T232939Z-device-FormattingDeviceTest`）；全量门禁 285 项、8 skip、0 fail（`build/acceptance/20270101T233001Z-normal`） |
| F03 不可见字符分类 | 已完成（J） | `InvisibleTextProjection`：仅 NUL/非显示 C0/C1/DEL 在投影隐藏并计数（按码点计数 + 源范围）、U+00A0/202F/2060/200B/200D/200C/00AD/FEFF/变体选择符/方向控制符/U+FFFD 保留并映射源偏移；NBSP 类前后不可软断、ZWJ 序列不拆、ZWSP/软连字符可断；JVM `InvisibleTextProjectionTest.invisibleCharactersCarrySemantics` 通过（实现后补测试）；全量门禁 286 项、8 skip、0 fail（`build/acceptance/20270101T233131Z-normal`）；无真机项 |
| F04 源范围双向映射 | 已完成（J） | `SourceProjectionMap`/`SourceProjectionMapBuilder`：Visible/InsertedIndent/HiddenIndent/HiddenControl/CollapsedBlank/Replacement runs；投影↔源范围/偏移双向映射、隐藏与折叠空区间、插入零长度源边界与 affinity、替换整组回映全部源范围、代理对/ZWJ 码元级映射、源基线平移；JVM `SourceProjectionMapTest.hiddenCollapsedInsertedRanges` 通过（实现后补测试；边界/吸附期望修正后通过）；全量门禁 287 项、8 skip、0 fail（`build/acceptance/20270101T233537Z-normal`）；无真机项 |
| F05 配置与局部索引 | 已完成（J+P，桌面 JVM 计数/命中率证据） | `ProjectionConfig`/`BookProjectionConfigStore`/`ProjectionIndexCache`：按书覆盖全局、theme 不进 key、key 含 mode/indent/simplified/wordList/rules；常见缩进按规则重算，仅异常段与稀疏重放点缓存，条目/字节双上限超限拒绝并按需重放；删除派生缓存后显示/映射/人工修正一致；日夜切换不变、简繁只转一次、原文导出不变；JVM `ProjectionIndexCacheTest.mappingCacheCanBeDiscarded` 通过（实现后补测试；期望修正后通过；10,001 段、缓存 50 条/4166 字节、拒绝 967、hits 50；字节上限 2048→25 条/2024 字节/拒绝 9976）；全量门禁 288 项、8 skip、0 fail（`build/acceptance/20270101T233822Z-normal`）；无真机项 |
| L01 统一有效版心 | 已完成（J+D） | `LayoutSessionFactory`/`EffectiveLayoutInputs`：按 density×fontScale 解析字号/行高/字距/段距、按 density 解析版心与页眉脚保留区、FontResolver 实际字体 key、转换/标点/规则版本入 key；Preview/Pagination/Scroll/Counting 同一不可变输入；JVM `LayoutInputsTest.sharedLayoutInputsUsePixels` 与真机 `LayoutInputsDeviceTest.sharedLayoutInputsUsePixels` 通过（实现后补测试；真机 density=2.75/fontScale=1.0→正文 49.5px/标题 66px/版心 1036×2232px/段距 39.6px，fontScale×1.3 分页与滚动段距一致，归档 `build/acceptance/20270101T234433Z-device-LayoutInputsDeviceTest`）；JVM 全量 289 项、8 skip、0 fail（`build/acceptance/20270101T234502Z-normal`）；现有 v2 读端仍在自身路径换算，接入留阶段 3 后续与阶段 6 切换 |
| L02 普通段逐行等价 | 已完成（J） | `OrdinaryLineBreaker` 复用 `ParagraphLayouter` 贪心/末行修补/触发检查/局部 Knuth–Plass，`knuthPlassTriggerCount` 计数，`firstDivergence` 逐宽逐段逐行报告首差异；JVM `OrdinaryLineBreakerTest.ordinaryLinesMatchLegacyProjection` 通过（实现后补测试；四宽首分歧均无、行数/触发 60/0、51/0、51/0、47/1；L01 派生配置复现 width=300；单行 endOffset 负对照与九种版式标志翻转校验）；全量门禁 290 项、8 skip、0 fail（`build/acceptance/20270101T234828Z-normal`）；无真机项 |
| L03 字素和窄屏保底 | 已完成（J+D） | `ParagraphLayouter`：组合音标/变体选择符/ZWJ/ZWNJ/emoji 修饰符/标签序列不拆，区域指示符成对，词连接符与 NBSP 不换行；回退顺序为合法软断→`canBreakRelaxed` 放宽词边界→最小不可断单元整行；`overwideClusterCount`/`lastOverwideClusterStart/End` 报告超宽簇；JVM `GraphemeBreakTest.emergencyBreakAlwaysAdvances` 通过（实现后补测试；负对照禁用字素边界后失败于簇内断点，恢复后通过；1..60em 穷举）与真机 `GraphemeBreakDeviceTest.emergencyBreakAlwaysAdvances` 通过（`build/acceptance/20270101T235440Z-device-GraphemeBreakDeviceTest`，1..48em 穷举）；全量门禁 291 项、8 skip、0 fail（`build/acceptance/20270101T235507Z-normal`）；既有普通段黄金无回归 |
| L04 巨段有界贪心 | 已完成（J+P，桌面 JVM 有界工作区证据） | `ParagraphStreamLayout.kt`：≤600 码点走 v2 普通路径（含局部 DP），>600 走有界窗口贪心；`ParagraphLayouter.layoutWindow(text, contentStartChar, baseOffset, paragraphEnd, leadingRunParity)` 从内容起点断行、偏移以段落为基准、窗口尾不触发末行修补与 DP；`StreamingParagraphLayouter` 固定 `windowCodePoints`（默认 2048）+64 码元上下文，跨 append 代理对挂起、跨窗携带词长/标点奇偶，非 EOF 只提交前 L−2 行，EOF 才做真实段尾修补；`ParagraphLineRange` 输出段落相对范围/hang/行序/段尾/首行标志，`linesEmittedBeforeFinish`、`peakBufferedCodePoints`、`peakWorkingCodePoints` 供证据；JVM `StreamingLineTest.longParagraphIndependentOfReadSize` 红转绿（红灯在整段缓冲桩上因 601 码点未走有界路径/未增量发射/峰值超预算失败；负对照不保留末两行后失败于末行 `isParagraphEnd` 与修补范围，恢复后通过）；599/600/601 路由、5 种读块逐行一致、7 种 10k 模式窗口 256/1024 × 块 1/13/1024/65536 与完整贪心参考一致、601 字末两行 9+2 修补、500k 长英文 13,514 行与 2M 无标点 100,001 行峰值缓冲 4096/含上下文 4160 码点、桌面 JVM 26–40 ms/45–48 ms（整段参考 45/91 ms）；关联回归共 16 项通过，归档 `build/acceptance/20270102T035229Z-L04-jvm`；尚未接入分页/滚动/计页消费者 |
| L05 同一行流三种输出 | 已完成（J+P，桌面 JVM 计数/重放证据） | `LineStream.kt`：`ParagraphLineStreamSession` 以 L04 `StreamingParagraphLayouter` 为唯一断行生产者，`LineCountSink` 只计数、`LinePlanSink`→`ParagraphBreakPlan` 保留行末/悬挂/弹性计划、`visibleLines` 才物化 `TextLine`；`ParagraphLayouter.layoutRanges` 只断行不建框、`materializePlannedLines` 按计划直接 `buildLine` 不重断；`openSummary` 恒 `complete=false/exactCount=false`，`finish` 才精确；JVM `LineStreamTest.countPlanAndDrawUseSameBreaks` 红转绿（负对照计数忽略首行失败于 501 vs 500，恢复后通过）；body/title、长/短四例计数=计划=独立断行，计划重放与完整实排逐数组一致，损坏计划 endOffset-1 可见，显示只物化可见行，100k 码点 4,763 行计数 14 ms；关联回归 17 项通过，归档 `build/acceptance/20270102T040343Z-L05-jvm`；分页/滚动/计页消费者接入留 P、H、V |
| P01 共享垂直状态机 | 已完成（J） | `PageAssembler.kt`：`PageBlockRole`/`PageBlock`/`PageBreakpoint`/`PageSlice`/`PageAssembly`；`assemble`/`countPages` 共用单一循环与 0.01px 精度，页顶不重复段距、标题 keep-with-next、三行短段/≥2 行段保护、寡妇回带同时恢复行游标/页内行数/y，高标题与超大行放宽后仍消费可见行且无空页；JVM `PageAssemblerTest.pageAssemblyMatchesCount` 红转绿（负对照禁用回带失败于 1+2 vs 2+1，恢复后通过）；30px 恰好 3 行、29.98px 1+2 行；标题跟随 3 页、三行短段 3 页、寡妇回带 3 页/关闭控制 2 页、高标题 6 页、100px 行 1 页、续段 4 页；与 L04/L05 合计 3 项通过，归档 `build/acceptance/20270102T041441Z-P01-jvm`；无新增真机项，生产入口替换留 P02/P03/R02 |
| P02 页归属与反查 | 已完成（J） | `PageSourceMap.kt`：`PageSourceIndex.build` 生成归属/绘制分离的页区间与零页节点归属；相邻页共享半开边界、末页到章末、可读章独立起页、隐藏前缀/间隔/空白尾归前一页或首张可读页、零页章并入下一可读页前缀或上一末页，整书无重漏；`pageOfSourceOffset`/`pageOfDrawOffset`/`chapterFirstPage` 查询；JVM `PageSourceMapTest.pageSourceIntervalsPartitionChapter` 通过（测试与实现同批，负对照归属=绘制失败于 `hidden node 1 in ch-a is not owned by any page` 后恢复通过）；页首 0/10/23 与偏移 22 归页 1、逐码元 0..139 正反查、8 页 [0,140) 连续、零页章 ch-c/ch-e/ch-h 归属 4/5/7、隐藏节点 node:1..4 归属、全隐藏书 0 页/`unownedRanges=[0,20)`、非法区间拒绝；与 P01/L05 合计 3 项通过，归档 `build/acceptance/20270102T042206Z-P02-jvm`；无新增真机项，接入分页缓存/跳页留 H02/P04/P06 |
| P04 可恢复检查点 | 已完成（J） | `CheckpointReplay.kt`：版本化 `PageCheckpoint` 保存页序号/段落与行游标/源偏移/安全重放点/段行数/pendingTail/标点奇偶/拉丁词状态/开放段与首行标志，`CheckpointCodec` 重开往返；`ChapterReplayPager.paginate/replay` 顺序页与检查点回放共用 L04 行流/P01 装页，回放仅重排当前段剩余行与后续段落并从检查点页起装配；JVM `CheckpointReplayTest.checkpointReplayEqualsSequential` 通过（红灯先于实现；负对照忽略行游标失败于 77 vs 78 页，恢复后通过）；6,851 码点巨段 306 行 + emoji/组合字符巨段 + 两短段共 78 页、61 个段中页首，78 个检查点往返后逐一回放后续页序号/源偏移/逐行引用与顺序排版一致，回放合计约 101 ms；缺失源偏移/pendingTail 错 Mismatch，键/修订/版本/章变化 Stale，`lineCountOnlyLookup`→NeedsPlan；与 P01/P02 合计 3 项通过，归档 `build/acceptance/20270102T043401Z-P04-jvm`；无新增真机项，预算/坏点留 P05、窗口重放加速留 K06 |
| L06 可变资源所有权 | 已完成（J+D，主 Agent 已集成复验） | `LayoutResources.kt`+`ParagraphScratch`/`ParagraphLayouter`：线程独有可变区、跨线程冻结结果、256KiB 复用预算、取消信号、7 个入口 try/finally 收缩、layouter 自有 elastic 结果；JVM 红灯 16924800>262144/elastic 2.5 vs 0.0 转绿，负对照不收缩与共享 scratch 均失败，45+17 项回归通过；主 Agent 最新树 51 项 JVM + 真机 `OK (1 test)`（`20270102T045844Z-device-LayoutOwnershipDeviceTest`）；JVM 2M 峰值 84,097,664→84,992 B/51 ms，真机 500k 峰值 21,024,800→84,992 B；直接整段入口瞬时峰值仍 O(n)，流式入口有界 |
| H02 前缀空洞和反查 | 已完成（J） | `PageProgress.kt`：`PageProgressIndex` 未知≠0、Long 前缀防溢出、正查/二分反查跳过零页章、局部进度不冒充全局精确、动态计数与空书处理；JVM `PageProgressTest.unknownIsDifferentFromZero` 通过（负对照未知当 0 失败于 8 vs null，恢复后通过）；`[3,0,5,?]` 全局第 4 页→章 2、第 3 章第 2 页→全局 5、`[Long.MAX_VALUE,1,0]` 溢出保护；集成 51 项 JVM 通过（`20270102T045836Z-phase3-L06-H02-P05-jvm`）；无真机项 |
| P05 预算和坏点恢复 | 已完成（J+P，桌面 JVM 字节/时间证据） | `CheckpointStore.kt`：16 页间隔/1KiB 单条/4MiB 每书/32MiB 全局，超限不截断回退安全点，远端间隔 16→512 加倍，触发淘汰后失配远端不再写入，坏片/错键移除并回溯更早检查点或章首(-1)，命中率与重放行数统计；JVM `CheckpointBudgetTest.oversizeCheckpointNeverTruncates` 通过（负对照允许超限写入失败于 `Stored(costBytes=1116)`，恢复后通过）；100k 页保留 4217 条/4.187MB/淘汰 3783，单章 6250→320 条/间隔 512/19 ms，9 书 45k 尾点保留 33768 条/33,497,040B/淘汰 11232/16.1 s；集成 51 项 JVM 通过（`20270102T045836Z-phase3-L06-H02-P05-jvm`）；无真机项 |
| H01 位置和进度范围 | 已完成（J，主 Agent 已集成复验） | `PageInfo.kt`：`BookPageInfo` 分离恢复锚点/屏尾占比/章页/全书页与可信度；100% 仅封存末屏、首屏与单页首开 0%、完成标志独立、导入中/未封存不发布全书页、同版本相除、索引不一致扣留全书页、滚动参考页/无版心退回百分比；子 Agent 红灯 15/15、绿灯 15/15、41 项回归、两项负对照；主 Agent 整合复验 44 项（`20270102T052512Z-phase3-H01-P03-jvm`）；无真机项，页眉脚接入留 H03 |
| P03 按需取页和预取 | 已完成（J+P，已有 L04 巨段首屏行证据；单巨段精确页装配留 V01/H04） | `PageWindowCache.kt`：段落懒扫描与稳定页判定、`knownPageCount` 不自扫、首屏 500k+ 章只读 4 段/306 字符 3 ms、同章±2/下一章首页/小前章末页预取、文本/行/图片字节预算与远端淘汰、`trimMemory` 保留当前页并挂起预取、`resumePrefetch` 恢复；JVM 测试通过（负对照无淘汰失败于 `cache bytes 12144 <= budget 10560 after page 3` 后恢复）；单巨段 600k 仅喂 4096 字符发射 172 行；整合 44 项通过（`20270102T052512Z-phase3-H01-P03-jvm`）；无新增真机项 |
| P07 跨章回翻 | 已完成（J+D，P 证据） | `CrossChapterBackSession.kt`：章首页请求上一章；缓存命中即时零扫描；未知章尾保持旧帧/进度并后台精确顺排，完成后只提交匹配 token 的 exact 末页；取消/换目标保持旧帧且忽略迟到结果、不跳书首；失败保留旧帧；真机实测末页行起点；JVM `CrossChapterBackSessionTest.previousLastPageIsExact` 通过（负对照倒凑 non-exact 失败后恢复），19 项相邻回归归档 `20270102T053950Z-P07-jvm`；真机 `20270102T053956Z-device-CrossChapterBackDeviceTest` `OK (1 test)` |
| H03 页眉脚状态 | 已完成（J+D，主 Agent 已集成复验） | `FooterStatus.kt`：状态优先级、可信度扣留、窄屏退回百分比、保留高度/等宽数字槽，宽屏/窄屏/128 组合真机稳定；子 Agent 红灯 5/5→绿灯 5/5、26 项回归、两项负对照；真机 `20270102T054621Z-device-FooterStatusDeviceTest` `OK (1 test)`；主 Agent 整合 29 项 JVM 通过（`20270102T054912Z-H03-H04-jvm`）；UI 接入留 V 组 |
| H04 按需后台计页 | 已完成（J+P） | `PaginationScheduler.kt`：同键多 slot 单 job/单 work、优先级、CPU/IO 独立预算、批次取消、暂停/后台不阻塞提交、缓存章跳过、封存只调度缺失章、无 waiter 停止；JVM 测试通过（负对照禁合并失败后恢复）；与 H03 等 29 项整合通过（`20270102T054912Z-H03-H04-jvm`）；无真机项 |
| H05 连续调参防串写 | 已完成（J+D） | `RapidSettingsSession.kt`：锚点固定、请求序号、先查内存、防抖/松手只启动一次、旧结果不写页脚/清单、换色零断行；JVM 测试通过（负对照旧结果写入失败于 `old round must be ignored` 后恢复）；23 项回归归档 `20270102T055608Z-H05-jvm`；真机 `20270102T055615Z-device-RapidSettingsDeviceTest` `OK (1 test)`；UI 接入留 V04/V06 |
| H07 当前版式持久化 | 已完成（J+D） | `PaginationCacheStore.kt`：完整 key/manifest checksum/分片 SHA-256/边界/已完成范围/检查点、shard 与 manifest 原子发布、shard-only 不精确、坏片单删、密钥/旧版本/篡改拒绝、删缓存保留书库并重算一致；JVM 测试通过（负对照部分即全精确失败于 `partial cache must not be whole-book exact` 后恢复）；8 项回归归档 `20270102T061346Z-H07-jvm`；真机 `20270102T061357Z-device-PaginationCacheDeviceTest` `OK (1 test)` |
| V01 可交互首帧 | 已完成（D+P，独立第一帧路径/宿主；正式 ReaderScreen 接入未完成） | `ReaderFirstFrame.kt`/`ReaderFirstFrameHost.kt`：三路并行/单线程目标排版/Ready 后预热与后台任务/晚到目录不挪页/加载失败重试书尾空书；子 Agent 红灯 3/3→绿灯 3/3、负对照 Ready 前启动后台失败、恢复 3/3、88 项回归；主 Agent 整合 27 项 JVM 通过（`20270102T062501Z-V01-integrated-jvm`）；真机 `20270102T062118Z-device-ReaderFirstFrameDeviceTest` `OK (3 tests)`，首帧前 416 字符/章 182,877 字符，ready 85.1ms/commit 129.0ms 单轮；正式 UI/任务接入留后续 |
| H06 精确跳页 | 已完成（J+D，主 Agent 已集成复验；UI 未接入） | `ExactJump.kt`：已知前缀二分、未计前缀只提交第一缺失章 job、最后一页重放、越界反馈保持原页、拖动目标锁定/松手单条历史、switchKey 取消过期、反查不触发重放；子 Agent 红灯 2/2→绿灯 2/2、25 项回归、3 个负对照恢复；主 Agent 整合 25 项 JVM 通过（`20270102T062704Z-H06-integrated-jvm`）；真机 `20270102T062403Z-device-ExactJumpDeviceTest` `OK (1 test)`；ReaderScreen/滑条接入留 V 组 |
| V02 七种翻页 | 已完成（J+D，独立转场宿主；正式 ReaderScreen/PagedReader 接入留 V06） | `PageTransition.kt`/`PageTransitionHost.kt`：七种效果、统一手势/音量/热区/返回边缘提交、冻结页面动画、取消/重复/迟到统计、弱机/墨水屏/reduceMotion 降级；负对照立即提交失败 73 场景后恢复；JVM 通过（`20270102T095635Z-V02-V03-final-jvm`）；真机 5 项 `OK (5 tests)`（`20270102T094205Z-device-PageTransitionDeviceTest`） |
| V03 连续滚动 | 已完成（D+P，独立 Compose 宿主；正式 ReaderVerticalView 接入留 V06） | `ScrollLineGroups.kt`/`ContinuousScrollHost.kt`：有限行组、源锚点恢复、前插不漂移、跨章拼接、章导航；修复预取覆盖与 syncing 竞态；负对照重开行 590→0 失败后恢复；JVM 4 项（`20270102T095635Z-V02-V03-final-jvm`）；真机 `OK (1 test)`（`20270102T095643Z-device-ContinuousScrollDeviceTest`），20.51 屏/恢复 line 555/source 11265/intra 10.4/500k readCalls=1/whole=0 |
| V04 预设和显示环境 | 已完成（J+D，独立显示宿主；正式 ReaderSettingsSheet/ReaderScreen 接入留 V06） | `DisplayEnvironment.kt`/`DisplaySystemController.kt`/`DisplayAccessibilityHost.kt`：重排归因、书级/全局预设、大屏单栏、刘海/手势安全区、亮度常亮与系统栏恢复；负对照纸纹触发重排失败后恢复；JVM 绿灯（`100703Z`/`100753Z`）；真机 `20270102T100943Z-device-DisplayEnvironmentDeviceTest` `OK (1 test)`；未在真实刘海/折叠屏设备验证（X） |
| V05 基础可访问性 | 已完成（D+H 自动化，独立可访问宿主；真实 TalkBack 人工 H 未执行） | `AccessibilitySemantics.kt`/`AccessibleReaderHost`：仅可见页语义与逻辑顺序、隐藏/预取排除、对比度≥4.5、48dp、安全区、字体缩放、减少动态/触控/振动；负对照隐藏行进入语义树失败后恢复；JVM 绿灯；真机 `20270102T100913Z-device-ReaderAccessibilityDeviceTest` `OK (1 test)`；正式 ReaderScreen 接入留 V06/X05 |
| V06 新读端贯通 | 已完成（D+P，统一 v3 会话与独立宿主；正式 ReaderScreen 入口替换留 R02） | `NewReaderSession.kt`/`NewReaderHost.kt`：导入中目录、封存、规则/结构/版式/模式切换保持锚点、分页/滚动、跨章精确回翻、异步计页 generation/session fence、书架重开恢复；负对照绕过 fence 失败后恢复；JVM 绿灯 `20270102T101530Z-V06-jvm`；真机 `20270102T101644Z-device-NewReaderJourneyDeviceTest` `OK (1 test)`；未做实书/巨段 30 次 P50/P95 专项（R04/Z03） |
| 阶段 3 验收 | 已完成（待提交推送，随后核对远端） | 全量门禁退出 0：文档 133 链接、工具 47 项、8 夹具、JVM 339 项/8 历史 v3 跳过/0 失败（`build/acceptance/20270102T101745Z-normal`）；同一最新 APK 真机 37 类 48 项 `OK`（阶段 3 的 15 类 21 项 + 阶段 0–2 的 22 类 27 项，日志 `build/acceptance/phase3-device-*.log`）；阶段 3 验收记录见 02；已知边界（正式 UI 接入 R02、TalkBack/刘海人工 X/H、实书巨段专项 P95 R04/Z03、8 项历史 v3 阶段 6 转绿）保留；后续 G/U/K/M/X/Y/Z 等主线未开始 |
| Q01 跨窗查找 | 已完成（J+P，阶段 4 待最终统一提交） | `WindowSearch.kt`：普通词保留 m-1 重叠尾+Horspool 完整 Unicode 位移表、超长词 KMP 流式、绝对位置去重/非重叠、章范围隔离、结果上限/短读；JVM 测试与 T01 合计 2 项通过、负对照去重叠尾失败后恢复；证据见 02；归档 `20270102T103205Z-Q01-T01-jvm`；尚未接入 Q02 搜索 UI |
| T01 有界句子游标 | 已完成（J+P，阶段 4 待最终统一提交） | `SentenceCursor.kt`：流式批次、标点+闭合引号跨块保持、字素安全切批、超长簇单独降级、源范围完整；2M 无标点 31,250 批、峰值 65、约 65–71ms；JVM 测试/负对照/恢复归档 `20270102T103205Z-Q01-T01-jvm`；尚未接入 T02–T04 |
| Q02 显示搜索与原文搜索 | 已完成（J+D，阶段 4 待最终统一提交） | `ProjectionSearch.kt`/`SearchHost.kt`：DISPLAY 默认经 F04 映回源范围、SOURCE 隐藏命中警告、快照失效与重查、摘要字素裁剪、跨页高亮拆分；JVM 目标通过（实现遗留自中断子 Agent，隔离负对照 `hiddenSourceCount=0` 失败于 1 vs 0 后恢复），归档 `20270102T105959Z-Q02-neg-hidden`、`20270102T110015Z-Q02-restored-jvm`；真机 `ProjectionSearchDeviceTest` 前两轮暴露夹具越界/期望错误后修正，第三轮 `OK (1 test)` 归档 `20270102T105921Z-device-ProjectionSearchDeviceTest` |
| T02 跟随与手动浏览 | 已完成（J+D，阶段 4 待最终统一提交） | `TtsFollowSession.kt`/`TtsFollowHost.kt`：token=会话/正文版本/批次/emission、过期与重复回调丢弃、暂停/重读/换引擎失效旧指令、可见仅高亮不可见统一 reveal、翻页中延迟 reveal、手动浏览不改游标、回到朗读处、跨章等待前缀、未封存不判完成；JVM 红灯 `20270102T110408Z-T02-red-jvm`→绿色 `20270102T110527Z-T02-green-jvm`→负对照 `20270102T110549Z-T02-neg-stale-gate`→恢复 `20270102T110730Z-T02-restored-jvm`；真机 `PlaybackDeviceTest` 首轮因宿主 `snapshot()` 结构相等不重组超时，增加 `renderTick` 后 `OK (1 test)` 归档 `20270102T110705Z-device-PlaybackDeviceTest` |
| Q03 全书和跨书结果流 | 已完成（J+D，阶段 4 待最终统一提交） | `WindowSearchScanner`（Q01 `WindowSearch.search` 由其驱动，Q01 回归通过）+ `SearchStream.kt`/`SearchStreamHost.kt`：逐窗有界扫描、首条即发/后续按批、实际扫描进度、取消后零读取零发布、锁定/隐藏组/切书/修订变化失效并撤回命中、当前章/全书/跨书限域、命中绑定 revision 与书内源范围、N04 历史复用；JVM 红灯 `20270102T111312Z-Q03-red-jvm`→绿 `20270102T111606Z-Q03-green-jvm`→负对照 `20270102T111622Z-Q03-neg-cancel`、`20270102T111638Z-Q03-neg-fence`→恢复 `20270102T111653Z-Q03-restored-jvm`→最终 `20270102T111947Z-Q03-final-jvm`；真机 `SearchStreamDeviceTest` 真实 SQLite 书架 `OK (1 test)` 归档 `20270102T111904Z-device-SearchStreamDeviceTest` |
| T03 播放中断和睡眠设置 | 已完成（J+D，阶段 4 待最终统一提交） | `TtsInterruptionSession.kt`/`TtsInterruptionHost.kt`：六类中断分类、永久错误重试/跳过、来电与焦点丢失按匹配清除事件单次恢复、耳机断开需确认、用户暂停优先、睡眠定时虚拟时钟到期停止一次、语速/定时选择保留、迟到事件全部忽略并计数；JVM 红灯 `20270102T112144Z-T03-red-jvm`→绿 `20270102T112249Z-T03-green-jvm`→负对照 `20270102T112314Z-T03-neg-foreign-clear`→恢复 `20270102T112633Z-T03-restored-jvm`；真机 `TtsInterruptionDeviceTest` 归档 `20270102T112556Z-device-TtsInterruptionDeviceTest` `OK (1 test)`（真实 AudioManager 焦点请求=1；受保护 noisy 广播 sendBroadcast 被拒的 `SecurityException` 如实记录于 `20270102T112518Z-device-TtsInterruptionDeviceTest`，改为向已注册接收器直交同一 intent） |
| T04 自动阅读时钟 | 已完成（J+D，阶段 4 待最终统一提交） | `AutoReadClock.kt`/`AutoReadHost.kt`：分页从可见提交重启倒计时、慢预读只保留一个在途翻页、过期提交失效、暂停/交互/朗读/模式切换取消在途并重新对时、滚动按帧时间差整像素位移并钳制长停顿、速度缩放、未封存末端等待/已封存完成且完成后零驱动、朗读与自动阅读互斥优先级；JVM 红灯 `20270102T112934Z-T04-red-jvm`→绿 `20270102T113122Z-T04-green-jvm`→负对照 `20270102T113137Z-T04-neg-commit-timing`→恢复 `20270102T113407Z-T04-restored-jvm`（`pagedTurns=6 scroll60=97.0 scroll120=97.0 scrollCalls60=61 scrollCalls120=97`）；真机 `AutoReadClockDeviceTest` 首轮 97 vs 195（2 倍速滚动未计入预期，`20270102T113254Z-device-AutoReadClockDeviceTest` 失败）修正后 `OK (1 test)` 归档 `20270102T113332Z-device-AutoReadClockDeviceTest` |
| Q04 跨页选区 | 已完成（D+JVM，阶段 4 待最终统一提交） | `ReaderSelectionSession.kt`/`SelectionHost.kt`：源偏移锚点+字形框命中、手柄按可见字形重算、边缘请求与匹配提交延展（NEXT/PREVIOUS、PAGED/SCROLL）、显示/原文黄金复制与隐藏字符差异、分享/纠错、超限选区导出、旋转/离屏无悬空手柄、后台隐藏/前台恢复/取消清空；JVM 红灯 `20270102T113750Z-Q04-red-jvm`→绿 `20270102T113855Z-Q04-green-jvm`→负对照 `20270102T113912Z-Q04-neg-commit-direction`→恢复 `20270102T114057Z-Q04-restored-jvm`；真机 `SelectionDeviceTest` 真实 Paint 字形 `OK (1 test)` 归档 `20270102T114016Z-device-SelectionDeviceTest` |
| Q05 书签增删和定位 | 已完成（D+J，阶段 4 待最终统一提交） | `BookmarkSession.kt`/`BookmarkHost.kt`：S05 修订绑定源偏移书签、选区优先/可见首行回退、按页源范围点亮（字号变化不丢）、同屏多书签独立 id 与逐一删除、All/Visible/Text 过滤、重开复用仓库、重分章同偏移映射新章、分页/滚动同句跳转、重复片段候选核对、修订变化需确认且旧修订不点亮；JVM 红灯 `20270102T114454Z-Q05-red-jvm`→绿 `20270102T114632Z-Q05-green-jvm`→负对照 `20270102T114647Z-Q05-neg-first-line-light`→恢复 `20270102T115032Z-Q05-restored-jvm`；真机 `BookmarkDeviceTest` 真实 SQLite `OK (1 test)` 归档 `20270102T114954Z-device-BookmarkDeviceTest` |
| O01 原文与阅读版导出 | 已完成（J+D，阶段 4 待最终统一提交） | `data/TxtExport.kt`/`ui/reader/TxtExportHost.kt`：固定 sealed TextSnapshot + 结构快照；原文逐窗直出；阅读版流式行格式化（真实标题不缩进、正文恰好一次 userIndent、对白/分场/分隔符/作者附言保留、空行折叠、语义间隔）；LF/CRLF；UTF-8/UTF-16LE/GBK 成功与 GBK 表情完整回退 UTF-8；C04 虚拟节只计数不输出；修订不匹配拒绝；真实窗口读取统计；JVM 红灯 `20270102T115645Z-O01-red-jvm`→绿 `20270102T115756Z-O01-green-jvm`→负对照 `20270102T115812Z-O01-neg-indent`→恢复 `20270102T120307Z-O01-restored-jvm`；真机 `TxtExportDeviceTest` 最终 `OK (1 test)` 归档 `20270102T120220Z-device-TxtExportDeviceTest`（此前 4 次因锁屏/回桌面失败于宿主 RESUMED，已如实记录） |
| O02 只读消费者普查 | 已完成（J+D+P，阶段 4 待阶段验收） | `ConsumerReadAudit.kt`：`RangeReadGate` 严格窗口/取消/整章拒绝、`SearchSummaryReader`（50 字符）、`BookSampler`（每章 64）、`TitleSnapshotIndex`（0 读）、`TitleBackfillReader`（仅空标题）、`SpeechRangeFeeder`（峰值 65）、`SelectionRangeReader`（内联 16 字符/超大 `TooLarge` 零读）、`RechapterStreamScanner`（全本 16 窗、保留 4176 字符、9 章、取消后 0 读）、`BatchExportReader`（经栅栏复用 O01，185,352 字节黄金一致）、`rechapterScanCancel`（读 1 窗后停止、时延 0）与整章探针（拒绝 1 次）；JVM 红灯 `20270102T120642Z-O02-red-jvm`→绿 `20270102T120912Z-O02-green-jvm`→负对照 `20270102T120930Z-O02-neg-whole-summary`（WholeChapterReadRejectedException 62080>4096）→恢复 `20270102T121028Z-O02-restored-jvm`；真机 `ConsumerReadBudgetDeviceTest` `OK (1 test)` 归档 `20270102T120951Z-device-ConsumerReadBudgetDeviceTest`；旧 v2 调用点 9 文件 28 处留 R02 |
| 阶段 4 验收 | 已完成（待提交推送） | 全量门禁退出 0：文档 133 链接、工具 47 项、8 夹具、JVM 350 项/8 历史跳过/0 失败（`20270102T121109Z-normal`）；严格 `--v3`：8 项执行、7 失败 1 通过（`numberAndChapterUnitCanBeSeparatedByWhitespace`）、0 错误（`20270102T121721Z-v3`）；真机 46 类 57 项全部 OK（阶段 4 新增 9 类 9 项 + 阶段 0–3 37 类 48 项；汇总 `build/acceptance/phase4-device-summary.txt`）；阶段 4 提交与远端核验见下阶段 09 记录 |
| 阶段 4 提交–Z04 | 待下一阶段记录/未开始 | 阶段 4 提交推送后，阶段 5–12（E/B/R/G/U/K/M/X/Y/Z）继续；阶段 5 从 E01 开始 |

## 阶段 4 验收记录

- 任务：阶段 4 共 15 项（Q01–Q05、T01–T04、O01–O02），全部实现并各有任务级 JVM/真机/负对照证据，完成状态以 08 复选框与上表为准。
- JVM 全量：**350 项、8 项 v3 历史验收在普通门禁跳过、0 失败**；`python tools/check_reader.py` 退出码 0；归档 `build/acceptance/20270102T121109Z-normal`（metadata: total=350, acceptance=8, skipped=8, failed=0, fixtures=8）。
- 文档/工具：本地链接 133 个通过；`python -m unittest discover -s tools` 47 项通过。
- 严格门禁：`python tools/check_reader.py --v3` 退出非 0（按预期）；`ReaderUpgradeAcceptanceTest` 8 项执行、7 失败、1 通过、0 跳过、0 错误，归档 `build/acceptance/20270102T121721Z-v3`；7 项红灯留 R01，不掩盖。
- 真机累计回归：同一最新 APK，**46 个类 57 项全部 `OK`**；阶段 4 新增：AutoReadClockDeviceTest 1、BookmarkDeviceTest 1、ConsumerReadBudgetDeviceTest 1、PlaybackDeviceTest 1、ProjectionSearchDeviceTest 1、SearchStreamDeviceTest 1、SelectionDeviceTest 1、TtsInterruptionDeviceTest 1、TxtExportDeviceTest 1（9 类 9 项）；阶段 0–3：37 类 48 项全部通过；每类报告在 `build/acceptance/*-device-*`，汇总 `build/acceptance/phase4-device-summary.txt` 与 `phase4-device-regression.log`。
- 遗留旧调用点：旧 v2 生产代码 9 个文件 28 处 `.readChapter(`/`.readChapterInto(`（BookRepository 1、BookRepositoryEditing 5、TocRuleStore 1、PagedReader 1、ReaderChapterTitleSheets 2、ReaderScreen 15、ReaderVerticalView 1、BookPageCounter 1、BookSearchEngine 1），按阶段隔离规则保留，阶段 6 R02 清零；阶段 4 新增只读消费者层零整章 API。
- 已知边界：正式 ReaderScreen/PagedReader/ReaderVerticalView/ReaderTtsController/导出 UI 入口接线留 R02；真实 TalkBack/刘海/折叠屏/人工 H 项留 X；v3 形态 30/500/2M 真机 P50/P95 留 R04/Z03；O02 取消时延按额外读取次数计（0 次），未做毫秒级真机采样；设备锁屏时宿主 Activity 会被系统暂停，真机运行前需保持解锁（用户已授权）。
- 下一步：提交并推送阶段 4，核对远端一致后进入阶段 5 E01。

## 当前基线（实际运行）

- 文档链接：125 个本地链接全部通过
- 工具单测：47 项通过（含生成器、检查脚本与基准运行器审计）
- JVM（普通门禁，临时生成 8 夹具）：**291 项，8 项 v3 验收跳过，0 失败**；归档 `build/acceptance/20270101T235507Z-normal`
- 严格门禁：188 项中 8 项 `ReaderUpgradeAcceptanceTest` 全部失败，进程返回 1；归档 `build/acceptance/20270101T085719Z-v3`（v2 预期红灯）
- Android：`dc39c31d` 设备在线；阶段 1 累计 10 个设备套件全部通过：A05、A07、A08（2 项）、N02 分页/滚动、N03、N04、N05、N06、N07；A05 修复清理竞态后归档 `20270101T114915Z-device-ReaderDeviceSuiteTest`
- S03 新增真机证据：`ContentMetadataDeviceTest` 3 项通过，归档 `build/acceptance/20270101T121836Z-device-ContentMetadataDeviceTest`
- S04 新增真机证据：`ContentLeaseDeviceTest.leasedReadersSurviveEviction` 通过，归档 `build/acceptance/20270101T122204Z-device-ContentLeaseDeviceTest`
- S05 新增真机证据：`ContentPositionDeviceTest.structuralChangeLeavesSourceUntouched` 通过，归档 `build/acceptance/20270101T122803Z-device-ContentPositionDeviceTest`
- S06 新增真机证据：`ShelfBindingDeviceTest.shelfReflectsCommittedVersionOnly` 通过，归档 `build/acceptance/20270101T123305Z-device-ShelfBindingDeviceTest`
- I01 新增真机证据：`SingleOpenImportSourceDeviceTest` 2 项通过，归档 `build/acceptance/20270101T123950Z-device-SingleOpenImportSourceDeviceTest`；`LegacyV2ExitDeviceTest` 2 项回归通过，归档 `build/acceptance/20270101T123910Z-device-LegacyV2ExitDeviceTest`
- I02 新增真机证据：`ImportDecodeDeviceTest.decodeFailureIsNotEof` 通过，归档 `build/acceptance/20270101T124853Z-device-ImportDecodeDeviceTest`
- I05 新增真机证据：`StablePrefixImportDeviceTest.firstWindowDoesNotWaitForChapterEnd` 通过，归档 `build/acceptance/20270101T125732Z-device-StablePrefixImportDeviceTest`
- I06 新增真机证据：`ImportTransactionDeviceTest` 2 项通过，归档 `build/acceptance/20270101T130259Z-device-ImportTransactionDeviceTest`；schema v3 后 S03/S05/S06 回归通过，归档 `build/acceptance/20270101T130323Z-device-ContentMetadataDeviceTest`、`build/acceptance/20270101T130326Z-device-ContentPositionDeviceTest`、`build/acceptance/20270101T130328Z-device-ShelfBindingDeviceTest`
- C05 新增真机证据：`SegmentationSpecDeviceTest.previewUsesAppliedSpec` 通过，归档 `build/acceptance/20270101T132309Z-device-SegmentationSpecDeviceTest`
- C06 新增真机证据：`StructureDraftDeviceTest.staleStructureDraftCannotCommit` 通过，归档 `build/acceptance/20270101T231445Z-device-StructureDraftDeviceTest`
- C07 新增真机证据：`TocListDeviceTest.filteredTocKeepsStableSelection` 通过，归档 `build/acceptance/20270101T231837Z-device-TocListDeviceTest`
- F02 新增真机证据：`FormattingDeviceTest.basicFormatIndentsExactlyOnce` 通过，归档 `build/acceptance/20270101T232939Z-device-FormattingDeviceTest`
- L01 新增真机证据：`LayoutInputsDeviceTest.sharedLayoutInputsUsePixels` 通过，归档 `build/acceptance/20270101T234433Z-device-LayoutInputsDeviceTest`
- L03 新增真机证据：`GraphemeBreakDeviceTest.emergencyBreakAlwaysAdvances` 通过，归档 `build/acceptance/20270101T235440Z-device-GraphemeBreakDeviceTest`

> 当前 291 项已包含 N01–N07 的 49 项、S01/S02 的 13 项、S04 的 4 项、S05 的 2 项、I01 的 2 项、I02 的 3 项、I03 的 3 项、I04 的 3 项、I05 的 3 项、I06 的 2 项、C01 的 1 项、C02 的 2 项、C03 的 2 项、C04 的 2 项、C05 的 2 项、C06 的 1 项、C08 的 1 项、F01 的 1 项、F02 的 1 项、F03 的 1 项、F04 的 1 项、F05 的 1 项、L01 的 1 项、L02 的 1 项与 L03 的 1 项 JVM 测试（S06、C07 为纯设备任务）；8 项 v3 验收在 v2 上按设计跳过。

## 最近运行的测试与命令

```powershell
python tools\check_reader.py --docs-only
python -m unittest discover -s tools -v

$env:SHULI_BENCH = 'true'
try { python tools\check_reader.py } finally { Remove-Item Env:SHULI_BENCH -ErrorAction SilentlyContinue }

python tools\check_reader.py --v3
python tools\run_device_tests.py --build --expect deviceSuiteActuallyRuns
```

归档位置：`build/acceptance/`（每次运行独立目录，不提交真实书名/正文）。

## 待提交改动

- C06：`app/src/main/kotlin/com/shuli/reader/data/StructureDraft.kt`、`ContentMetadataStore.kt`（schema v4 + 草稿表/提交方法）、`app/src/test/kotlin/com/shuli/reader/data/StructureDraftTest.kt`、`app/src/androidTest/kotlin/com/shuli/reader/device/StructureDraftDeviceTest.kt`、`app/src/androidTest/kotlin/com/shuli/reader/device/ContentMetadataDeviceTest.kt`（schema 4 期望）、`docs/02`、`docs/08`、`docs/09`
- C07：`app/src/main/kotlin/com/shuli/reader/data/TocController.kt`、`app/src/androidTest/kotlin/com/shuli/reader/device/TocListDeviceTest.kt`、`docs/02`、`docs/08`、`docs/09`
- C08：`app/src/main/kotlin/com/shuli/reader/data/RealNovelTocAudit.kt`、`app/src/main/kotlin/reader/layout/AnnotatedNovelAudit.kt`（自测试源集移入）、删除 `app/src/test/kotlin/reader/layout/AnnotatedNovelAudit.kt`、`app/src/test/kotlin/com/shuli/reader/data/RealNovelTocAuditTest.kt`、`docs/02`、`docs/08`、`docs/09`
- F01：`app/src/main/kotlin/com/shuli/reader/data/ReadingProjection.kt`、`app/src/test/kotlin/com/shuli/reader/data/ReadingProjectionTest.kt`、`docs/02`、`docs/08`、`docs/09`
- F02：`app/src/main/kotlin/com/shuli/reader/data/BasicReadingFormatter.kt`、`app/src/test/kotlin/com/shuli/reader/data/BasicReadingFormatterTest.kt`、`app/src/androidTest/kotlin/com/shuli/reader/device/FormattingDeviceTest.kt`、`docs/02`、`docs/08`、`docs/09`
- F03：`app/src/main/kotlin/com/shuli/reader/data/InvisibleTextProjection.kt`、`app/src/test/kotlin/com/shuli/reader/data/InvisibleTextProjectionTest.kt`、`docs/02`、`docs/08`、`docs/09`
- F04：`app/src/main/kotlin/com/shuli/reader/data/SourceProjectionMap.kt`、`app/src/test/kotlin/com/shuli/reader/data/SourceProjectionMapTest.kt`、`docs/02`、`docs/08`、`docs/09`
- F05：`app/src/main/kotlin/com/shuli/reader/data/ProjectionIndexCache.kt`、`app/src/test/kotlin/com/shuli/reader/data/ProjectionIndexCacheTest.kt`、`docs/02`、`docs/08`、`docs/09`
- L01：`app/src/main/kotlin/reader/layout/LayoutInputs.kt`、`app/src/test/kotlin/reader/layout/LayoutInputsTest.kt`、`app/src/androidTest/kotlin/com/shuli/reader/device/LayoutInputsDeviceTest.kt`、`docs/02`、`docs/08`、`docs/09`
- L02：`app/src/main/kotlin/reader/layout/OrdinaryLineBreaker.kt`、修改 `ParagraphLayouter.kt`（DP 触发计数）、`ParagraphKnuthPlass.kt`（触发递增）、`app/src/test/kotlin/reader/layout/OrdinaryLineBreakerTest.kt`、`docs/02`、`docs/08`、`docs/09`
- L03：修改 `app/src/main/kotlin/reader/layout/ParagraphLayouter.kt`（字素边界、`canBreakRelaxed`、应急整单元、超宽报告、`absorbSpaces` 保护 WJ）、`app/src/test/kotlin/reader/layout/GraphemeBreakTest.kt`、`app/src/androidTest/kotlin/com/shuli/reader/device/GraphemeBreakDeviceTest.kt`、`docs/02`、`docs/08`、`docs/09`
- L04：新增 `app/src/main/kotlin/reader/layout/ParagraphStreamLayout.kt`、`app/src/test/kotlin/reader/layout/StreamingLineTest.kt`；修改 `app/src/main/kotlin/reader/layout/ParagraphLayouter.kt`（`layoutWindow`、`breakLines(from, repairLastLine)`）、`docs/02`、`docs/08`、`docs/09`
- L05：新增 `app/src/main/kotlin/reader/layout/LineStream.kt`、`app/src/test/kotlin/reader/layout/LineStreamTest.kt`；修改 `ParagraphLayouter.kt`（`layoutRanges`/`lastLineElastic`/`materializePlannedLines`）、`ParagraphStreamLayout.kt`（`elasticPerMark`、`lineConsumer`/`retainLines`/`visibleLineRange`/`displayLines`）、`docs/02`、`docs/08`、`docs/09`
- P01：新增 `app/src/main/kotlin/reader/layout/PageAssembler.kt`、`app/src/test/kotlin/reader/layout/PageAssemblerTest.kt`、`docs/02`、`docs/08`、`docs/09`
- P02：新增 `app/src/main/kotlin/reader/layout/PageSourceMap.kt`、`app/src/test/kotlin/reader/layout/PageSourceMapTest.kt`、`docs/02`、`docs/08`、`docs/09`
- P04：新增 `app/src/main/kotlin/reader/layout/CheckpointReplay.kt`、`app/src/test/kotlin/reader/layout/CheckpointReplayTest.kt`、`docs/02`、`docs/08`、`docs/09`
- P05：新增 `app/src/main/kotlin/reader/layout/CheckpointStore.kt`、`app/src/test/kotlin/reader/layout/CheckpointBudgetTest.kt`、`docs/02`、`docs/08`、`docs/09`
- H02：新增 `app/src/main/kotlin/reader/layout/PageProgress.kt`、`app/src/test/kotlin/reader/layout/PageProgressTest.kt`、`docs/02`、`docs/08`、`docs/09`
- H01：新增 `app/src/main/kotlin/reader/layout/PageInfo.kt`、`app/src/test/kotlin/reader/layout/PageInfoTest.kt`、`docs/02`、`docs/08`、`docs/09`
- P03：新增 `app/src/main/kotlin/reader/layout/PageWindowCache.kt`、`app/src/test/kotlin/reader/layout/PageWindowCacheTest.kt`、`docs/02`、`docs/08`、`docs/09`
- H03：子 Agent 已完成并停止写入；主 Agent 已复验其 JVM 26 项与整合 29 项，真机证据归档 `20270102T054621Z-device-FooterStatusDeviceTest`（主 Agent 阶段验收再统一复跑）
- H06：子 Agent `h06-owner` 已完成并停止写入；新增 `ExactJump.kt`/`ExactJumpTest.kt`/`ExactJumpDeviceTest.kt`；主 Agent 已整合复验 25 项 JVM，真机证据 `20270102T062403Z-device-ExactJumpDeviceTest`
- V01：子 Agent `v01-owner` 已完成并停止写入；新增 `ReaderFirstFrame.kt`/`ReaderFirstFrameHost.kt`/`ReaderFirstFrameTest.kt`/`ReaderFirstFrameDeviceTest.kt`；未修改 ReaderScreen/PagedReader/ReaderVerticalView（正式接入未完成），主 Agent 已复验 27 项 JVM
- V02：子 Agent 中途 AUTH 失败后由主 Agent 接管；新增 `PageTransition.kt`/`PageTransitionHost.kt`/`PageTransitionSessionTest.kt`/`PageTransitionDeviceTest.kt`；主 Agent 已复跑 JVM 与真机 5 项，归档 `20270102T094205Z-device-PageTransitionDeviceTest`
- V03：子 Agent 中途 AUTH 失败后由主 Agent 接管；新增 `ScrollLineGroups.kt`/`ContinuousScrollHost.kt`/`ContinuousScrollTest.kt`/`ContinuousScrollDeviceTest.kt`；主 Agent 修复实现并复跑 JVM 4 项与真机，归档 `20270102T095643Z-device-ContinuousScrollDeviceTest`
- V04：新增 `DisplayEnvironment.kt`/`DisplaySystemController.kt`/`DisplayAccessibilityHost.kt`/`DisplayEnvironmentTest.kt`/`DisplayEnvironmentDeviceTest.kt`、`docs/02`、`docs/08`、`docs/09`
- V05：新增 `AccessibilitySemantics.kt`/`AccessibleReaderHost`（在 `DisplayAccessibilityHost.kt`）/`AccessibilitySemanticsTest.kt`/`ReaderAccessibilityDeviceTest.kt`、`docs/02`、`docs/08`、`docs/09`
- V06：新增 `NewReaderSession.kt`/`NewReaderHost.kt`/`NewReaderSessionTest.kt`/`NewReaderJourneyDeviceTest.kt`、`docs/02`、`docs/08`、`docs/09`
- H05：新增 `app/src/main/kotlin/reader/layout/RapidSettingsSession.kt`、`app/src/test/kotlin/reader/layout/RapidSettingsSessionTest.kt`、`app/src/androidTest/kotlin/com/shuli/reader/device/RapidSettingsDeviceTest.kt`、`docs/02`、`docs/08`、`docs/09`
- H07：新增 `app/src/main/kotlin/reader/layout/PaginationCacheStore.kt`、`app/src/test/kotlin/reader/layout/PaginationCacheStoreTest.kt`、`app/src/androidTest/kotlin/com/shuli/reader/device/PaginationCacheDeviceTest.kt`、`docs/02`、`docs/08`、`docs/09`
- P06：新增 `app/src/main/kotlin/reader/layout/ColdJumpSession.kt`、`app/src/test/kotlin/reader/layout/ColdJumpSessionTest.kt`、`app/src/androidTest/kotlin/com/shuli/reader/device/ColdJumpDeviceTest.kt`、`docs/02`、`docs/08`、`docs/09`
- P07：新增 `app/src/main/kotlin/reader/layout/CrossChapterBackSession.kt`、`app/src/test/kotlin/reader/layout/CrossChapterBackSessionTest.kt`、`app/src/androidTest/kotlin/com/shuli/reader/device/CrossChapterBackDeviceTest.kt`、`docs/02`、`docs/08`、`docs/09`
- L06：子 Agent `l06-owner` 已完成并停止写入；主 Agent 已审查差异、在最新树复跑 51 项 JVM（归档 `20270102T045836Z-phase3-L06-H02-P05-jvm`）与真机 `LayoutOwnershipDeviceTest`（归档 `20270102T045844Z-device-LayoutOwnershipDeviceTest`，`OK (1 test)`），改动文件：`ParagraphScratch.kt`、`ParagraphLayouter.kt`、新增 `LayoutResources.kt`/`LayoutOwnershipTest.kt`/`LayoutOwnershipDeviceTest.kt`

## 已完成实现

阶段 0 已落地的测试设施与旧行为保护：

- `check_reader.py`：文档链接检查、工具单测、临时夹具生成/校验、JVM 运行、JUnit XML 审计、严格 v3 门禁、基准来源/输出校验、报告归档
- 设备测试运行器：显式安装并 `am instrument`，审计 `OK (N tests)` 与指定方法，生成独立 XML
- 目录标注审计、旧投影/断行黄金参考、读取预算与限定堆子进程探针
- 旧版导出：清点编辑/无源书、导出校对文本、ZIP 归档、报告修订/书签/快照等未随 TXT 携带的元数据，并接入「备份与恢复」弹窗
- A06 基准：`benchmark` 模块、4 项 Macrobenchmark、可读页面契约、基准运行器与报告审计；v2 首屏/翻页基线见 02 §6.3
- N02 导航：请求号门、分页/滚动加载与页数回调校验当前请求；设备测试专用 `beforeChapterLoad` 延迟钩子在生产中为空；滚动视图状态切换后等待一帧再定位，避免测量重入
- N03 翻页：`PageTurnSession` 拥有相对翻页状态；`PagedReader` 按 token 冻结当前/前/后页快照并只在 `finish` 后改页；`appPaused` 传入分页视图用于后台取消；测试钩子 `beforeChapterLoad` 可暂卡邻章
- N04 跳转：`ReaderJumpHistory`/`JumpPreviewSession`、滑条预览与取消回调、`ChapterFile.readWindow` 有界上下文预览、底部栏“返回原句”入口；TOC/书签/搜索/上一章/下一章/滑条跳转共用历史
- N05 进度：`ReaderProgressSession`、`LocalBook.lastReadSeq`/索引 JSON 持久化、`updateProgress` 版本化保存、ON_PAUSE/ON_STOP/onDispose 后台刷新
- N06 阅读量：`ReadingSessionLedger` 可见源区间并集、`LocalBook.isFinished` 显式完成语义与书架/统计迁移、分页越界完成回调、`ChapterFile.markComplete` 封存通知、统计改记真实活跃时长与账本增量
- N07 换版式：`RelayoutFocusSession`、版式设置 burst 与 900 ms 收束、分页冻结焦点 `pageOf`、滚动焦点段重定位；后台进度/完成写入对已清除库目录容错
- S01 范围读：`TextSnapshot` 契约与 `BoundedTextSnapshot`/`TextSnapshotCursor`，为 S02 连续正文文件提供统一读取边界
- S02 连续正文：`.slb3` 固定头/校验表/UTF-16LE 正文/尾摘要格式，热开只读头尾、窗口校验触及块、`verifyAll` 全量校验；源字节与正文摘要分离
- S03 元数据：隔离的平台 SQLite `ContentMetadataStore`（v2 全核心表/索引、外键与 CHECK、短事务 CAS 根发布、一致性 `readRoot`、v1→v2 迁移）
- S04 租约：`SnapshotLeaseManager` 引用计数租约、LRU 只淘汰空闲、删除拒绝被租用快照、幂等释放；`PerBookSerialGate` 按书串行写、跨书并行
- S05 位置：`ContentReadingPosition`/`ContentBookmark` 与 `ContentMetadataStore.saveReadingPosition/readReadingPosition/addBookmark/readBookmark/listBookmarks/deleteBookmark`；正文/结构/位置分离，位置绑定修订与绝对 UTF-16 偏移及亲和，写序号严格递增与 CAS
- S06 书架：`ContentShelf`/`ShelfSessionBinding` 仅从 `ContentMetadataStore` 已提交根或显式 `ShelfImportTask` 生成书架行，绑定续读位置、分组、排序、封面、置顶与锁定/隐藏分组；generation 使锁定/切组后的旧会话失效；`listBookSummaries` 提供书目行读取
- I01 导入来源：`SingleOpenImportSource` 探测/回放解码与 `BookRepository.import` 单次打开集成；BOM 优先、UTF‑16 无 BOM 启发式、UTF‑8/GB18030 回退；`BookOpener.buildFromReader` 直接消费回放 Reader
- I02 解码诊断：`SourceDecodeSession` 块尾等待/EOF 截断/流内坏字节三态，`DecodeIssue` 绝对字节偏移/数量/处理，UTF‑8/UTF‑16/GB18030 尾部前缀保留与坏字节起点探测；低置信度候选片段与按书编码重选重试
- I03 原文规范化：`SourceTextNormalizer` 仅去文件头 BOM、CRLF/CR→LF（跨块挂起 CR）、保留缩进/空行/内部 BOM/连接符/组合音标/代理对；UTF‑16 源计数、流式 UTF‑16LE SHA‑256 与规范化→源绝对偏移映射
- I04 物理行事件：`PhysicalLineScanner` 有界 4096 码元片段、64 码元标题证据、固定源区间/宽度/空白计数与范围/空白行/标题候选，超长行与全空格行在换行前流出；桌面 JVM 4M 码元 83 ms、978 片段
- I05 前缀交接：`StablePrefixImport` 文件追加前缀缓冲、固定可读上界快照与 S04 租约、`ImportPrefixState`（源字节/可读码元/标题数/封存/错误）、`awaitChange` 挂起通知与批合并
- I06 导入事务：`ContentImportTransaction`（草稿/来源核对/续作重建/故障注入/取消/流式封存/校验后单事务切根/只发布一次）；`ContentMetadataStore` schema v3 `import_drafts` 与 `commitImportedBook`；`TextContentFiles.writeFromNormalizedFile`、`sha256File`
- C01 章节匹配：`ChapterMatchView` 规范化匹配视图与修剪后候选；`ChapterTitles`/`TextPreprocessor`/`TocRuleStore`/`chooseTocRule` 统一候选范围、长度与映回；内置规则支持编号内横向空白与全角数字
- C02 重复标题：`ChapterHeadingGrouper` 规范化标题键、仅相邻无正文等价合并、保留全部逻辑章/源范围、同卷同号未合并冲突待复核
- C03 逻辑章分段：`LongChapterSegmenter` 标题行即开章/下一标题或 finish 关闭、源偏移无缝覆盖、长章仅疑似漏章、稳定 ID；旧 v2 续章隔离
- C04 无标题回退：`NoTocFallback` 等待封存、标题优先、整篇/显式 10k 虚拟节、段尾→句尾→安全字素切点、虚拟节不导出与替换提示
- C05 识别规格：`SegmentationSpec`/`SegmentationEngine` 统一预览与应用（默认整行、捕获组、手动规则、非法输入拒绝、抽样不可提交、规则/选项 digest stale）；`SegmentationSpecCodec` 重开
- C06 结构草稿：`StructureDraftEditor` 忽略/拆分/合并/改名/撤销、稳定 ID 与拆并映射；SQLite v4 草稿表与 `commitStructureDraft` 单事务新鲜度校验并仅切结构，正文/修订/摘要/位置/书签不变
- C07 目录交互：`TocListController` 稳定 ID 选择/筛选/切片/滚动/诊断/批量改名预览与撤销；`TocTitleBackfill` 有界首段补名与可取消
- C08 实书审计：`RealNovelTocAuditor` 候选评估/首部目录拒绝/空格与全角编号/中文卷号/同号冲突诊断/手标 diff；实书 534,520 行审计 582 ms
- F01 投影游标：`ReadingCursor` 事件/角色/源范围/映射/断行提示，仅 LF/finish 结束段落，缓冲复用安全
- F02 基础整理：`BasicReadingFormatter` 普通段单次用户缩进、空行折叠与标题间隔、特殊段保留、原文模式/导出不变、幂等切换
- F03 不可见字符：`InvisibleTextProjection` 隐藏并计数 NUL/非显示控制符，保护语义不可见字符与 NBSP 不软断、源范围映射
- F04 双向映射：`SourceProjectionMap` 可见/隐藏/折叠/插入/替换 runs 双向映射、affinity、替换整组回映、代理对 ZWJ 码元级映射
- F05 配置索引：`BookProjectionConfigStore` 按书覆盖全局与 key 组成；`ProjectionIndexCache` 规则重算常见缩进、异常/稀疏缓存与条目/字节上限、删除缓存结果不变、人工修正保留、简繁只转一次
- L01 有效版心：`LayoutSessionFactory` 统一有效 px（density×fontScale 字号/行高/字距/段距、density 版心与页眉脚保留、FontResolver 实际字体、转换/标点/版本 key），四消费者同一不可变输入
- L02 逐行等价：`OrdinaryLineBreaker` 复用 `ParagraphLayouter` 贪心/末行修补/局部 DP 并记录 DP 触发、逐宽逐段首分歧比较；L01 有效输入→LayoutConfig
- L03 字素保底：`ParagraphLayouter` 字素簇边界（组合/变体/ZWJ/旗帜对/破折号省略号对/NBSP/WJ）、`canBreakRelaxed` 词边界放宽、最小不可断单元整行与 `overwideClusterCount` 报告
- L04 巨段有界贪心：`ParagraphStreamLayout.kt` 按 600 码点阈值路由普通/巨段，巨段以固定窗口+64 上下文增量收文、跨窗携带词长与重复标点奇偶、保留末两行仅在 EOF 做真实段尾修补，行范围与读块大小无关，峰值缓冲/含上下文工作区分别为 4096/4160 码点（500k/2M 证据）
- L05 同一行流三种输出：`LineStream.kt` 以 L04 引擎为唯一断行生产者，计数/计划/显示三个 Sink 共用同一 `ParagraphLineRange` 流；计数不累积行数组与字形框，计划保留行末/悬挂/弹性挤压并可不重断重放，只有 `visibleLines` 才物化 `TextLine`；开放段摘要不精确，正文与标题均覆盖
- P01 共享垂直状态机：`PageAssembler.kt` 以单一状态机同时给页面切片、页数与页首断点，复现 v2 的页顶间距、标题跟随、三行短段、寡妇回带与 0.01px 精度，并放宽超高标题/超大行避免空页死循环
- P02 页归属与反查：`PageSourceMap.kt` 的归属区间与绘制区间分离，相邻页共享半开边界、末页到章末、可读章独立起页、零页章/隐藏节点显式归属，整书正反查无重漏
- P04 可恢复检查点：`CheckpointReplay.kt` 的版本化 `PageCheckpoint` 保存页序号/段落与行游标/源偏移/安全重放点/段行数/pendingTail/标点奇偶/拉丁词状态/首行与开放段标志，`ChapterReplayPager` 以 L04 行流 + P01 装页顺序排版，并从检查点只重排当前段剩余行/后续段落后重放全部后续页
- L06 可变资源所有权：`LayoutResources.kt` 的 256KiB 复用预算与取消信号，`ParagraphScratch.trimToBudget`、`ParagraphLayouter` 顶层入口 finally 收缩、取消检查与 layouter 自有 elastic 结果；线程独有可变区、跨线程冻结结果
- H02 前缀空洞和反查：`PageProgress.kt` 未知与零页严格分离、Long 前缀防溢出、正查/二分反查跳过零页章、局部结果不冒充精确全局页
- P05 预算和坏点恢复：`CheckpointStore.kt` 的 1KiB/4MiB/32MiB 预算、超限不截断回退、远端间隔 16→512 加倍与坏片/错键回退
- H01 位置和进度范围：`PageInfo.kt` 的 `BookPageInfo` 分离恢复锚点、屏尾占比、章页与全书页及各自可信度；100% 仅封存末屏、首屏 0%、导入/未知不发布全书页、滚动参考页与无版心退回
- P03 按需取页和预取：`PageWindowCache.kt` 段落懒扫描、500k 章首屏只读 4 段/306 字符、稳定页前后预取、字节预算与远端淘汰、`trimMemory` 保留当前页并挂起预取
- P06 无缓存冷跳：`ColdJumpSession.kt` 临时局部页/高亮/百分比先行，精确到达不改当前帧，下一次主动导航才切精确，临时页号不可持久化，热跳与冷跳最终帧一致
- P07 跨章回翻：`CrossChapterBackSession.kt` 缓存章尾即时返回，冷章尾后台精确顺排并保持旧帧/进度，取消/换目标保持旧帧且忽略迟到结果，末页精确来自顺排而非倒凑
- H03 页眉脚状态：`FooterStatus.kt` 统一状态与可信度、窄屏退回百分比、保留高度与等宽数字槽，暂停/失败/未知/版本不一致不显示错误分母
- H04 按需后台计页：`PaginationScheduler.kt` 同键合并单 job/单 work，优先级与 CPU/IO 独立预算、批次取消、暂停/后台不阻塞翻页、缓存/封存/停止需求
- H05 连续调参防串写：`RapidSettingsSession.kt` 固定原锚点、请求序号、先查内存、防抖/松手仅启动一次、旧结果不写页脚/清单、换色零断行
- H07 当前版式持久化：`PaginationCacheStore.kt` 完整 key/清单和分片校验和、原子发布、部分缓存非精确、坏片单删、删除缓存不影响书库并重算一致
- H06 精确跳页：`ExactJump.kt` 已知前缀二分、未计前缀只补第一缺失章并保持原页、最后页重放、越界/取消保留原页、拖动目标锁定且松手只一条历史、反查不触发重放

## 尚未完成的重构

- S01–R04 首版 v3：范围读取、SQLite 元数据、Piece Table、目录、投影、流式排版/滚动、搜索/选区/朗读/导出、备份恢复；阶段 1 已在 v2 读端完成
- G/U/K/M/X/Y 后续主线与 Z 联合验收；当前均未开始，不得宣称完成

## 已知失败与阻塞

- 8 项 v3 验收在 v2 上按设计失败；阶段 2–6 逐项转绿，阶段 6 起必须零失败、零跳过
- 真机 `dc39c31d` 可用；模拟器不是当前必需条件
- 不得将成人小说采样素材引入生成器或仓库；当前生成器使用本地原创词库 `tools/novel_text.py`，真实大书只作本机基准
- A08 已提供界面入口和真实 ZIP 设备测试，但 SAF 目标选择仍需人工点击；未把 API/设备测试表述为人工完成
- A06 真书 500 次翻页只测当前 v2；v3 仍需按同一方法复测
- N04/N05 的 v2 位置粒度为页首/段首：返回原句落在原页源偏移，像素级滚动位移与精确句锚点随阶段 3 行组视图和 N07 接入；真机进程强杀冷重开在阶段验收补验
- N06 的 v2 完成入口为分页越界、自动阅读末尾、元数据弹窗状态；纵向视图手动滚到末尾尚不等同于“明确读完”，由元数据或自动阅读入口处理
- 阶段 1 合并旅程按 N02–N07 任务级设备证据组合验收；单条连续端到端脚本、滚动同版式“误差 ≤1 行”留待阶段 3 新读端与 Z02 复跑收紧
- S06 交付 v3 数据层书架/会话绑定，现有 v2 书架与阅读界面尚未接入该绑定；接入随阶段 6 R 组架构切换完成
- I01 的文件/SAF（ContentResolver）、`repository.import` 与 `importBatch` 已真机验证；本地 Wi‑Fi 上传经 `repository.import(Uri.fromFile(tmp))` 共用同一入口，但 Wi‑Fi HTTP 上传服务未单独启动复跑
- I02 只交付只读 v3 解码层，尚未接入写草稿/切换根的导入事务；按书选择的字符集目前保存在内存 `BookEncodingSelections`，未持久化到数据库或旧书库元数据；中断草稿保留/清理与旧根保护在 I06 覆盖
- I05 只交付文件支撑前缀交接层，尚未接入导入写事务、取消/重试/封存流程或 UI 首屏；这些由 I06 与阶段 3 V 组接入验证
- I06 交付导入事务层与故障注入测试；低存储场景用 IOException 注入模拟，未做真实磁盘耗尽实验；尚未接入 UI 导入入口；现有 v2 导入仍走原 `BookRepository.import`，v3 读端切换在阶段 6 R 组

## 下一步

1. 阶段 3 V04 预设和显示环境：写 `settingsReflowOnlyOnGeometryChanges` J+D 测试（日夜联动、横竖屏、系统字体缩放、同名字体换内容、纹理替换时核对重排次数；保留 Miuix 设置、书级/全局预设、字体管理、纸纹与自定义图；宽度/标题样式/色彩分别控制重算；大屏单栏限宽、刘海与手势边界、亮度常亮、退出/异常返回恢复系统栏与系统属性；前置 V02、V03、H05 已满足）。V05 基础可访问性（`onlyVisibleContentIsAnnounced`，前置 V02、V03）随后/并行推进：TalkBack 不朗读预取页、夜间对比度、控件不被系统栏遮挡、正文与操作语义、48dp 目标、隐藏页无焦点。完成后 V06 新读端贯通（`newReaderReplaysNavigationJourney`，复用 H06/H07/C07/V04/V05 与阶段 1 演示）与阶段 3 全量验收、提交推送。Gradle/设备继续用 `build/agent-window.lock` 串行并加超时；若本轮结束保留目标 active 并保存现场。

## 重要架构决策

- [ADR-001](ADR-001-storage.md)：v3.0 只实现 B（不可变 UTF-16LE 正文文件 + 追加区 + 平台 SQLite 元数据），不做 Room/KSP/双后端
- 真实基准文件规范路径：`benchmark-fixtures/校花的贴身高手_鱼人二代.txt`；`refer/` 仅留档不入库
- 新旧实现并行期间，严格 v3 验收必须零跳过；阶段 0–5 的已知 v3 红灯只允许原八项存在
