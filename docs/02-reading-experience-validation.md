# 阅读体验升级 · 前后验证记录与验收表

对应[升级方案](01-reading-experience-upgrade.md)。记录日期 2027-01-01。**当前阶段是 v2 基线，v3 尚未实现。** 运行环境为 Windows、Temurin 25.0.5 和项目自带 Gradle Wrapper，历史阅读基线使用本机 JVM，存储探针另列。没有把桌面耗时换算成 Android 首屏、帧率或峰值堆。

## 1. 已执行的检查

| 运行 | 结果 | 解读 |
|---|---|---|
| 原始 `:app:testDebugUnitTest --rerun` | 25 个测试类，147 项报告成功 | 原有 PerfBenchmarkTest 默认直接返回，另开实书运行 |
| 新增 [ReadingExperienceContractTest](../app/src/test/kotlin/reader/layout/ReadingExperienceContractTest.kt) | 5 项通过 | 旧功能契约，随默认套件运行 |
| 新增同文件 [ReaderUpgradeAcceptanceTest](../app/src/test/kotlin/reader/layout/ReadingExperienceContractTest.kt#L129) | 显式开启后 8 项均失败，与预期一致 | 记录 v2 的真实缺口。默认在 v2 跳过，格式切换到 v3 时自动执行，迁移完成删除开关 |
| 首次归档的全量 JVM 套件，启用实书基准并执行 `:app:assembleDebug` | 共 160 项，152 通过，8 跳过，0 错误、0 意外失败。Debug 构建成功 | 不能解释为 8 项目标特性已通过 |

原 [PerfBenchmarkTest](../app/src/test/kotlin/reader/layout/PerfBenchmarkTest.kt) 支持用 `SHULI_BENCH_FILE` 指定外部文件。显式启用但找不到样本时会报错。将原来编辑后对同一数组两份拷贝的比较，改为核对重写前后实际相邻章。所有建库、改写都使用临时文件，原 TXT 只读。

### 改造前后共用的 5 项测试

| 场景 | 已锁定行为 | 还需覆盖 |
|---|---|---|
| 编码和目录 | UTF-8、GB18030、带 BOM 的 UTF-16 解码一致，前言、标题和对话保留，CRLF 转 LF | 非法字节、截断样本、无 BOM、手动纠错和真实 URI |
| 同号异文 | 两处相同编号和标题下都有正文，均保留且能分别搜到 | 卷号重置与跨卷重号、同号不同标题的人工复核 |
| 搜索和定位 | 关键词首个增补字符的代理对横跨 16,384 码元位置，重开后两处偏移为 16,383 和 6，摘要和当前章范围正确 | v2 此处仍整章读。v3 必须再用计数读取器证明实际跨块 |
| 固定分页 | 固定字宽和版心，页首为 0、10、23，逐码元反查，换行归上一页，快计等于实排 | 真实字体与各种微排版开关 |
| 校对 | 在目标词前插字，Diff 片段、位置映射、重新搜索及相邻章正确 | 尚未验证 Android 书签持久化和原文恢复入口 |

### 在 v2 显式运行的 8 项升级验收

| 输入 | 当前实测 | v3 通过条件 |
|---|---|---|
| 一个标题，30,000 码元无换行正文 | 2 章 | 1 章，标题及末尾命中偏移正确 |
| 同上，500,000 | 21 章 | 同上 |
| 同上，2,000,000 | 81 章 | 同上 |
| 无目录，35,000 个无标点字，显式选择一万字一节 | 第1节、第1节（续2） | 第1节到第4节，均不伪造标题，原文计数不变 |
| 两个标题，正则只匹配章号 | 预览含副标题，按相同输入和规则建库后只剩章号 | 完整预览与提交后逐条一致 |
| 含零宽连接符的“👩‍🚀” | 导入后原序列命中 0 次 | 命中 1 次，源偏移与长度正确 |
| 同号同名相邻两行，分隔符不同，接正文和第二章 | 生成 3 个条目 | 只有 2 章，两段正文各归正确章节 |
| 第 6949、6950、6951 章，后两处数字和单位间留半角或全角空格 | 仅识别 1 章 | 3 章均识别，正文落在正确章 |

章节规模含正文之外另加标题和换行，因此不能把实测章数简化成正文长度除以 25,000。以上测试是行为断言。大章用字符串合成，**不能**由此得出内存有界的结论。

## 2. 实书基准

默认样本为项目内 `benchmark-fixtures/校花的贴身高手_鱼人二代.txt`，UTF-8，85,528,917 字节。运行前后 SHA-256 均为 `93F07D9BB91300D5AD87CBBFF3906C64F1DCADCA2A52CAA0640BD5DF2093E231`。已复核归档副本同哈希。refer 仅留档，不作自动回退。两次全量测试均产出 13,852 个目录条目、27,911,832 个规范化 UTF-16 码元，.slb 为 56,397,838 字节。模拟度量下共 114,256 页，40 个采样章快计与实排一致。书长与单章长度分开度量，另保留无换行合成用例。

**目录的实际异常需要作为重构输入。**

- 13,849 个带标题条目中有 465 个全文仅为标题，另有前言及两个虚拟续章。13,852 是当前引擎输出，不能作为新版应保留的正确章数。末尾编号 10488 也不能代表真实章节总数。
- 按 UTF-8 严格解码独立逐行审计得到 534,520 行。去两端空白后，`^第\s*([0-9０-９]+)\s*章` 命中 13,894 个候选行，其中 464 对相邻非空行章号相同。第 10、11 行仅分隔符不同，第 93、94 行则同号不同标题。重复编号也会出现在相隔很远且各有正文的位置。不能把 464 对候选与 465 个仅含标题条目一一等同。
- 第 342,757 行是第 6949 章。第 342,810 至 344,206 行之间第 6950 至 6976 章共 27 个标题的数字与“章”间有空格，直到第 344,263 行的第 6977 章恢复紧邻写法。默认匹配漏掉这批边界，第 6949 章对应的条目达到 25,658 码元，还出现“续2”“续3”。整书有 29 行符合 `^第\d+\s+章`。升级后按源行验证这 27 个边界与相邻正文归属，虚拟续章必须归零。
- 以零基索引记录 v2 对照，前言起点 0，首个编号章起点 236，中间索引 6,926 对应第 3649 章、起点 13,827,793，末条目起点 27,911,820。基准在中间条目末尾改一字后检索“林逸”，命中 23 次，首个章内偏移为 69。全部偏移与该章直接匹配结果一致。以后按正文片段核对，不能依赖旧章号和清洗偏移不变。

| 操作 | 倒数第二次全量 ms | 最后一次全量 ms |
|---|---:|---:|
| 1 MiB 样本、10 条规则 | 36.07 | 39.68 |
| 无 .slb 建库 | 407.13 | 482.14 |
| 打开已建 .slb | 6.04 | 9.79 |
| 全书读取加计页 | 804.48 | 938.50 |
| 中间章改一字并重写文件 | 80.39 | 100.38 |
| 全书无命中搜索 | 91.12 | 186.18 |

两列使用同一生产实现，均运行了实书检索的逐项偏移断言。它们体现运行波动，不能当成升级前后收益。十规则样本分析与默认建库是两个独立步骤。页数基于 20 px 正文模拟字宽、340 × 680 px 版心、34 px 行高、12 px 段距、42 px 标题行高、18 px 标题后距和孤寡行控制。线程累计分配量不等于峰值驻留内存。

### 在项目根目录复跑

```powershell
# 当前旧功能和构建。默认从项目 benchmark-fixtures 目录读取样本，也可以指定另一位置的同一本 TXT。
$env:SHULI_BENCH = 'true'
# $env:SHULI_BENCH_FILE = 'D:\samples\校花的贴身高手_鱼人二代.txt'
try {
    .\gradlew.bat :app:testDebugUnitTest --rerun :app:assembleDebug --console=plain
    if ($LASTEXITCODE -ne 0) { throw '回归或构建失败' }
    Select-String -SimpleMatch '[BENCH]' -Path 'app/build/test-results/testDebugUnitTest/TEST-reader.layout.PerfBenchmarkTest.xml'
} finally {
    Remove-Item Env:SHULI_BENCH -ErrorAction SilentlyContinue
}
```

```powershell
# 单独验证未来行为。v2 预期 Gradle 报失败，完成升级后必须零失败、零跳过。
$env:SHULI_VERIFY_READER_V3 = 'true'
try {
    .\gradlew.bat :app:testDebugUnitTest --tests 'reader.layout.ReaderUpgradeAcceptanceTest' --rerun --console=plain
} finally {
    Remove-Item Env:SHULI_VERIFY_READER_V3 -ErrorAction SilentlyContinue
}
```

两次运行会共用 Gradle 测试结果目录。做正式对比时先归档每次的 XML、运行标识和输入摘要。删除旧接口时把导入、读回、定位与排版的调用换成新适配器，保持断言独立。当前的 `EngineUpgradeTest` 中指定 400 字后必须出续章的测试、`LargeBookInteractionTest` 中默认无标题硬上限的测试要随规格改写。用“无标题模式与用户选择相符”和“读取预算有界”替代原约束，不可仅删除失败用例。

## 3. 实施期间的前后对照矩阵

下表均为待实施的测试，需在对应生产改造前补齐旧版记录，再用同一输入验收新版。旧错误写成期望失败的独立验收，禁止计入旧功能的通过数。

| 组 | 旧版先记录 | 新版通过标准 |
|---|---|---|
| 导入与编码 | 原始字节、识别结果、首屏可读时间、首末标题、空行及合段差异 | 在 UTF-8/16、GB18030、多字节截断、CRLF 跨块、慢源、第一章超长、断流重试与取消下无乱码、重字和虚假完成 |
| 分章质量 | 优先标注本地小说中的卷章重号、卷首目录、空格章号、作者附言、对白引用章名、序跋番外、同号异文与超长前言 | 逐例核对标题范围、层级和正文覆盖。漏章与误拆分别计数。样本未独立标注前不报泛化准确率，不按书本数设门槛 |
| 目录交互 | 13,852 个条目下打开、拖到底部、过滤、回到当前章、缺名检测、批量更名及取消 | 预览等于提交，重分章不改变源字符流。过滤后选中 ID 正确，后台扫描不打断拖动 |
| 普通章排版 | 保存实书标题及有标题标志、各章长度、采样搜索位置、逐页起点、行数、字形边界与截图 | 相同投影和模拟度量下逐项对照，任意变更需列原因。逐章比较显示、计页和检查点恢复结果 |
| Unicode 与跨块 | 随机换行、超长英文串、标点串、组合音标、emoji、代理对、方向混排、中文量词 | 用 1、2、7、257、4096、16384 和随机长度喂同一内容。断行和命中结果不随块长变化，选区、复制、TTS 不切簇 |
| 版式切换 | 记录日夜、亮度、背景、字体、字号、边距、标点、简繁、页眉脚切换前的目标句 | 换色触发正文重排 0 次。字号、横竖屏、分屏、系统缩放和分页滚动互切后目标句仍可见，计页与绘制配置一致 |
| 翻页与导航 | 七种分页效果与滚动的点击、反拖、连点、音量键、自定义热区、预读未完成、跨章回翻 | 每次提交恰好移动一次。第 2 页拖至同章 80%，连续两次同章跳，切到滚动后同章再跳，前后翻可逆，无空白或旧请求覆盖 |
| 进度与生命周期 | 书架继续阅读、目录返回、单页书、长段滚 20 屏、翻页后立刻退后台或进程回收 | 恢复同一可见源位置，滚动同版式误差 ≤1 行。末尾只在确认时出现。跳转不虚增读字量，隐藏和锁定状态不被绕开 |
| 搜索与朗读 | 当前章、全书、跨书命中及片段，取消、无命中、长句、暂停续读、定时和换章 | 边界命中恰好一次。首个结果可提前展示，跨页高亮正确。TTS 过期回调、音频打断和无引擎有确定反馈 |
| 编辑、书签与备份 | 50 万字章中间改字，连续两处修改，前插、删区、改名、恢复、重分章、再重开 | 以真实持久层验证书签、修订、阅读位置和原文引用。未改片段逐字节一致，多处补丁不损伤中间位置，完整备份换机可恢复 |
| 批处理与导出 | 原格式黄金文件，编码回退、整书替换、跨边界正则捕获、净化顺序和外部写回 | 相同导出选项逐字节一致，批量替换与参考实现等价。取消、磁盘满、权限失效不提交半成品 |
| 并发与故障 | 模拟计页、搜索、阅读、编辑、LRU 淘汰并发，分别在写片段、写元数据、切版本时杀进程 | 只恢复完整旧版或新版，无过期缓存覆盖、已关闭句柄读取或错位记录 |
| 无障碍与舒适度 | TalkBack 遍历、触控目标、振动、深浅色、仿真降级、墨水屏、刘海与底部手势 | 仅当前视口可朗读、控件可操作。高对比方案达标，菜单和系统栏不遮挡正文，退出后恢复显示状态 |

## 4. 性能和内存验收方法

- **分层验证** 核心算法用 JVM 差分测试、属性测试、限定堆和计数读取器。Android 端补充 Compose UI 测试、Macrobenchmark、帧跟踪和堆分析。现有 app 构建仅声明 JUnit 测试依赖，设备套件需要新建。不要以截图或 JVM 计时替代真机。
- **设备与环境** 建议至少在低内存 60 Hz 机型、中端 120 Hz 机型和大屏环境上验证，覆盖最低支持 API 24 与较新系统。固定同一台设备、版本、字体、显示缩放、动画、温度和电源条件。用接近 release 的可分析构建，区分无缓存、已有正文无排版缓存、热打开三种状态。每场景先预热 5 次，再至少 30 次取 P50、P95 与最大值。翻页另采 500 次连续操作。
- **合成大章** 以第 5 节的输入清单逐项覆盖常见网文和异常长行，无需把每种形态重复到每种尺寸。完整性能测试另测首屏、连续翻页、50% 冷跳、断点热跳、末页回翻、无命中搜索、中部改字和还原。
- **采样方法** 记录请求到可读帧、触摸到第一帧、超时帧、主线程阻塞、读入字节、最大单次分配、峰值 Java 堆、原生堆、PSS、GC、缓存占用、后台 CPU 时间和磁盘写放大。单测读预算时关闭其他任务，另跑带计页、搜索、TTS 的混合负载。
- **前后报告** 每行记录输入摘要、版式键、版本、设备、旧值、新值、变化率、失败复现步骤和证据路径。新行为没有旧对照时单列绝对值。只要内容丢失、标记错位、空白页、崩溃或不可恢复的半提交存在，就不放行。

下列数值为**待设备基线校准的建议预算**，并非本轮测得的能力。 保留堆只计阅读会话可达的正文缓冲、行、页和检查点对象，固定版心、字体、预取范围与稳定翻页次数，在同等 GC 条件下对比 500k 与更大样本的去重保留量。Compose、Skia、位图、字体、native 与 PSS 单列并检查趋势，不能靠把分配转移到其他层满足指标。单字编辑检查写入范围和文件增量，禁止复制整部小说。

| 指标 | 初始目标 |
|---|---|
| 中端机已建库打开到可读、首次本地导入到可读 | P95 分别 ≤300 ms、≤1.5 s，慢外部提供方另报等待时间 |
| 翻页与滚动 | 已预取时输入到首个视觉反馈 P95 ≤2 帧。常规模式超预算帧占比 <1%，仿真单列并验证降级 |
| 搜索定位与跳转 | 已有断点 P95 ≤100 ms。冷跳显示目标上下文 P95 ≤300 ms。冷算精确页数单列且支持取消 |
| 工作集 | 相同版心下从 500k 到 2M 再到 39 MB、85.5 MB，稳定翻页后的正文与排版保留堆增量建议 ≤4 MiB。首次单页不扫描完整章。主线程磁盘读取和整段排版均为 0 |
| 全书后台任务 | 普通书冷建库、精确计页、搜索与局部编辑 P95 初始回退预算 10%。先保证前台帧时间，超出需逐项解释并复测 |

推荐第一条真机自动化旅程为“导入 → 搜索同章中部 → 加书签 → 换字体 → 切滚动 → 校对前文 → 重分章 → 退后台重开 → 书签跳回 → 朗读 → 导出”。每步保存屏幕中目标原文的范围和截图，最终对照导出的目标句及原文恢复结果。

## 5. 本轮新增的可执行检查

[检查入口](../tools/check_reader.py) 使用项目 Wrapper。默认检查 docs 下行内相对文件链接、生成器单测、临时生成与校验、完整 JVM 套件及 JUnit XML。临时文件自动清理，不依赖私人藏书。只检文件路径，不检 Markdown 标题锚点。实书性能另按第 2 节显式启用。

```powershell
python tools/check_reader.py --docs-only
python tools/check_reader.py
python tools/check_reader.py --v3
```

严格入口与设置 `SHULI_VERIFY_READER_V3=true` 后运行同一脚本等效。Gradle 失败、缺少验收类、目标方法不足八个或任何跳过都失败。v2 下严格入口应失败，无需为通过而放宽断言。此入口供本地和 CI 调用，原生 Gradle 命令不执行脚本的 XML 审计。

| 输入 | 现有检查 | 还缺的证明 |
|---|---|---|
| [八个固定夹具](../benchmark-fixtures/large-chapters/README.md) | 随机原创场景，只参考段长和对白统计，不读取或抽取原书。重放核对清单、摘要、标记。JVM 检查标题数与 18 个标记 | 实际搜索偏移、编辑、滚动和分页覆盖 |
| [NovelInputTest](../app/src/test/kotlin/reader/layout/NovelInputTest.kt) 临时压力样本 | 85,528,517 字节的 UTF-8 单章，另测 200 万码元无标点、密集标点、连续英文单段，核对标题与字符数 | 有界内存、首屏耗时和取消仍需验证 |
| 自造小说短片段 | 目录页、卷号重置、楔子番外、对白、连续空行，比较不同读取步长的正文和标题。CRLF 和代理对强制跨读，强制 UTF-8 输入观察非法字节替换 | 一致性不代表分章准确。v3 仍需标注边界及报告坏字节位置 |

真实样本及生成 TXT 不进 APK 或公开仓库。生成器、合成规则、测试源码与无正文摘要可以复验。样本档案不作首次安装依赖。

### 本轮复验结果

2027-01-01 在原 160 项之上增加 4 项 JVM 测试。使用相同输入分开记录旧行为和未来验收。

| 命令或检查 | 本轮结果 |
|---|---|
| 启用 `SHULI_BENCH=true` 运行完整检查 | 164 项 JVM 测试，156 通过、8 跳过、0 失败。实书名、目录数、规范化长度、建库字节数及模拟总页数与第 2 节一致 |
| 严格入口 `--v3` | 164 项中原 8 项目标行为全部执行并失败，进程返回 1，现有 v2 不能通过 v3 门禁 |
| 将上面的 v2 成功报告交给严格 XML 审计 | 拒绝 8 个跳过，不能把旧基线用作新版通过证明 |
| 合成输入 | 7 项生成器回归通过，临时重放 8 个文件校验通过，JVM 消费全部 8 个文件 |

默认单测独立运行前三类巨段和短样本。完整检查入口另传 `SHULI_FIXTURE_DIR`，启用 85.5 MB 样本与 8 个夹具。以上均为输入和数据层证据，不覆盖端到端首屏、屏幕恢复和持续翻页。

## 6. 专项测量与限制

### 6.1 原始行统计

| 原始特征 | 实测 | 设计影响 |
|---|---:|---|
| 物理行与非空行 | 534,520 / 521,102 | 行数、自然段数和目录条目数分别记录 |
| 空行 | 13,418 | 本书均为单个空行，长串空行另造样本 |
| 下一非空行符合数字章标题的空行 | 13,402 | 折叠空行前先给标题识别器提供上下文 |
| 行首恰有两个全角空格的非空行 | 507,681 | 共 1,015,362 个缩进字符。v2 已裁掉这类行首空白，不重复计入性能收益 |
| 不换行空格 U+00A0 | 3,081 | 保留不换行语义，测试夹在数字与单位间的情形 |
| U+FEFF 与 U+0001 | 176 / 1 | 分清文件头标记、内部连接语义和控制字符残留 |

### 6.2 存储访问探针

[原始记录](storage-probe.txt) 对应 M2012K11AC、Android API 33、SQLite WAL。用 `python tools/run_storage_probe.py` 在单台已连接测试设备的临时目录执行，需要 ANDROID_HOME、SDK 36、Build Tools 36.0.0、JDK 与 adb。探针执行后清理临时文件，不安装 App。系统在初始化 SQLite 时记录 MIUI 主题配置文件缺失，探针完成全部轮次，两种路径的校验和一致。

[测试程序](../tools/StorageProbe.java) 为每轮新建 56 MiB 固定种子字节，划成 1,792 个 32 KiB 窗口，两组都读 SQLite 版本行并把每块解到复用字符数组。B 用文件，C 用每行一个 BLOB，按主键查 Cursor。按 B、C、C、B 重复三组，表中取每种六轮的中位数，每轮随机读 512 次。第二次顺扫时 B 连读，C 一次最多查 8 行。

| 指标 | B 文件加 SQLite | C 分块 SQLite |
|---|---:|---:|
| 重开版本与首块 | 3.39 ms | 1.45 ms |
| 随机读每轮 P50 / P95 的中位数 | 36 / 141 μs | 160 / 202.5 μs |
| 按块逐次寻址遍历 | 57 ms | 426.5 ms |
| 连读或批读遍历 | 57 ms | 219 ms |
| 随机段 Java 已用堆相对起点的最大观测增量 | 0 KiB | 19,184 KiB |
| 同段 native 堆相对起点的最大观测增量 | 0 KiB | 2,350 KiB |
| 追加两字节加版本行后文件长度合计增量 | 4,154 B | 8,272 B |

文件刚写入，系统缓存未清空。堆采样受 GC 影响，零增量不能证明零分配。最后一项是简化提交后逻辑文件长度差，未测真实闪存写放大、片段索引、断电恢复或备份耗时。没有覆盖 API 24、冷盘、真实字形、翻页帧和 App 可读首屏。后端取舍见 [ADR-001](ADR-001-storage.md)。

### 6.3 阶段 0 测试设施与设备基线（2027-01-01）

- 工具与生成器：`python -m unittest discover -s tools -v` → **46 项通过**（含 XML 审计负对照、设备输出审计、夹具生成器、A06 基准报告审计）。
- 普通 JVM 门禁：**188 项，8 项 v3 验收跳过，0 失败**，归档 `build/acceptance/20270101T084951Z-normal`。
- 严格 JVM 门禁：**188 项，8 项 `ReaderUpgradeAcceptanceTest` 全部执行并失败，进程返回 1**（v2 预期红灯），归档 `build/acceptance/20270101T085719Z-v3`。
- 真机 `dc39c31d`（M2012K11AC，API 33）：A05 `deviceSuiteActuallyRuns`、A07 `orderedFailuresAreObservable` 各 1 项通过，A08 `editedBookWithoutSourceCanExitV2` 与 `legacyLibraryArchiveIncludesCurrentTextAndManifest` 2 项通过；对应 `build/acceptance/20270101T072751Z-device-ReaderDeviceSuiteTest`、`20270101T080039Z-device-OrderedFailureDeviceTest`、`20270101T090002Z-device-LegacyV2ExitDeviceTest`。

**A06 首屏与翻页基线（v2，真实书《校花的贴身高手》，85,528,917 B，SHA-256 `93f07d9b…e231`）**。release-like、profileable 的 v2 应用，设备 `dc39c31d`（M2012K11AC，API 33）。由于 MIUI 拒绝 benchmark 库的 shell 卸载重装，关闭 ART 编译重置（`androidx.benchmark.compilation.enabled=false`），测的是已安装 ART 状态。基准运行器现支持 `--sample-file`，只记录输入字节数与哈希，不把真实正文复制进归档或日志。

**30 次首屏测量**（`build/acceptance/a06-benchmark-full-real2/SUMMARY.md`）与 **500 次真实翻页提交**（`build/acceptance/a06-pageturn-500-commits/SUMMARY.md`）分开归档；翻页场景严格审计 `PageCommitCount >= 500`。此前 10 次/100 次的合成基线保留为 `build/acceptance/a06-benchmark-final2/`。

| 场景 | 样本数 | 探针 P50 / P95 ms | 系统 TTID 中位数 ms | frame CPU P50 / P95 ms |
|---|---:|---|---:|---|
| 无缓存：冷启动并导入真书 → 可读 | 30/30 | 2579.6 / 3818.9 | 500.0 | 5.12 / 26.98 |
| 有正文、无进程内排版：冷启动 → 书架 → 点击继续阅读 | 30/30 | 918.5 / 3553.7 | 802.6 | 10.10 / 72.86 |
| 热恢复：进程和阅读页仍存活，Home → 恢复 | 30/30 | 35.9 / 773.3（仅恢复探针） | 139.7 | 6.04 / 20.43 |
| 连续翻页：500 次滑动 + 每次等待源范围变化 | 500 提交/500 翻转 | — | — | 9.05 / 17.80 |

约束与说明：

1. 探针 P50/P95 含 UiAutomator/轮询/shell 开销，是首读页面的上界；热恢复用系统 TTID 作为启动指标，不把 `startActivityAndWait` 对已运行 Activity 的固定约 2 s 回退计入。
2. 这是 v2 工程基线，不是 v3 性能成绩；没有可持久化排版缓存，所以“有正文无排版”用冷进程表示。
3. 真实书冷导入场景每次迭代都会导入一本 85MB 真书，基准运行器现于每个场景前清理应用数据并重新部署同一输入，避免 30 份副本污染后续热恢复/翻页 setup。先前一次全量运行曾因此超时，已修订，不计为通过。
4. 500 次滑动测试必须等待每次 `reader-page` 源范围变化；早期只发 500 次快速滑动时只记录了 66 次 PageCommit，已改为严格等待提交并审计 `PageCommitCount >= 500`。
5. 真实字体渲染、冷盘、低内存设备、Java/native/PSS 堆与电池尚未测量；不能以本表推断 v3 预算。

**N02 同章绝对跳转（阶段 1）**：`ReaderNavigationGate` 为每次绝对跳转分配单调递增请求号，`PagedReader` 与 `ReaderVerticalView` 的加载 effect 都以请求号重触发，并在发布页面、章节文字、进度或页数缓存前校验是否仍为最新请求；两视图的切换入口统一使用该门。JVM `ReaderNavigationTest` 3 项通过（最新请求获胜、取消后的陈旧请求不可提交、请求号单调唯一）。设备端以仅测试启用的 `ReaderNavigationTestHooks.beforeChapterLoad` 让同一章第一次读取延迟 1.8s、第二次延迟 120ms，再让第一次晚到，验证最终只保留低目标且不被覆盖：

- 分页视图 `ReaderNavigationDeviceTest.latestSameChapterRequestWins`：真机 1 项通过，归档 `build/acceptance/20270101T110347Z-device-ReaderNavigationDeviceTest/`。
- 滚动视图 `ReaderNavigationVerticalDeviceTest.latestSameChapterRequestWinsInVerticalReader`：真机 1 项通过，归档 `build/acceptance/20270101T110413Z-device-ReaderNavigationVerticalDeviceTest/`。滚动锚点按段落定位，进度文字按屏尾值显示；测试同时验证状态切换后先等待一帧再 `scrollToItem`，避免段落表切换与滚动测量重入导致 Compose 崩溃。

这两项设备测试使用原创缩进段落小样和 80 段以内章节，只验证导航竞争，不替代 N07 的同句版式保持与阶段 1 的完整人工旅程。

**N03 翻页与取消（阶段 1）**：新增纯会话层 `PageTurnSession`。相对翻页只能由当前有效 token 提交一次；提交前冻结当前页与两侧邻页，动画过程只消费冻结快照。未就绪时保持当前屏并只记一个待办方向；新触摸、切后台、绝对跳转都丢弃当前转场与待办，取消后页面零移动；每次成功提交恰好移动到相邻一页。JVM `PageTurnSessionTest` 9 项通过，覆盖重复 finish 拒绝、连点至多一个待办、邻页未就绪保留当前页、拖过阈值后反向取消、书边拖动不产生待办、后台中断零移动、绝对跳转清除待办与章节边界跨页。真机 `ReaderPageTurnDeviceTest.interruptedTurnNeverCommitsTwice` 1 项通过，归档 `build/acceptance/20270101T111937Z-device-ReaderPageTurnDeviceTest/`：用 `ReaderNavigationTestHooks.beforeChapterLoad` 暂卡邻章，连点两次后只翻一页；反向拖释放后页面不变；Shell 点击后立即 HOME 中断 Slow 动画，恢复后页面仍在原页；随后单次正常点击只前进一页。完整 JVM 门禁 204 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T112013Z-normal`；N02 分页设备回归在 N03 集成后通过，归档 `build/acceptance/20270101T112040Z-device-ReaderNavigationDeviceTest/`。既有 `ReaderPrefetchTest` 的倒数第二页预读次序测试继续通过。

**N04 跳转预览和回退（阶段 1）**：新增 `ReaderJumpSession.kt` 的 `ReaderJumpHistory` 与 `JumpPreviewSession`。拖动开始即锁定比例口径（字符比例或当时已有的精确全书页数），并冻结起点与章节偏移/页数快照；精确页数在拖动中补齐不会改变本次口径。`jumpGlobalOffsetForRatio` 以 Double 计算比例、返回 Long 源偏移；`jumpPageForRatio` 计算 1-based 目标页；`locateJumpOffset` 以章节起点反查。每次预览更新只返回预览（章名、目标源位置、经 `ChapterFile.readWindow` 有界读取的上下文），不写正式进度也不入栈；`commit` 才原子入栈一次，`cancel` 不入栈。历史支持源偏移重新解析（重分章后由当前章界映射）且页面级入栈只忽略同一页、字符级入栈只忽略同一源位置。JVM `ReaderJumpSessionTest` 11 项通过，真机 `ReaderJumpPreviewDeviceTest.previewDoesNotChangeHistory` 1 项通过，归档 `build/acceptance/20270101T112715Z-device-ReaderJumpPreviewDeviceTest/`：真实进度条一次拖动只入栈一次，返回原句一次后再次打开菜单不再有返回入口。完整 JVM 门禁 215 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T112649Z-normal`；N03 翻页设备回归通过，归档 `build/acceptance/20270101T112615Z-device-ReaderPageTurnDeviceTest/`。阶段 1 的 v2 回退落点为原页源偏移，精确句锚点由 N05/N07 递进。

**N05 可见位置持久化（阶段 1）**：新增 `ReaderProgressSession`，只为已绘制/已提交的可见锚点推进单调序号；后台/退出取最新可见快照（未完成跳转不会写入），旧序号保存完成不会清掉更新的待保存快照。`LocalBook` 新增并持久化 `lastReadSeq`；`BookRepository.updateProgress`/`saveProgressInBackground` 接收序号，序号小于等于已持久生成数的保存被拒绝；无序号的手工进度覆盖会推进生成数。`ReaderScreen` 将 `progressReady` 与 `ReadingAnchor` 一起收集，600 ms 防抖只保存最新待保存快照，并在 `ON_PAUSE/ON_STOP` 与 `onDispose` 调用后台刷新。JVM `ReaderProgressSessionTest` 8 项通过（含 `lastVisibleWinsAfterRestart`、后台只取最新可见锚点、旧保存不能清除新待保存、重复锚点不推进序号、重启后旧序号拒绝）。真机 `ReaderProgressPersistenceDeviceTest.lastVisibleWinsAfterRestart` 1 项通过，归档 `build/acceptance/20270101T113151Z-device-ReaderProgressPersistenceDeviceTest/`：真实翻两页后回桌面前磁盘索引仍为旧位置，后台刷新后为最新页；新建 `BookRepository` 从磁盘加载得到最新序号与位置，旧序号保存被拒绝且磁盘不变；恢复 App 后阅读页仍为最后可见页。完整 JVM 门禁 223 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T113219Z-normal`；N04 设备回归通过，归档 `build/acceptance/20270101T113300Z-device-ReaderJumpPreviewDeviceTest/`。v2 以页首/段首为可见锚点，像素级滚动位移随阶段 3 行组视图接入；真机进程强杀后的冷重开在阶段验收补验。

**N06 阅读量与完成语义（阶段 1）**：新增 `ReadingSessionLedger`，只把已绘制页面的全局源区间并集计入阅读字数：跳转产生的缺口不计入，回读已覆盖区间不重复计入，重叠区间只计新增部分。完成语义改为独立事件：`LocalBook.isFinished` 持久化并与进度百分比分离；分页视图在章节文件已封存且当前为全书最后一页时，前翻越界调用 `onBookFinished` 写入完成标志；自动阅读到达末尾与元数据弹窗状态同样写该标志，书架/统计的“已读完”均改用 `isFinished`（旧数据按进度 1.0 迁移）。`ChapterFile.markComplete` 现在通知完成状态，避免短书完成信号丢失。`ReaderScreen` `onDispose` 不再用 `progressRatio * totalChars` 推算字数，改为记录真实前台活跃时长（`ReadingSessionTracker`，后台/空闲截断）与账本未上报字数，且仅活跃满 3 秒才记统计。JVM `ReadingSessionLedgerTest` 8 项通过（含 `jumpsDoNotInflateReading`、单页首屏不算完成、相邻/重叠/回读并集、空区间、前后台/空闲时长界）。真机 `ReaderReadingAccountingDeviceTest.jumpsDoNotInflateReading` 1 项通过，归档 `build/acceptance/20270101T114203Z-device-ReaderReadingAccountingDeviceTest/`：单页书首屏显示 0.0% 且未完成，前翻越界后仅完成标志置真而进度仍小于 1；长书滑条跳到后段不置完成，退出后统计字数为正且小于全书一半，跳转缺口未计入。完整 JVM 门禁 231 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T114243Z-normal`；N05 进度持久化设备回归通过，归档 `build/acceptance/20270101T114317Z-device-ReaderProgressPersistenceDeviceTest/`。v2 的完成入口为分页越界、自动阅读末尾和元数据“已读完”状态；精确句级活跃范围与阶段 3 行组视图统一后再收紧。

**N07 同句换版式（阶段 1）**：新增 `RelayoutFocusSession`：一次连续调版从第一次变更锁定 `(chapter, charOffset)` 焦点，后续变更只推进 generation；旧 generation 的帧不能提交；取消返回原始焦点，完成后才释放。`ReaderScreen` 在版式相关设置（`TypographySpec` 或 `pageMode` 变化）时开启/延续预览 burst，900 ms 无后续变更才结束，并把冻结的 `focusAnchor` 传入分页与滚动视图。分页视图以冻结锚点调用 `pageOf` 定位目标页，保留旧页直到新页提交；滚动视图在新帧/设置变化后重新定位到包含焦点的段落。JVM `RelayoutFocusSessionTest` 6 项通过（连续十次变更保持首焦点、取消恢复、旧 generation 拒绝、完成后新 burst 捕获新焦点等）。真机 `ReaderRelayoutFocusDeviceTest.relayoutKeepsOriginalFocus` 1 项通过，归档 `build/acceptance/20270101T114701Z-device-ReaderRelayoutFocusDeviceTest/`：停在第 2 页后连续点 10 次 A+，持久化字号确实增大，最终页面仍包含首次变更锁定的源偏移。完整 JVM 门禁 237 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T114939Z-normal`。阶段 1 累计真机回归 10 个套件：A05、A07、A08、N02 分页/滚动、N03、N04、N05、N06、N07；首次累计运行中 N05 引入的后台刷新与 A05 清理测试库发生 `index.json.tmp` 异步写竞态，修复为后台进度/完成写入对已删除库目录安全忽略后 A05 重跑通过，归档 `build/acceptance/20270101T114915Z-device-ReaderDeviceSuiteTest/`，其余套件通过。阶段 1 合并旅程按任务级设备证据组合验收（分页/滚动同章跳、翻页取消、跳转预览回退、后台刷新/重开、完成语义、连续字号保持）；滚动“同版式误差 ≤1 行”和单条端到端合并脚本留待阶段 3 新读端复跑与 Z02。

**S01 范围读契约（阶段 2）**：在 `reader.layout.TextSnapshot` 建立 `TextSnapshot`（`revisionId/readableEnd/sealed/readInto/close`）、`TextRangeSource`、安全范围适配器 `BoundedTextSnapshot`、仅按实读量前进的 `TextSnapshotCursor` 与独立的 `TextSnapshotTruncatedException`。`readInto` 先校验起止、目标偏移与容量且不触碰底层源；开放前缀到 `readableEnd` 返回 0（等待新快照），封存到达末尾返回 -1，正长度请求返回实际写入码元数（允许底层短读，不强凑整块）；`start + count` 不做可能溢出的求和，而是以 `readableEnd - start` 夹取，`Long.MAX_VALUE` 附近安全；底层返回非法计数抛 IO 异常，截断异常原样传播；`close` 幂等且关闭后拒绝读取。JVM `TextSnapshotContractTest` 7 项通过（含 `boundedReadsDistinguishWaitAndEof`、仅半块短读、开放尾等待/封存尾 EOF、非法下标与超限请求在源调用前拒绝、`Long` 溢出安全与非零目标偏移、截断独立报错、跨窗口短读游标、零长度/单码元/关闭幂等）。完整 JVM 门禁 244 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T120230Z-normal`；本任务为 J 级契约，无新增真机项。

**S02 连续正文与校验（阶段 2）**：新增 `reader.layout.TextContentFile`，定义 v3 连续正文文件（`.slb3` 逻辑格式）：固定 40 字节小端头（`TSN3`、版本、头长、16Ki 块字符数、总字符 Long、块数、正文起点、头 CRC32）、每块 32 字节 SHA-256 校验表、连续 UTF-16LE 正文、84 字节尾（`TND3`、封存总字符与字节数、正文 SHA-256、独立源字节 SHA-256）。`TextContentFiles.open` 只读头、尾与长度，验证 magic/版本/头 CRC/块数/正文起点/文件长度/封存长度，不扫描正文；文件写入原子暂存后替换，块表与整文摘要同时计算。`TextContentSnapshot.readInto` 复用 S01 契约，按 `bodyStart + 2L × charOffset` 寻址，单次最多取 16Ki 码元，读取前验证所有触及块的校验和；`verifyAll` 验证全部块与整文摘要，供导入/完整备份路径使用。`ContentFileIo` 可注入计数包装，证明热开只读头尾、全量校验覆盖正文。JVM `TextContentFileTest` 6 项通过（含 `rangeReadRejectsCorruptedMiddle`：翻坏中间块字节后窗口读取与全量校验均报 `TextContentCorruptedException` 且首块仍可读；短头/截尾/额外字节拒绝；伪造长度并重算头 CRC 仍被块数/尾长拒绝；热开不扫正文；双摘要分离与 UTF-16LE 偏移；20,000 码元跨 16Ki 窗口短读游标）。完整 JVM 门禁 250 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T120525Z-normal`；本任务证据为计数读取器与 JVM 文件集成测试，真机 SQLite/元数据事务在 S03 接入。

**S03 元数据事务（阶段 2）**：新增 `com.shuli.reader.data.ContentMetadataStore`，使用平台 SQLite 单库与短事务（`PRAGMA foreign_keys=ON`、`busy_timeout=5000`），schema v2 建 `books`、`content_files`、`content_revisions`、`content_pieces`、`structures`、`chapters`、`revisions`、`reading_positions`、`bookmarks`、`reading_sessions` 表及 `idx_content_pieces_root_start`、`idx_chapters_structure_start` 等索引；v1→v2 迁移仅补阅读会话表并保留既有数据。注册文件只接受私有相对路径与 UTF-16LE，校验字节上界/校验范围/SHA-256；发布单片段根时校验作品连续、片段覆盖总长度、引用文件已提交且未越过其已提交 UTF-16 上界；发布目录校验章节连续覆盖修订长度、标题范围落在章内、修订与结构属于同一书。`publishRoot(bookId, expectedRevision, revisionId, structureId)` 在单事务内以 `COALESCE(active_revision,'')` 做 CAS，同时切换修订与结构并重验引用上界；`readRoot` 在事务内一次取回根、修订、结构、片段与章节，任何版本/结构错配或越界都拒绝可见。真机 `ContentMetadataDeviceTest` 3 项通过，归档 `build/acceptance/20270101T121836Z-device-ContentMetadataDeviceTest/`：`revisionRootPublishesOnce` 覆盖原子根发布、旧父版本 CAS 失败、错配修订/结构拒绝、两连接并发仅一个发布者成功、重开后根一致；`invalidPathsBoundsAndConstraintsAreRejectedAtomically` 覆盖私有路径、重复约束、未提交文件尾、越界与有空洞片段的事务回滚；`indexesCoverPredecessorsAndSchemaUpgradePreservesData` 覆盖 `EXPLAIN QUERY PLAN` 命中两个前驱索引与 v1→v2 迁移保留数据。TDD 证据：首次实现运行先暴露 `PRAGMA busy_timeout` 调用错误；随后以负对照同时移除 `publishRoot` 预检与 SQL 父版本条件，`revisionRootPublishesOnce` 按预期失败，恢复后 3 项重跑通过；完整 JVM 门禁仍为 250 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T121857Z-normal`。

**S04 租约和并发（阶段 2）**：新增 `reader.layout.SnapshotLeaseManager` 与 `PerBookSerialGate`。租约管理器以引用计数 pin 快照；同 key 复用活快照；LRU（`maxIdleEntries`）只淘汰未租用的空闲句柄，有租约时 `delete` 返回 false 且旧读者继续读旧快照；释放/关闭幂等，管理器关闭后再次释放安全且后续 acquire 拒绝；打开失败不留下空条目。`PerBookSerialGate` 用每书 `Mutex` 串行同一本书的写准备，不同书可使用不同锁并发准备。JVM `SnapshotLeaseManagerTest` 4 项通过（`leasedReadersSurviveEviction`、LRU 只淘汰空闲与 opener 异常无残留、关闭后释放幂等、同书串行/跨书重叠）。真机 `ContentLeaseDeviceTest.leasedReadersSurviveEviction` 1 项通过，归档 `build/acceptance/20270101T122204Z-device-ContentLeaseDeviceTest/`：以真实 `.slb3` 文件与关闭语义验证旧租约在替换根/LRU/删除请求下仍读取旧正文，重复释放一次不关闭，最后一次释放后删除关闭且再读被拒绝。完整 JVM 门禁 254 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T122228Z-normal`。TDD 流程如实记录：S04 测试在实现之后补充，未取得初始红灯（仅编译期可见性错误）；按 6.1 补做隔离负对照——临时让 LRU 淘汰被租用条目，`leasedReadersSurviveEviction` 与 `lruEvictsOnlyIdleEntriesAndOpenerExceptionLeavesNoEntry` 2 项失败，恢复后 4 项通过。

**S05 版本和位置分离（阶段 2）**：新增 `com.shuli.reader.data.ContentPosition`（`ContentReadingPosition`、`ContentBookmark`、`PositionWritePolicy`）并在 `ContentMetadataStore` 实现位置/书签持久化。权威位置只保存 `(bookId, revisionId, utf16, affinity, context, writeSequence)`，书签稳定 ID 绑定同一修订锚点，不存页码或章序；`saveReadingPosition` 只接受当前已提交正文修订，偏移必须在 `0..length` 内（允许末尾锚点），写序号严格递增且更新使用 `book_id + write_sequence` CAS，旧修订与迟到/同序号保存返回 false 且不改动现有值；`addBookmark` 校验修订属于同书已提交且偏移在界内，重复 ID 返回 false，`deleteBookmark` 只删关联。结构仍由 `publishStructure` 的规则摘要与标题源范围描述，重分章只切结构根、不写正文文件。TDD 红灯：新增 JVM `ContentPositionTest` 2 项与真机 `ContentPositionDeviceTest.structuralChangeLeavesSourceUntouched` 在实现前分别因 `NotImplementedError` 失败。转绿后 JVM 全量 256 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T122823Z-normal`；真机归档 `build/acceptance/20270101T122803Z-device-ContentPositionDeviceTest` 为 `OK (1 test)`。真机用真实 `.slb3` 与 SQLite 验证：2 章重分为 4 章（改章界/标题/标题范围）后正文字节、文件长度和 SHA-256 不变，重开数据库后位置与书签仍为 `r1` + 原绝对 UTF-16 偏移 + 原亲和，按新结构解析仍命中“子丑寅卯辰。”与“己庚辛壬癸。”；旧修订与迟到保存被拒，越界保存抛错且不覆盖；删除书签后位置与正文不变。JVM 契约另验证同源重分章下 `SourceAnchorIndex` 绝对偏移与跨章边界归属稳定、内容文件与双摘要不变。

**S06 书架与会话绑定（阶段 2）**：新增 `com.shuli.reader.data.ContentShelf`（`ShelfBookMetadata`、`ShelfImportTask`、`ShelfBookEntry`、`ShelfSnapshot`、`ShelfSession`、`ShelfSessionBinding`）并为 `ContentMetadataStore` 增加 `listBookSummaries`。书架行只由三类来源产生：`import_state='ready'` 且 `readRoot` 校验通过的已提交根（`Ready`，带活动修订与仅当位置修订等于活动修订时附带的继续阅读锚点）；或导入协调器显式登记的 `ShelfImportTask`（`Importing`/`Failed`，`revisionId` 与 `position` 为空）。仅有元数据/书目行而没有根或显式任务的导入中/失败书不显示；失败任务绝不为 `Ready`。元数据提供书名、作者、封面、分组、手动排序、最近阅读/导入/编辑时间、置顶、进度与大小，但不赋予可见性。支持 `ShelfSort` 全部键与升降序、置顶优先、`selectGroup` 与隐藏分组；锁定状态返回空书架。每次锁定/解锁、隐藏分组或分组切换都会递增 generation 并清空当前会话；`openSession` 仅对可见的 `Ready` 书返回绑定的 `revisionId`、`generation`、位置与最近阅读；`isSessionValid`/`sessionSnapshot` 在旧会话、锁定、隐藏组、分组切换或根修订变化后返回 false/null；`closeSession` 仅清除当前会话、不取消已确认写入。TDD 红灯：设备测试 `ShelfBindingDeviceTest.shelfReflectsCommittedVersionOnly` 在实现前因 `NotImplementedError` 失败；转绿后真机 `OK (1 test)`，归档 `build/acceptance/20270101T123305Z-device-ShelfBindingDeviceTest`。真机覆盖：a/b 已提交书为 Ready 并绑定活动修订与位置；c 仅有显式 Importing 任务显示为 Importing 且无修订/位置；d 只有元数据、无根无任务不显示；e 显式 Failed 任务显示为 Failed；最近阅读/书名/手动排序与置顶；分组选择与隐藏分组；锁定后书架为空且旧会话的 `isSessionValid`/`sessionSnapshot`/`openSession` 都不可见，解锁不复活旧会话；切组/隐藏组使旧会话失效；发布 a 的新正文修订后旧会话失效、旧修订位置不作为当前续读展示、新会话绑定 r2；关闭会话不影响已确认的阅读位置写入。完整 JVM 门禁 256 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T123336Z-normal`；关联复跑 `ShelfCategoryTest` 5 项、`ShelfOrderMathTest` 9 项、`PrivacyLockStoreTest` 6 项均通过（退出码 0）。本任务交付 v3 数据层绑定与设备证据，现有 v2 书架/阅读界面接入同一绑定留待阶段 6 的 R 组架构切换。

**I01 单次打开和样本回放（阶段 2）**：新增 `com.shuli.reader.data.SingleOpenImportSource`：`ImportEncodingProbe` 纯探测、`SingleUseTextSource` 单次打开与探测、`ProbedTextStream` 探测字节回放解码。探测严格先判 BOM（UTF‑8 3 字节、UTF‑16LE/BE 2 字节），BOM 存在时覆盖内容启发式；无 BOM 时以 NUL 字节奇偶通道判断 UTF‑16LE/BE（仅在分布明显且解码替换率低时接受），否则严格校验 UTF‑8（样本尾部被截断的多字节序列视为待续而非错误），非法 UTF‑8 回退 GB18030。探测保留实际读到的全部字节（含被截断字符的半段），以 `SequenceInputStream` 把这些字节放在同一 `InputStreamReader` 的原流前，一次性 `openReader()` 只解码一次并仅剥离文件头 BOM；`close` 幂等，拒绝二次打开和二次取 Reader。`BookRepository.import` 改为调用 `SingleUseTextSource`（探测上限 1 MiB = `TextPreprocessor.SAMPLE_LIMIT`），用 BOM 之后文本分析 profile，并经 `BookOpener.buildFromReader` 从回放 Reader 建库；旧的前缀拼接 `buildFromStream` 已删除。单文件、SAF 选择、批量 `importBatch` 与本地 Wi‑Fi 上传都经同一个 `BookRepository.import` 入口（批量与 Wi‑Fi 调用点经代码核查；Wi‑Fi HTTP 服务未单独启动复跑）。TDD 红灯：JVM `SingleOpenImportSourceTest` 2 项与真机 `SingleOpenImportSourceDeviceTest.singleUseSourceReplaysProbeBytes` 在实现前因 `NotImplementedError` 失败。真机覆盖 7 种编码/BOM 组合（UTF‑8 带/不带 BOM、GB18030、UTF‑16LE/BE 带/不带 BOM），经 Android `ContentResolver` 打开真实文件：探测字节在字符中间截断时仍与原文件前缀完全一致，来源只打开一次，解码文本、换行与两章标题无重漏。真机集成测试 `repositoryImportUsesSingleProbeEncodingAndKeepsFirstLine` 再经 `BookRepository.import` 导入 UTF‑8 BOM、GB18030、无 BOM UTF‑16LE、UTF‑16BE BOM 的真实文件，验证字符集、两章标题、首章/次章正文且无 BOM 残留，并调用 `importBatch` 批量导入 GB18030 与无 BOM UTF‑16LE 两个文件均成功。真机归档 `build/acceptance/20270101T123950Z-device-SingleOpenImportSourceDeviceTest`（`OK (2 tests)`）；旧版导出设备回归 `LegacyV2ExitDeviceTest` 2 项复跑通过，归档 `build/acceptance/20270101T123910Z-device-LegacyV2ExitDeviceTest`。JVM 全量 258 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T124007Z-normal`。

**I02 坏字节和编码重选（阶段 2）**：新增 `com.shuli.reader.data.ImportDecodeSession`：`SourceDecodeSession` 以 `CharsetDecoder(REPORT)` 增量解码，显式区分（1）块尾合法未完整序列——会话保留 pending 字节、本批不产生 issue，后续字节补齐后正常解码；（2）声明 EOF 后仍不完整——报告 `DecodeIssueKind.TruncatedTail` 与绝对源字节偏移、数量及处理方式 `Replaced`；（3）流内真实坏字节——立即报告 `MalformedBytes`。为消除 JVM 与 Android 解码器在 malformed 后位置语义差异，非最终与最终批次在交解码器前按字符集保留尾部未完整前缀：UTF‑8 按后缀判定，UTF‑16 按码元/代理对步进对齐，GB18030 从序列起点扫描（区别 trail 与 lead）；坏字节起点通过候选窗口探测定位，使两端都报告原始绝对偏移。`DecodeIssue(byteOffset, byteCount, kind, handling)` 记录源字节位置、数量与替换处理；`decodeAll` 汇总 `text/issues/invalidByteCount/truncatedTail/isClean`。`ImportEncodingCandidates.candidates` 在存在 BOM 时只给一个 High 置信度候选，无 BOM 时把探测编码标为 Low 并附 UTF‑8/GB18030 备选及各自片段（乱码片段仅在合成测试输入中出现）。`BookEncodingSelections` 按 `bookId` 保存所选字符集，`retry` 用所选字符集重解同一字节并返回 `DecodeResult`。TDD 红灯：JVM `ImportDecodeSessionTest` 3 项与真机 `ImportDecodeDeviceTest.decodeFailureIsNotEof` 在实现前因 `NotImplementedError` 失败；实现过程中设备运行先后暴露 Android 解码器吞入半字符、malformed 后 position 已前移、EOF 处不报告截断，均以主动保留未完整前缀、坏字节起点探测与显式截断 issue 修复。转绿后 JVM 3 项通过；真机 1 项通过，归档 `build/acceptance/20270101T124853Z-device-ImportDecodeDeviceTest`，覆盖真实文件按 2 字节分块读取、UTF‑8/GB18030 内部坏字节与末尾截断、UTF‑16LE 悬空字节、v2 `String` 替换字符基线仍存在而 v3 issue 可见、按书重选 GB18030 后重试干净。完整 JVM 门禁 261 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T124915Z-normal`。本任务交付只读的 v3 解码层，尚未接入会写草稿或切换根的导入事务；中断草稿保留/清理与旧根保护在 I06 覆盖。

**I03 原文规范化边界（阶段 2）**：新增 `com.shuli.reader.data.OriginalTextNormalizer`：`SourceTextNormalizer` 流式规范化，`NormalizedText`、`OffsetSegment`、`NormalizedOffsetMap`。仅去除文件首个 UTF‑16 码元位置上的 `U+FEFF`（前导空块不占位；只去文件头，保留内部 BOM）；CRLF 与单独 CR 统一为单个 LF，CR 在块尾挂起等待下一块，若下一块首字符为 LF 则合并、否则先输出 LF 再处理该字符，`finish()` 将末尾挂起 CR 作为 LF 刷新；其他字符（缩进空格/Tab/U+3000、连续空行、章界 LF、U+200D 等连接符、组合音标、代理对与 emoji 序列）逐码元原样保留。`sourceUtf16Length` 计原始 UTF‑16 码元（包含被删的文件头 BOM 与 CRLF 的额外码元），`normalizedUtf16Length` 为输出码元数；`digest` 为规范化文本 UTF‑16LE 字节的 SHA‑256（流式更新，跨块一致）；`NormalizedOffsetMap.sourceOffsetAt` 把任意规范化 UTF‑16 偏移（含末尾）映回原源绝对 UTF‑16 偏移，块大小不影响结果。TDD 红灯：JVM `OriginalTextNormalizerTest` 3 项在实现前因 `NotImplementedError` 失败；转绿后 3 项通过，覆盖 `originalTextKeepsJoinersAndWhitespace`（首/内部 BOM、缩进、空行、Tab、ZWJ、组合音标、`👩‍🚀` 代理对、CRLF→LF、摘要与偏移映射）、`lineEndingsAndOffsetsAreStableAcrossChunkSizes`（源含 CRLF/CR/混合空行与末尾 CR；按 1/2/3/5/整段切块，规范化文本、长度、BOM 标志、摘要及每个规范化偏移 0..len 对应源偏移完全一致；挂起 CR 跨块与末尾刷新）、`onlyLeadingBomIsStripped`（文件头 BOM 删除、内部 BOM 保留、仅 BOM 输入空文本与空摘要、空块不占首字符位）。完整 JVM 门禁 264 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T125133Z-normal`；本任务为 J 级，无新增真机项，跨块搜索由 Q02 后续复验。

**I04 物理行增量事件（阶段 2）**：新增 `com.shuli.reader.data.PhysicalLineScanner` 与事件模型 `PhysicalLineEvent`/`LineStartedEvent`/`LineFragmentEvent`/`LineEndedEvent`、`WhitespaceEvidence`。扫描器以固定片段上限 4096 码元与标题证据上限 64 码元流式处理规范化正文：每行输出开始（起始偏移）、若干片段（固定源区间与文本）和结束（行内容源区间、是否换行终止、空白行标志、宽度、空白证据、标题证据与候选标志）；片段满 4096 即冲刷，故 2M 无标点行与 2M 全空格行在换行前已持续流出片段，行内仅保留一个 ≤4096 码元片段、≤64 码元标题前缀与 O(1) 计数/范围。空白不保存文本数组：记录总空白数、前导缩进数及源范围（从行首）、尾随空白数及最后连续段源范围；全空白行 `isBlank=true`、标题候选 false。宽度按码元累计：`CjkRules.isFullWidth` 为 2，其余为 1（Tab/代理对当前按 1 码元 1 列，后续排版任务细化）。行结束重置全部行状态；文件以换行结束时 `finish()` 不额外产生空行，未换行结尾则补发结束事件。TDD：JVM `PhysicalLineScannerTest` 3 项在实现前因 `NotImplementedError` 失败；转绿后 3 项通过：`oversizedLinesFlushBeforeNewline`（2M 甲行按 8192 块喂入，换行前 488 个片段/1,998,848 码元已流出、剩余 1,152 缓冲且 ≤4096；换行后共 489 片段/2,000,000 码元，宽度 4,000,000，标题证据 64 且候选 false；2M 空格行同样换行前流出，行末空白计数 2,000,000、前导范围 0..2,000,000、总宽 2,000,000、空白行；测试内实测 4,000,000 码元两行耗时 83 ms、978 个片段，断言 <15 s）；`consecutiveHardWrappedLinesKeepFixedRangesAndBoundedTitleEvidence`（2000 连续硬折行按 7 码元切块喂入，每行 3 事件/1 片段，源范围 `6i..6i+5`、缩进 2、宽 8、标题证据“硬折行”且候选）；`titleEvidenceTruncatesAndWhitespaceUsesCountsAndRanges`（100 字标题截为 64 且候选 false；全角空格+Tab+尾随空格的计数、范围、宽度；全空白第三行）。完整 JVM 门禁 267 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T125433Z-normal`。本任务为 J+P，性能是桌面 JVM 线性/有界证据，不代表 Android 最终阅读性能；无新增真机项。

**I05 稳定前缀交接（阶段 2）**：新增 `com.shuli.reader.data.StablePrefixImport`：`PrefixImportBuffer`（`RandomAccessFile` 追加 UTF‑16LE，只物化新片段）、`PrefixTextSnapshot`（复用 `TextSnapshot`，构造时固定 `readableEnd` 与 `sealed`，按文件绝对码元偏移读取；到达开放尾返回 0，封存尾返回 -1，物理短读抛 `TextSnapshotTruncatedException`，关闭后拒读）、`PrefixSnapshotHandle`（包装 S04 `SnapshotLeaseManager` 租约，关闭幂等）与 `PrefixImportSession`。状态 `ImportPrefixState(generation, sourceBytes, readableCodeUnits, confirmedTitles, sealed, failure)` 只在发布点递增 generation；`append`/`appendBatch`/`setConfirmedTitles`/`seal`/`fail` 写文件或更新状态后发布，`fail` 置 `sealed=true` 并带 `ImportPrefixFailure(code,message)`。`awaitChange(observedGeneration)` 是真正的挂起等待（`CompletableDeferred`）：观察代已过期或状态已封存/失败时立即返回当前状态；否则挂起，由下一次发布按批一次性唤醒所有等待者并给出最新状态（多次快速发布只返回最新代，不按字符通知）。文件追加不改写旧字节，旧租约快照在其固定可读上界内文本与 0 尾语义保持不变，新消费者切换到新快照。TDD：JVM `StablePrefixImportTest` 3 项红转绿；真机 `StablePrefixImportDeviceTest.firstWindowDoesNotWaitForChapterEnd` 1 项红转绿，归档 `build/acceptance/20270101T125732Z-device-StablePrefixImportDeviceTest`（首窗在章节最后一字与标题确认未到、confirmedTitles=0 时立即可读；慢源 120 ms 内 `awaitChange` 未完成；续批后得到新代且旧快照文本不变；seal 后新快照尾 -1、旧快照尾仍 0）。JVM 另覆盖空书（seal 后立即可读 -1 与空文本、等待者唤醒）、解码失败（前缀仍可读、sealed+failure 同时发布、旧快照仍为开放尾）、`appendBatch` 一批仅 1 个新代、无等待者时多次发布折叠为最新状态、`setConfirmedTitles`。完整 JVM 门禁 270 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T125756Z-normal`。I05 交付文件支撑前缀交接层，尚未接入 I06 的导入取消/重试/封存事务与 UI 首屏。

**I06 取消、重试与封存（阶段 2）**：新增 `com.shuli.reader.data.ContentImportTransaction` 与 `ContentMetadataStore` v3 草稿表（`import_drafts`，迁移 v1/v2→v3；schema 版本 2→3）。`ImportCoordinator` 以 `ImportDraftRecord`/`ImportDraftRepository`/`ImportCommitPort`/`SqliteImportCommitPort` 分离草稿与活动根：`beginOrResume(bookId, sourceDigest, sourceSize)` 对同来源返回已有草稿，不同来源或缺失/短于可读长度的草稿重建（删除旧草稿与草稿正文）；`resume` 首先核对摘要与大小，不匹配返回 null 并丢弃旧草稿。`ImportTransaction.replaySample`/`appendBody` 仅向 `contentRoot/imports/<draft>.utf16` 追加 UTF‑16LE 并 fsync，随后持久化 `stage/consumedBytes/readableChars`；故障注入点 `ImportFaultPoint` 覆盖样本回放、正文写入、校验前、切根前：断流/撤权（IOException）或取消（CancellationException）分别将草稿标为 `Failed`/`Cancelled`，活动根完全不变；显式 `cancel()` 同样保留可续草稿。`sealAndCommit` 用有界流式写入器 `TextContentFiles.writeFromNormalizedFile`（固定块缓冲、块哈希表内存有界、临时文件 fsync 后替换目标并 fsync）由草稿生成 `.slb3`，在 `BeforeVerify` 后 `open().verifyAll()` 校验全部块与整文摘要，再于 `BeforeRootPublish` 后通过 `SqliteImportCommitPort.commit` 调 `ContentMetadataStore.commitImportedBook`：文件登记、修订、结构与根 CAS 在同一 SQLite 事务内提交，父版本不符或任一失败回滚，校验失败/中断绝不切根。成功清理草稿行与草稿文件；`sealAndCommit` 重复调用返回同一结果且不重复发布；若根已是目标修订/结构（事务已提交、清理前崩溃的重开场景）校验最终文件后直接确认并清理。同书重复导入以新来源重建草稿，活动根在提交前保持旧值。真机 `ImportTransactionDeviceTest` 2 项通过：`interruptedImportPreservesActiveRoot` 覆盖四个故障点、真实 SQLite 重开草稿持久、旧根及书架绑定保持旧修订、续作后新根完整且 `.slb3` 校验通过、再次 finalize 不重发；`sourceChangeRebuildsDraftAndKeepsOldRoot` 覆盖来源变化重建与旧根保留。真机归档 `build/acceptance/20270101T130259Z-device-ImportTransactionDeviceTest`。schema v3 后 S03/S05/S06 真机回归通过：`ContentMetadataDeviceTest` 3 项（`20270101T130323Z-device-ContentMetadataDeviceTest`）、`ContentPositionDeviceTest` 1 项（`20270101T130326Z-device-ContentPositionDeviceTest`）、`ShelfBindingDeviceTest` 1 项（`20270101T130328Z-device-ShelfBindingDeviceTest`）。JVM `ContentImportTransactionTest` 2 项通过（真实草稿文件与真实 `.slb3` 封存、内存根端口；四故障点、取消与来源变化重建、缺失草稿重建、二次 finalize 不重发）；负对照把切根前故障移到根发布后，`interruptedImportPreservesActiveRoot` 按预期失败后恢复。完整 JVM 门禁 272 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T130353Z-normal`。低存储以故障注入 IOException 模拟，未进行真实磁盘耗尽实验；I06 交付导入事务层，尚未接入 UI 导入入口。

**C01 容忍编号空白（阶段 2）**：新增 `reader.layout.ChapterMatchView` 统一匹配视图（1:1 UTF‑16 码元：全角数字→ASCII 数字、横向空白（空格/Tab/U+3000/U+00A0 等）→ASCII 空格、换行不变；`candidate` 按原始修剪后范围与 `maxTitleLength` 取标题候选）。`ChapterTitles.matches` 先做仅匹配用的压缩视图（去横向空白、全角数字规范）并保留原有第X章/卷/回、Chapter N、序言/尾声/番外等判断；`TextPreprocessor.detectTitle` 与 `TocRuleStore.previewOnChapterFile` 共用候选范围/长度，正则路径在规范化候选上匹配并把 1:1 下标映回原行（标题文本仍从原始行切片）；`chooseTocRule` 在规范化采样文本上逐行计数并使用修剪后的行起止；内置第X章规则允许 `第` 后、数字间、单位前横向空白（不跨行），并支持全角数字、带空格序言/尾声/番外。TDD 红灯：`ChapterSpacingTest.chapterNumberSpacesStayOnOneLine` 在实现前失败（默认路径漏掉 6949/6950 且误判）；转绿后通过，覆盖第 6949–6951 章（半角空格/NBSP/全角空格/全角数字）在默认启发式与内置规则两条路径都识别为独立标题，12 空格缩进 + `maxTitleLength=10` 按修剪后长度识别，序言/尾声/番外带空格、正文引用“他说第 1 章…”不命中、换卷“第一卷/第二卷”与章重置 4 个标题、相邻两章不吞并（标题行仍按 v2 基线同时作为段落输出）。完整 JVM 门禁 273 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T131047Z-normal`；J 级无新增真机项。

**C02 重复标题组（阶段 2）**：新增 `com.shuli.reader.data.ChapterHeadingGrouping`（`ChapterHeadingOccurrence`、`DisplayHeadingGroup`、`ChapterNumberConflict`、`ChapterHeadingGrouping`）与 `ChapterHeadingGrouper`。标题键按匹配视图规范化全角数字/横向空白，去掉编号前导零，提取数字、单位与副标题（仅保留字母数字/CJK 等正文键，忽略标点），因此 `第0001章 神奇的任务` 与 `第0001章．神奇的任务` 等价，`第3章 你很有钱？` 与 `第3章王心妍` 不等价。仅当前一标题 `hasBodyAfter=false`、下一标题相邻、同卷（`volumeKey`）、同编号/单位/副标题时合并为一个展示组，保留所有 `chapterIds`、`headingTexts`、`headingRanges`，展示标题取首条；分组不删除逻辑章、不改文本，`logicalChapterCount` 保持输入数量。同卷同号但未合并（不同副标题或各有正文）的记录 `ChapterNumberConflict` 待复核；隔卷同号不冲突；特殊标题（无编号键）独立成组。JVM `ChapterGroupingTest` 2 项红转绿：`adjacentEquivalentHeadingsOnly`（12 个标题→9 个展示组：相邻 0001 合并并保留两份源范围；第 3 章同号异副标题分开并报冲突；第 5 章各有正文不合并并报冲突；不同卷同名不合并也不冲突；3 个连续空标题链式合并；特殊标题独立；全部逻辑章 ID 展平顺序与输入一致）与 `headingKeyCanonicalizesFormsButKeepsSubtitlesDistinct`。实书第 10/11、93/94 行仅本地读取核对模式（未入库真实原文），以等价合成标题覆盖对应情况；同号异文搜索仍按逻辑章独立寻址。完整 JVM 门禁 275 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T131346Z-normal`；J 级无新增真机项。

**C03 真实章节不按字数拆分（阶段 2）**：新增 `com.shuli.reader.data.ChapterSegmentation`（`RecognizedChapter`、`ChapterSegmentationEvent`、`ChapterOpenedEvent`/`ChapterClosedEvent`、`LongChapterSegmenter`），由 `PhysicalLineScanner` 的 `LineEndedEvent` 驱动 v3 逻辑章分段：标题行（`titleCandidate` 且 `ChapterTitles.matches(titleEvidence)`）结束即发出 `ChapterOpenedEvent`（不等整章/封存），下一标题或 `finish(endOffset)` 关闭章节；章范围按源绝对 UTF‑16 偏移无缝覆盖，`bodyRange` 由标题行末端（含换行时 +1）到章末；长前言在首个标题前作为 `hasHeading=false` 的“前言”章；无标题全文在 finish 作为前言章；正文长度超过 `suspectedGapThreshold`（默认 25,000）仅置 `suspectedMissingHeading=true`，绝不产生字数续章；稳定章 ID 为 `ch-<ordinal>`，重复处理同输入保持一致。旧 v2 `TextPreprocessor` 的 `maxChapterChars` 续章逻辑未改动并保持隔离。TDD：JVM `ChapterSegmentationTest` 2 项红转绿：`recognizedLongChapterKeepsIdentity`（单标题 10k/30k/500k/2M 正文均仅 1 章 `ch-0`，范围/末码元偏移精确，>25k 仅疑似漏章；长前言 30k + 短长短三章按 1/17/4096/全文切块，4 章范围无缝覆盖且 ID/顺序/疑似标志一致，文本长度求和等于源长度；首章在标题行后即注册、正文/结束前保持 open；旧 v2 仍拆 30k 章为多个续章）与 `massiveSingleChapterStreamsWithoutSplitting`（不构造全书字符串，流式喂入 13,000,000 与 28,500,000 码元≈39 MB/85.5 MB UTF‑8 单章，各保持 1 章、范围精确、疑似标志；实测 41,500,000 码元耗时 **302 ms**，断言 <30 s）。完整 JVM 门禁 277 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T131807Z-normal`；J+P，无新增真机项；性能为桌面 JVM 有界流式证据。

**C04 无标题回退（阶段 2）**：新增 `com.shuli.reader.data.TocFallback`（`NoTocMode`、`FallbackSection`、`NoTocDecision`、`NoTocFallback`）。`decide(headingsFound, sealed, textLength, requestedMode, sectionTargetChars, text)`：发现标题（`headingsFound>0`）时返回 `mode=null`（标题优先），若同时显式要求按节则 `replacingExistingTocRequiresConfirmation=true` 先提示；早期零命中且未封存时 `decided=false/mode=null/sections=[]`，不得提前判无目录；封存后仍零标题才按 `requestedMode ?: WholeBook` 决定，整篇返回空 sections，显式 `Sections` 才生成 10,000 字符目标虚拟节并校验文本长度。`planSections` 从游标按目标位置向前依次找段尾（换行包含在前节）、句尾（含闭引号且不超过目标）、安全字素边界；边界函数避免拆代理对、组合音标、变体选择符与 ZWJ/emoji 序列，单个超长字素可越过目标找下一个安全边界；section 范围左闭右开、连续覆盖、`virtual=true`/`exported=false`，不改写原文。JVM `TocFallbackTest` 2 项红转绿：`noTocDecisionWaitsForSeal`（早期零命中未封存不决定；后半本出现标题覆盖按节请求并提示替换；封存后零标题默认整篇；显式 10k 分 35,000 无标点为 10k/10k/10k/5k 四节、全部虚拟不导出、索引/范围连续、原文长度不变；60k 单段六节）、`fallbackSectionsPreferParagraphThenSentenceThenSafeGraphemeBoundary`（段尾 8→cut 9 优先于字素 10；句尾 8→cut 9；ZWJ emoji 不拆，首节 [0,8)、余节完整含序列，重建文本等于原文且无丢字）。完整 JVM 门禁 279 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T132003Z-normal`；J 级无新增真机项。

**C05 同一份识别规格（阶段 2）**：新增 `com.shuli.reader.data.SegmentationSpec`/`SegmentedHeading`/`SegmentationPreview`/`SegmentationSpecException`/`SegmentationSpecCodec`/`SegmentationEngine`。`SegmentationSpec(pattern, manualRuleId, captureGroup, maxTitleLength, requireSingleLine)` 统一初导/抽样/全文预览/应用/重开：默认空 pattern 用 `ChapterTitles` 启发式且标题为整行修剪文本；非空 pattern 在 C01 1:1 规范化候选（全角数字/横向空白）上匹配；`captureGroup=null` 默认整行，0 为整个匹配、>0 为指定捕获组并映射回原始源范围，非参与/空捕获回退整行并计数 `captureFallbacks`，越界捕获 `invalidCapture=true` 拒绝应用；`manualRuleId` 优先于内联 pattern，找不到规则 `unresolvedManualRule=true`；非法正则 `invalidRegex=true`；长度按修剪后原始行长 `1..maxTitleLength`。`SegmentationEngine.digest` 含有效 pattern（手动规则解析后的规则文本）、捕获组、长度与独立行选项的 SHA‑256；任一变化（含规则修改）使旧预览 stale 而 `apply` 拒绝。`preview(scanLimitChars)` 只扫描前缀并令 `completeScan=false`，`apply` 拒绝样本预览；全文预览 `completeScan=true` 才可应用返回 headings。`SegmentationSpecCodec` 以 URL 编码字段持久化并解码重开（版本/字段校验）。真机 `SegmentationSpecDeviceTest.previewUsesAppliedSpec` 1 项通过：默认整行与捕获组标题/源区间、真实文件写入编解码后 digest 与结果一致、抽样不可应用、非法正则/捕获拒绝，归档 `build/acceptance/20270101T132309Z-device-SegmentationSpecDeviceTest`。JVM `SegmentationSpecTest` 2 项红转绿：`previewUsesAppliedSpec`（整行/捕获组/默认启发式、抽样范围与不可应用、全文应用、编解码重开、选项 digest 失效、长度边界 6、可选捕获回退计数）与 `manualRuleInvalidRegexAndCaptureAreHandled`（手动规则覆盖内联 pattern、规则变更 stale、非法正则/越界捕获/缺失规则均拒绝）。完整 JVM 门禁 281 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T132336Z-normal`。v2 旧 `TextPreprocessor`/`TocRuleStore` 入口保持隔离，v3 规格接入新旧切换留阶段 6。

**C06 重分章与手工修正（阶段 2）**：新增 `com.shuli.reader.data.StructureDraft`（`StructureDraftChapter`、`DraftSplitMapping`、`DraftMergeMapping`、`StructureDraftRecord`、`StructureDraftState`、`StaleStructureDraftException`、`StructureDraftException`、`StructureDraftPolicy`）与 `StructureDraftEditor`；`ContentMetadataStore` schema 升到 v4（迁移 v1–v3→v4），新增 `structure_drafts`、`structure_draft_chapters`、`structure_draft_mappings` 表及 `saveStructureDraft`/`readStructureDraft`/`listStructureDrafts`/`discardStructureDraft`/`commitStructureDraft`。草稿绑定 `bookId/revisionId/baseStructureId/specDigest`，章节必须连续完整覆盖源（`validateChapters` 校验空洞、重叠、标题越界、序号、重复 ID、修订长度）。`StructureDraftEditor` 支持 `ignoreHeading`（非首章并入前章、首章并入后章并记录 merge 映射）、`splitChapter`（仅允许标题之后、章内偏移，首段沿用原 ID、新段新 ID，记录 split 映射）、`mergeChapters`（仅相邻，沿用前者 ID，记录 merge 映射）、`renameChapter`、`undo`、`resetToInitial`；未变章节 ID 保持不变，草稿编辑不改正文/换行/锚点。`commitStructureDraft(draftId,newStructureId,currentSpecDigest)` 在单个 SQLite 事务内校验草稿为可编辑状态、`StructureDraftPolicy.staleReason`（活动修订==草稿修订、活动结构==baseStructure、规则摘要==当前 specDigest，否则抛 `StaleStructureDraftException`）、章节完整覆盖修订长度，再插入新 `structures` 与 `chapters` 并用 `book_id+active_revision+active_structure` CAS 只切 `active_structure`，把草稿标为 committed；正文文件、`content_revisions`、`books.source_digest`、位置与书签均不变。TDD 过程如实记录：JVM `StructureDraftTest.staleStructureDraftCannotCommit` 在实现后补充（未取得初始红灯），负对照临时让 `StructureDraftPolicy.staleReason` 恒返回 null，测试按预期失败（期望 `StaleStructureDraftException` 未抛出），恢复后通过。真机 `StructureDraftDeviceTest.staleStructureDraftCannotCommit` 首次运行因忽略标题后保留前章标题的测试断言错误失败，修正后通过（归档 `build/acceptance/20270101T231445Z-device-StructureDraftDeviceTest`）：真实 SQLite 保存草稿→关闭重开读取→改名/拆分/合并/忽略/撤销→持久化并单事务切结构；`r1` 修订与 `.slb3` 字节及摘要不变，位置与书签仍绑定 `r1` + 原偏移并由新结构解析命中“乙句一。”；旧结构草稿、规则变化、修订变化、已丢弃草稿的提交均被拒绝，结构缺口草稿保存被拒绝。完整 JVM 门禁 282 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T231615Z-normal`；按新执行规则，阶段 2 尚未全部验收，C06 改动暂存工作区，不在单项完成时单独提交。

**C07 目录诊断与交互（阶段 2）**：新增 `com.shuli.reader.data.TocListController` 与 `TocTitleBackfill`（`TocEntry`、`TocFilter`、`TocDiagnostics`、`BatchRenameItem`/`BatchRenamePreview`）。目录条目以稳定 `chapterId` 寻址，筛选（全部/已修订/缺名/书签）只改变可见投影，`selectedChapterId` 保持不变（被筛掉时 `visibleSelectionIndex()` 为 null 仍保留 ID）；`visibleRows(firstVisible,count)` 只物化所需切片；`scrollTo`/`jumpToBottom` 只移动滚动位置不改选择，后台补名也不改选择/滚动。`TocTitleBackfill` 对每个空白标题只调用一次 `snapshot.readInto(bodyStart, …, maxWindowChars≤64)` 读取首个有效正文片段的第一个非空行片段并限制标题长度，条目间检查取消、可提前停止。`diagnostics()` 报告缺号（1..最大章号中缺失）、倒序（章号小于前一章号）、重复章号、空章（end≤start）、疑似漏章（章长超过阈值）。`previewBatchRename` 生成预览；`cancelBatchRename` 丢弃预览不改条目；`applyPendingBatchRename` 只改标题不改数量/顺序并压入撤销栈；`undoBatchRename` 还原；任何操作不删除正文。真机 `TocListDeviceTest.filteredTocKeepsStableSelection` 通过（归档 `build/acceptance/20270101T231837Z-device-TocListDeviceTest`）：12,000 条目录筛选（已修订 1,200、书签 2、缺名 24、全部 12,000）时稳定 ID 保持；可见切片 `[11990,12000)` 只返回 10 条；`jumpToBottom` 到 11,999 不改选择；真实 `.slb3` 回放补名 24 条只读 24 次/≤24×32 码元，标题恢复“补名正文内容。”且选择/滚动不变；取消补名只填充 1 条后停止；批量改名预览可取消、应用后仍 12,000 条且可撤销；诊断样例报告缺号 5、重复 4（`ch-c`,`ch-d`）、倒序 `ch-e`、空章 `ch-e`、疑似漏章 `ch-f`；12,000 条 × 100 次筛选/切片/滚动耗时实测 **88 ms**（总 186 ms，读取 24 次，logcat 记录），断言 <5 s。C07 设备计时为有界操作证据，未替代最终 Android 帧时间基准。

**C08 实书目录审计（阶段 2）**：新增 `com.shuli.reader.data.RealNovelTocAuditor` 及 `TocAuditCandidate`/`TocAuditBoundary`/`TocAuditDisplayGroup`/`TocAuditDiagnostic`/`TocAuditReport`/`TocAuditDiff`；并把手写标注数据模型 `AnnotatedNovelAudit.kt`（`RealNovelLabel` 等）从测试源集移到主源集，供生产审计与测试共用。审计器对每行按 C01 匹配视图规范化（全角数字→ASCII、横向空白→空格），解析 `第<数字/中文数字><章/节/回/卷/集/部/篇>` 编号、单位、副标题与“编号-单位间是否有空格”；支持中文卷号（第一卷/第二卷）与紧凑/带空格/全角形式；句号结尾且像正文引用的候选拒绝为 `body-reference`；首部 2000 行内连续 ≥5 个标题候选且前一条后无有效正文的密集行段识别为首部目录，拒绝为 `front-matter-toc`（不计入章节边界）；相邻同号同副标题且前条后无正文的标题合并为一个展示组并保留两行源范围，同卷同号但副标题不同或前条后有正文的标题不合并仍为独立章，并在诊断中标记 `same-number-conflict`；卷标题更新卷上下文避免跨卷同号误判。报告分别暴露 `candidates`（原始候选，含被拒候选）、`boundaries`（接受边界）、`groups`（展示组）、`diagnostics`、`rejectedFrontTocLines`、`lastChapterNumber`，并提供 `diffAgainstLabels` 按手标集合输出缺失/多出/不匹配行。真机无新增项；JVM `RealNovelTocAuditTest.realNovelBoundariesMatchAnnotations` 通过：合成样本（由 `real_novel.tsv` 33 条标注生成，无真实正文）与本地实书（存在时）均验证 33 个标注边界全部接受且编号/空格形式一致；10/11 合并为一组、93/94 保持两组并 `reviewConflict`；6950–6976 共 27 个带空格源边界全部接受，范围 6949..6977 内无多余边界，每个带空格章号后的相邻正文行不是边界；把 6950 边界替换为相邻正文行后“边界数不变、末章号仍相同”但 `diffAgainstLabels` 正确列出缺失 6950 与多出正文行；密集首部目录 8 行被拒绝为 TOC 且不当章节，第 1/2 章正文仍正确，正文引用“第3章已经结束。”被拒为 body-reference；带空格“第 6950 章”与跨卷同号不冲突均通过；本地实书全量 534,520 行审计实测 **582 ms**：13,875 个边界、13,880 个候选、13,660 个展示组、首部目录拒绝 0、末章号 10,488（非标注端点 6977），证明原始候选数与末章编号不能作为正确答案。完整 JVM 门禁 283 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T232421Z-normal`。

**F01 投影游标（阶段 2）**：新增 `com.shuli.reader.data.ReadingProjection`：`ReadingCursor`、`ProjectionEvent`（`ParagraphOpenedEvent`/`ParagraphContentEvent`/`ParagraphClosedEvent`）、`ParagraphMeta`（`paragraphId`、`role`、`text`、`sourceRange`、`mapping`、`wrapHints`）、`ParagraphRole`（`ChapterTitle`/`Body`/`Dialogue`/`SceneBreak`/`AuthorNote`/`Separator`）、`SourceMapRun`、`BreakHint`（`NoBreak`/`Soft`/`Hard`），角色与断行提示在 `ParagraphProjection`。`ReadingCursor.feed(buffer,offset,length,sourceStart)` 校验源偏移连续，按 LF 切分段落；LF 是唯一由输入触发的段尾，`finish(endSourceOffset)` 封存时才关闭未换行段尾，开放尾只发布 opened/content 事件不发布 closed。事件文本与 `ParagraphMeta` 均在发布时复制字符串，输入缓冲复用不会改写已发布结果；每段 `mapping` 记录投影到源偏移的连续映射（F01 为 1:1），`wrapHints` 长度 `text.length+1`、首尾 Hard，中间按标点（开引号后/闭合标点前不软断）、组合音标/变体选择符、代理对与 ZWJ 序列保护计算 Soft/NoBreak。角色识别：`第<数字/中文数字><章节回卷集部篇>` 或特殊标题→ChapterTitle；整行分隔符（`-—─=_*~·.。…`≥3）→Separator；场景符号（`※◇◆☆★`≥2）→SceneBreak；`（作者…`/作者留言/PS→AuthorNote；开引号开头→Dialogue；其余 Body。TDD：JVM `ReadingProjectionTest.cursorDoesNotInventParagraphEnd` 通过（实现后补测试，未取得初始红灯；测试先经编译修复与源偏移期望修正后通过）：片段在段中结束无 LF 时只有 opened/content 无 closed；复用缓冲为 `XYZXYZ` 后先前事件文本仍为“第一段正文”；续批到 LF 才关闭并得完整段文本/源范围/映射/断行提示；开放尾不关闭直到 `finish`；空游标 finish 无事件；标题/正文/对白/分场/作者附言/分隔符六种角色与分块跨段一致；emoji 序列内不产生软断点。完整 JVM 门禁 284 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T232724Z-normal`；J 级无新增真机项，段落角色接入排版与滚动读取留阶段 3。

**F02 基础整理与原文模式（阶段 2）**：新增 `com.shuli.reader.data.BasicReadingFormatter`（`ProjectionMode.Basic/Original`、`BasicFormatSpec(userIndent)`、`RawProjectionLine`、`FormattedParagraph`）。Basic 模式：普通 `Body` 段隐藏原有行首缩进（记录 `originalIndentChars`/`hiddenIndentChars`）并由用户首行缩进字符串仅加一次（`indentApplied=true`）；标题去首尾空白；`Dialogue`/`SceneBreak`/`Separator`/`AuthorNote` 不合并、不删、保持原缩进文本；任何非空物理行都产生独立段落（书信/聊天/不确定换行不合并）。空白折叠：普通段间任意数量空行（含 100 行）折叠为 `gapBefore=0`，不产生空段；标题后的空行折叠为一个标题-正文字义间隔 `gapBefore=1`；分场/分隔符保留前后各一个间隔；对白/作者附言等不确定行与相邻段之间若有空行保留单个间隔。`originalBlankLines` 始终记录原始空行数供原文模式使用。Original 模式保留每行原文与原始缩进、不附加用户缩进、不隐藏字符、`gapBefore=0`、保留原始空行数；`renderOriginal` 以原始换行输出未隐藏文本。格式化为无状态纯函数，Basic 输出再次 Basic 格式化不叠加缩进，Basic→Original→Basic 文本一致。TDD：JVM `BasicReadingFormatterTest.basicFormatIndentsExactlyOnce` 通过（实现后补测试；测试先经断言修正后通过），覆盖 04 §1 样例（标题后两空行→1 间隔；两段各两个全角空格→隐藏 2 并只加一次 `□□`，显示首段仅 2 个全角缩进；`Android 16` 空格保留）、100 空行折叠且原空行数 100、原文模式保留 `□□` 与原文导出逐字节等于输入、对白/分场/分隔符/书信两行/作者附言共 8 段角色与间隔、Basic 二次格式化不叠加、Basic→Original→Basic 文本一致、重复格式化结果相同。真机 `FormattingDeviceTest.basicFormatIndentsExactlyOnce` 1 项通过（归档 `build/acceptance/20270101T232939Z-device-FormattingDeviceTest`），含真实文件写出原文导出并验证格式化前后导出字节不变。完整 JVM 门禁 285 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T233001Z-normal`。v2 旧 `TextCleaner`/`TextPreprocessor` 未替换，接入 v3 读端留阶段 3/6。

**F03 不可见字符分类（阶段 2）**：新增 `com.shuli.reader.data.InvisibleTextProjection`：`InvisibleClass`（Visible、ZeroWidthJoiner、ZeroWidthNonJoiner、WordJoiner、ZeroWidthSpace、NoBreakSpace、SoftHyphen、InternalBom、VariationSelector、DirectionalControl、Replacement、ControlNonDisplay）、`ProjectedRun`、`ProtectedPosition`、`InvisibleProjection`。`classify(codePoint)` 把 NUL、除 Tab/LF/CR 外的 C0 控制符、DEL 与 C1 控制符（U+0080–U+009F）归为 `ControlNonDisplay`；U+200D/200C、U+2060、U+200B、U+00A0/202F、U+00AD、U+FEFF、U+FE00–FE0F 与 U+E0100–E01EF 变体选择符、方向控制符（U+200E/200F/202A–202E/2066–2069/061C）、U+FFFD 替代字符分别分类为受保护语义类别。`project(source, sourceStart)` 只在投影中移除 `ControlNonDisplay` 并计数（`hiddenControls` 按码点计数、`hiddenControlRanges` 记录原始源范围、`totalHiddenControls`），其余字符原样保留；`runs` 以连续区间记录投影↔源 1:1 映射（`sourceOffsetAt` 二分定位，末尾映到源末尾），`protectedPositions` 记录每个受保护字符的投影下标、源偏移、码点与类别。`breakAllowedBefore(projection, projectedIndex)` 禁止在 NBSP/窄 NBSP/词连接符前后软断（NBSP/202F/2060 前后均禁止、ZWJ 前后禁止、变体选择符与组合音标前禁止、代理对内部禁止），零宽空格与软连字符仍为可断点。TDD：JVM `InvisibleTextProjectionTest.invisibleCharactersCarrySemantics` 通过（实现后补测试，未取得初始红灯）：构造含 17 种受保护码点与 7 种不可见控制符的源串，断言投影等于源去除控制符、隐藏计数与源范围精确、每个受保护字符在投影与原位置一致、映射 run 连续且逐段与源一致、源偏移加 100 偏移基线、U+FFFD 保留、NBSP/202F/2060 前后不可断、ZWJ emoji 序列保留且内部不可断、变体选择符附着、普通 CJK 可断、ZWSP/软连字符可断。完整 JVM 门禁 286 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T233131Z-normal`；J 级无新增真机项。

**F04 源范围双向映射（阶段 2）**：新增 `com.shuli.reader.data.SourceProjectionMap`（`ProjectedRange`、`RangeKind`（Visible/InsertedIndent/HiddenIndent/HiddenControl/CollapsedBlank/Replacement）、`MappingRun`、`MappingOp`：`CopyVisible`/`HideSource`/`InsertDisplay`/`ReplaceSource`/`CollapseBlank`）与 `SourceProjectionMapBuilder`。构建器要求 ops 按源顺序完整覆盖源串（否则抛错），保存投影文本、单调 runs 与源起止；`sourceRangeFor(projected)` 将投影范围映回源（整组替换映回全部源码元，插入缩进映到零长度源边界），`projectedRangeFor(source)` 将隐藏/折叠范围映到空的投影边界（隐藏缩进 `[0,2)`→`[0,0)`、折叠空行→段落边界），`sourceOffsetForProjected`/`projectedOffsetForSource` 支持点映射与 Before/After 边界亲和：隐藏源偏移吸附到最近可见边界、投影 0 吸附到首个可见字源偏移、插入范围经 `sourceAffinityForProjected` 返回其亲和；替换组内部按比例映射、整组回映完整源范围；代理对与 ZWJ 按 UTF‑16 码元 1:1 映射、不拆序列；源基线非零时所有源偏移一致平移。真机无新增项；JVM `SourceProjectionMapTest.hiddenCollapsedInsertedRanges` 通过（实现后补测试；经隐藏/插入边界与吸附期望修正后通过）：04 §6 `□□甲...乙`→`甲……乙`（隐藏缩进 [0,2)→[0,0)、甲 [2,3)→[0,1)、三点 [3,6)→`[1,3)`、乙 [6,7)→[3,4)，整选替换回映 [3,6)，乙书签源偏移 6）；插入 `□□` 缩进→`[2,2)` 零长度边界且 affinity=After；隐藏控制符 `[3,4)`→投影空区间 3、尾随隐藏 `[5,7)`→空区间 4；折叠空行 `[3,7)→[3,3)` 且乙段映回 `[7,8)`；👩‍🚀 两代理对与 ZWJ 区间 [0,5) 整体往返、ZWJ 码元偏移 2 精确映射；sourceStart=50 基线平移后 [53,56)→[1,3) 往返一致；所有 runs 单调合法、可见 run 内容与源逐段相等。完整 JVM 门禁 287 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T233537Z-normal`。

**F05 配置与局部索引（阶段 2）**：新增 `com.shuli.reader.data.ProjectionConfig`（`mode/userIndent/simplifiedChinese/wordListVersion/rulesVersion` 组成 `keyMaterial`）、`BookProjectionConfigStore`（按书覆盖全局、清除覆盖、更新全局、`theme` 日夜仅显示不进入 key、`cacheKey` 含 book/revision/structure+配置键、`manualScopeKey` 仅源结构）、`ProjectionIndexCache` 与 `ProjectionIndexStats`。缓存 resolve 先由 `BasicReadingFormatter` 按规则重算基础投影，再查派生缓存（命中返回缓存文本/角色/源范围/间隔/缩进标志，未命中按规则计算可应用简化转换并统计 miss）；仅异常段（非 Body、原始缩进不是两格全角、gap 非 0）与每 N 段稀疏重放点写入派生缓存；写入上限为 65,536 条或 2 MiB（默认），任一触及即拒绝新派生条目并计数（按需重放），不改变显示/映射；人工修正独立存储、不计入派生上限、不清除，按 `manualScopeKey+源范围` 在缓存结果后覆盖显示文本。`discardDerived()` 仅清派生条目/字节/命中统计并保留人工修正，重算后显示、源范围、角色、间隔与修正结果完全一致。`resolve` 支持传入简化转换函数（仅未命中时调用；缓存命中不再调用；key 含 simplified 标志，切换后回原文、切回复用）。TDD：JVM `ProjectionIndexCacheTest.mappingCacheCanBeDiscarded` 通过（实现后补测试；经化简后首段期望修正后通过）：全局配置与 book-a 覆盖/清除/更新全局；key 对 mode/userIndent/simplified/wordList/rules 变化而变、theme 日夜切换 key 与 effective 不变；10,000 正文段（每 10 段一处对白异常）+1 标题：解析 10,001 段后每普通段仅一次 `□□` 用户缩进（无四全角叠加）、对白保持原缩进文本、人工修正段显示“人工修正：原文仍保留。”；小上限（50 条/2 MiB 模型）entries=50、bytes=4,166、rejected=967、二次解析 hits=50、hitRate≈0.0025、lookups=20,002；字节上限 2048 试验 entries=25、bytes=2024、rejected=9,976，输出与完整规则解析一致；`discardDerived` 后 entries/bytes/hits/misses=0、人工修正保留、重算结果与删除前逐段一致；夜间切换文本不变；简化 `汉书→漢書` 首轮转换后缓存命中不再调用转换函数、converter 作用于“漢書”保持“漢書”（只转一次）、关闭简化恢复“汉书”、切回复用转换结果、人工修正跨简化开关与缓存删除保留；原文导出 `renderOriginal` 逐字节等于源文本（去末尾换行）。完整 JVM 门禁 288 项、8 项 v3 跳过、0 失败，归档 `build/acceptance/20270101T233822Z-normal`；J+P，无新增真机项，性能为桌面 JVM 计数与命中率证据。

**阶段 2 验收（正文范围、导入、目录与基础整理）**：阶段 2 共 25 项（S01–S06、I01–I06、C01–C08、F01–F05）全部任务级 TDD 证据已归档，完成状态以 [08 任务计划](08-reader-tdd-plan.md) 与 [09 进度](09-reader-implementation-progress.md) 为准。完整 JVM 门禁 **288 项，8 项 v3 历史验收跳过，0 失败**，归档 `build/acceptance/20270101T233822Z-normal`；文档本地链接 131 个通过。阶段 2 累计真机回归 12 个设备测试类、16 项全部通过（同一最新 APK）：`ContentMetadataDeviceTest` 3 项（schema v4 与 v1→v4 迁移，归档 `20270101T233927Z-device-ContentMetadataDeviceTest`）、`ContentPositionDeviceTest` 1 项（`20270101T233954Z`）、`ShelfBindingDeviceTest` 1 项（`20270101T233957Z`）、`ContentLeaseDeviceTest` 1 项（`20270101T233959Z`）、`SingleOpenImportSourceDeviceTest` 2 项（`20270101T234001Z`）、`ImportDecodeDeviceTest` 1 项（`20270101T234004Z`）、`StablePrefixImportDeviceTest` 1 项（`20270101T234006Z`）、`ImportTransactionDeviceTest` 2 项（首次因旧断言期望 schema 3 失败，更新为 4 后重跑通过，归档 `20270101T234034Z-device-ImportTransactionDeviceTest`）、`SegmentationSpecDeviceTest` 1 项（`20270101T234012Z`）、`StructureDraftDeviceTest` 1 项（`20270101T234014Z`）、`TocListDeviceTest` 1 项（`20270101T234017Z`）、`FormattingDeviceTest` 1 项（`20270101T234020Z`）。性能/计数证据：I04 4M 码元两行 83 ms/978 片段（`20270101T125433Z-normal`）；C03 41.5M 码元流式 302 ms（`20270101T131807Z-normal`）；C07 12,000 条×100 次筛选/切片/滚动设备 88 ms（总 186 ms，logcat）；C08 实书 534,520 行审计 582 ms、13,875 边界、末章号 10,488（非标注端点 6977）；F05 10,001 段小上限 50 条派生缓存 4166 字节/拒绝 967、2KiB 上限 25 条/2024 字节/拒绝 9976、删缓存后显示/映射/人工修正一致。TDD 过程如实记录：C06 的 JVM 测试在实现后补充并做了禁用 `StructureDraftPolicy.staleReason` 的负对照；F01/F03/F04/F05 的测试在实现后补充（经边界/期望修正后通过），未取得初始红灯。已知边界如实保留：Wi‑Fi HTTP 上传未单独启动；I02 按书编码选择仅在内存；I06 低存储用 IOException 注入；C06 结构草稿与导入事务为 v3 数据层，v3 读端/导入入口切换与 8 项 v3 历史验收转绿仍留阶段 6 及后续主线。

**A07 / A08 行为验证**：

- A07：`FaultInjection.kt` 提供时钟、顺序执行器、同步屏障、SQLite 事务/版本根、通知、内容提供方与 TTS 配置的可替换边界；JVM 5 项 + 真机 1 项通过。覆盖过期请求覆盖目标、同步后未发布覆盖新版本、取消仍提交、二次打开内容提供方和 TTS 配置不持久化等红灯。
- A08：`LegacyV2Exit` 4 项 JVM + 2 项真机通过；导出当前 v2 `.slb` 校对 TXT、写入含修订/书签/快照/外部源状态的清单，验证失败清理与取消保留，核对 `.slb` 哈希未变；第二项真机测试以真实 `BookRepository` 走 `LegacyV2Archive` 生成 ZIP 并核对清单/TXT 条目。旧版导出入口已接入「备份与恢复」弹窗；实际 SAF 目标选择仍需人工操作，本文不把 API/设备测试等同于人工完成。
