# 09 · 阅读器重构执行进度与恢复记录

更新时间：2027-01-01。
任务清单唯一来源：[08 · TDD 任务计划](08-reader-tdd-plan.md)；验证证据汇总：[02 · 前后验证](02-reading-experience-validation.md)。

## 当前状态

- **当前阶段**：阶段 1（阅读导航与进度）
- **当前任务**：N02 同章绝对跳转
- **最后完成**：A06 真实书 30 次首屏测量 + 500 次真实翻页提交（严格审计通过）
- **Git HEAD**：`f1a1ba761e798e65901da4dedb68d0d59572a5d8`，与 `origin/main` 一致
- **工作区**：A06 基准/文档收尾与 N02 导航门改动未提交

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
| N02 同章绝对跳转 | 进行中 | `ReaderNavigationGate` 单调请求号 + `PagedReader`/`ReaderVerticalView` 旧请求丢弃；JVM `ReaderNavigationTest` 3 项通过；设备/D 测试与文档勾选待补 |
| N03–Z04 | 未开始 | 按 08 依赖顺序推进；N03 前先写失败测试 |

## 当前基线（实际运行）

- 文档链接：125 个本地链接全部通过
- 工具单测：47 项通过（含生成器、检查脚本与基准运行器审计）
- JVM（普通门禁，临时生成 8 夹具）：**192 项，8 项 v3 验收跳过，0 失败**；归档 `build/acceptance/20270101T090652Z-normal`
- 严格门禁：188 项中 8 项 `ReaderUpgradeAcceptanceTest` 全部失败，进程返回 1；归档 `build/acceptance/20270101T085719Z-v3`（v2 预期红灯）
- Android：`dc39c31d` 设备在线；`deviceSuiteActuallyRuns`（1 项）、`orderedFailuresAreObservable`（1 项）、A08 旧版导出 2 项均通过

> 188 项包含 A07 的 5 项与 A08 的 4 项 JVM 测试；8 项 v3 验收在 v2 上按设计跳过。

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

- A06：`tools/run_benchmark.py`、`tools/test_run_benchmark.py`、`benchmark/.../ReaderStartupBenchmarkTest.kt`、`docs/02`、`docs/09`
- N02：`ReaderNavigationGate.kt`、`ReaderNavigationTest.kt`、`PagedReader.kt`、`ReaderVerticalView.kt`

## 已完成实现

阶段 0 已落地的测试设施与旧行为保护：

- `check_reader.py`：文档链接检查、工具单测、临时夹具生成/校验、JVM 运行、JUnit XML 审计、严格 v3 门禁、基准来源/输出校验、报告归档
- 设备测试运行器：显式安装并 `am instrument`，审计 `OK (N tests)` 与指定方法，生成独立 XML
- 目录标注审计、旧投影/断行黄金参考、读取预算与限定堆子进程探针
- 旧版导出：清点编辑/无源书、导出校对文本、ZIP 归档、报告修订/书签/快照等未随 TXT 携带的元数据，并接入「备份与恢复」弹窗
- A06 基准：`benchmark` 模块、4 项 Macrobenchmark、可读页面契约、基准运行器与报告审计；v2 首屏/翻页基线见 02 §6.3

## 尚未完成的重构

- N01–R04 首版 v3：源坐标、会话、范围读取、SQLite 元数据、Piece Table、目录、投影、流式排版/滚动、搜索/选区/朗读/导出、备份恢复
- G/U/K/M/X/Y 后续主线与 Z 联合验收；当前均未开始，不得宣称完成

## 已知失败与阻塞

- 8 项 v3 验收在 v2 上按设计失败；阶段 2–6 逐项转绿，阶段 6 起必须零失败、零跳过
- 真机 `dc39c31d` 可用；模拟器不是当前必需条件
- 不得将成人小说采样素材引入生成器或仓库；当前生成器使用本地原创词库 `tools/novel_text.py`，真实大书只作本机基准
- A08 已提供界面入口和真实 ZIP 设备测试，但 SAF 目标选择仍需人工点击；未把 API/设备测试表述为人工完成
- A06 真书 500 次翻页只测当前 v2；v3 仍需按同一方法复测

## 下一步

1. 提交 A06 收尾；为 N02 补设备测试并复验后提交，再推进 N03–N07

## 重要架构决策

- [ADR-001](ADR-001-storage.md)：v3.0 只实现 B（不可变 UTF-16LE 正文文件 + 追加区 + 平台 SQLite 元数据），不做 Room/KSP/双后端
- 真实基准文件规范路径：`benchmark-fixtures/校花的贴身高手_鱼人二代.txt`；`refer/` 仅留档不入库
- 新旧实现并行期间，严格 v3 验收必须零跳过；阶段 0–5 的已知 v3 红灯只允许原八项存在
