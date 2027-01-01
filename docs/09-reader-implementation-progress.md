# 09 · 阅读器重构执行进度与恢复记录

更新时间：2027-01-01。
任务清单唯一来源：[08 · TDD 任务计划](08-reader-tdd-plan.md)；验证证据汇总：[02 · 前后验证](02-reading-experience-validation.md)。

## 当前状态

- **当前阶段**：阶段 2（正文、导入、目录与基础格式化）
- **当前任务**：C06 重分章与手工修正
- **最后完成**：C05 同一份识别规格（JVM 2 项 + 真机 1 项通过）
- **最后代码提交**：`c87a298f94470999d3325b2433ff13caead20759`（C04），已推送 `origin/main`；其后为文档续作记录
- **工作区**：C05 改动与 02/08/09 更新待提交；阶段 0–1 与 S01–S06、I01–I06、C01–C04 已提交推送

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

- 提交：待推送后登记
- 说明：`feat(toc): 完成 C05 同一份识别规格`
- 证据：JVM `SegmentationSpecTest` 2 项红转绿；真机 `SegmentationSpecDeviceTest.previewUsesAppliedSpec` 1 项通过（`build/acceptance/20270101T132309Z-device-SegmentationSpecDeviceTest`）；全量门禁 281 项、8 skip、0 fail（`build/acceptance/20270101T132336Z-normal`）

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
| C06–Z04 | 未开始 | 阶段 2 继续；C06 先写 `staleStructureDraftCannotCommit` JVM+设备测试，前置 C03、C04、C05、S05 |

## 当前基线（实际运行）

- 文档链接：125 个本地链接全部通过
- 工具单测：47 项通过（含生成器、检查脚本与基准运行器审计）
- JVM（普通门禁，临时生成 8 夹具）：**281 项，8 项 v3 验收跳过，0 失败**；归档 `build/acceptance/20270101T132336Z-normal`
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

> 当前 281 项已包含 N01–N07 的 49 项、S01/S02 的 13 项、S04 的 4 项、S05 的 2 项、I01 的 2 项、I02 的 3 项、I03 的 3 项、I04 的 3 项、I05 的 3 项、I06 的 2 项、C01 的 1 项、C02 的 2 项、C03 的 2 项、C04 的 2 项与 C05 的 2 项 JVM 测试（S06 为纯设备任务）；8 项 v3 验收在 v2 上按设计跳过。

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

- C05：`app/src/main/kotlin/com/shuli/reader/data/SegmentationSpec.kt`、`app/src/test/kotlin/com/shuli/reader/data/SegmentationSpecTest.kt`、`app/src/androidTest/kotlin/com/shuli/reader/device/SegmentationSpecDeviceTest.kt`、`docs/02`、`docs/08`、`docs/09`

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

1. 为 C06「重分章与手工修正」写 `staleStructureDraftCannotCommit` JVM+设备测试：预览后改正文再提交或移动章界使历史书签/修订错位须失败；只提交同源同规则完整草稿；支持忽略、拆分、合并、改目录名和撤销，沿用未变 ID 并记录拆并映射；同一事务切结构、原摘要/换行不动，覆盖返回/取消/旧草稿/冷重开且读者仍在原句

## 重要架构决策

- [ADR-001](ADR-001-storage.md)：v3.0 只实现 B（不可变 UTF-16LE 正文文件 + 追加区 + 平台 SQLite 元数据），不做 Room/KSP/双后端
- 真实基准文件规范路径：`benchmark-fixtures/校花的贴身高手_鱼人二代.txt`；`refer/` 仅留档不入库
- 新旧实现并行期间，严格 v3 验收必须零跳过；阶段 0–5 的已知 v3 红灯只允许原八项存在
