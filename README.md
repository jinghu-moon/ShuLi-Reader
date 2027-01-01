# ShuLi Reader

[项目文档](docs/README.md) · [TDD 任务计划](docs/08-reader-tdd-plan.md) · [AGPL-3.0-only](LICENSE)

一个使用 **Kotlin + Miuix（小米 HyperOS 风格 Compose 组件库）** 的 Android 阅读器。

能力：**导入本地 TXT → 编码识别 / 章节切分 → 整屏分页阅读（左右滑动、仿真翻页）或上下滚动**，并带完整的阅读设置。

## 技术栈

| 项 | 版本 | 说明 |
|---|---|---|
| Kotlin | `2.5.0` | 由 AGP 9 内置 Kotlin 支持，无需额外应用 `org.jetbrains.kotlin.android` |
| Android Gradle Plugin | `9.5.3` | |
| Gradle | `9.9.3` | `gradle/wrapper` |
| JDK | `21` | 建议 Android Studio 自带 JBR 21 |
| compileSdk | `37.2` | Miuix 的 AAR 要求 `minCompileSdk=37` 且 `minCompileMinorSdk=2` |
| minSdk / targetSdk | `24` / `37` | |
| Compose 编译器插件 | `2.5.0` | `org.jetbrains.kotlin.plugin.compose` |
| UI 库 | Miuix `0.9.5-rc07` | `top.yukonga.miuix.kmp:miuix-ui-android` |
| 图标 | IconKit Tabler Outline `0.1.0` | `io.github.jinghu-moon:iconkit-tabler-outline` |

## 界面截图

| 首页 | 整屏分页 | 仿真翻页中 | 阅读设置 |
|---|---|---|---|
| ![](docs/screenshots/24-home-redesign.png) | ![](docs/screenshots/15-paged-page1.png) | ![](docs/screenshots/16-page-turn.png) | ![](docs/screenshots/05-reader-settings.png) |

| 书架（列表） | 羊皮纸底色 | 深色模式 | 上下滚动 |
|---|---|---|---|
| ![](docs/screenshots/21-shelf-list.png) | ![](docs/screenshots/07-reader-parchment.png) | ![](docs/screenshots/08-reader-dark.png) | ![](docs/screenshots/09-reader-vertical.png) |

更多：[06 翻页设置](docs/screenshots/06-reader-settings-paging.png)、[10 状态栏沉浸](docs/screenshots/10-reader-immersive.png)、[11 排版](docs/screenshots/11-reader-typography.png)、[12 目录](docs/screenshots/12-reader-toc.png)、[13 深色设置面板](docs/screenshots/13-reader-settings-dark.png)、[14 行距/边距](docs/screenshots/14-reader-spacing.png)、[17 第二页](docs/screenshots/17-paged-page2.png)、[18 真机启动](docs/screenshots/18-phone-launch.png)、[19 应用图标](docs/screenshots/19-app-icon.png)、[22 真机网格](docs/screenshots/22-phone-grid.png)。

## 目录结构

```
ShuLi-Reader/
├─ settings.gradle.kts            # 仓库配置（含阿里云镜像）
├─ build.gradle.kts
├─ gradle/libs.versions.toml      # 版本目录
├─ docs/
│  ├─ samples/                    # 测试用 TXT 样本
│  └─ screenshots/
└─ app/
   ├─ build.gradle.kts
   └─ src/
      ├─ main/kotlin/com/shuli/reader/
      │  ├─ MainActivity.kt
      │  ├─ data/
      │  │  ├─ Library.kt            # LocalBook / Chapter
      │  │  ├─ TxtParser.kt          # 编码识别 + 章节切分
      │  │  ├─ BookRepository.kt     # 导入 / 书库索引 / 进度读写
      │  │  ├─ ReaderSettings.kt     # 设置契约（默认值、区间、归一化）
      │  │  ├─ ReadingPreferences.kt # SharedPreferences + StateFlow
      │  │  └─ SampleData.kt
      │  └─ ui/
      │     ├─ Theme.kt              # MiuixTheme（深浅模式由设置驱动）
      │     ├─ SystemEffects.kt      # 状态栏明暗/沉浸、常亮、亮度
      │     ├─ App.kt                # 外壳：书架 / 笔记·我的二级页 / 阅读页路由 / 导入
      │     ├─ components/SegmentedControl.kt
      │     ├─ pages/                # ShelfPage / NotesPage / ProfilePage
      │     └─ reader/               # ReaderScreen / PagedReader / Pagination / 设置弹窗
      └─ main/kotlin/seeyuer/miuix/   # 从 miuix-design 移植的封面组件
         ├─ component/BookCoverTemplate.kt        # 实体书封面（Bloss 圆角 + 20 组色盘）
         └─ foundation/shape/SmoothRoundedCornerShape.kt + BlossShoulder.kt
      └─ test/kotlin/.../            # TxtParserTest / ReaderSettingsTest / PaginationTest
```

## 构建、安装与测试

```powershell
# 需要 JDK 21（Android Studio 自带 JBR 即可）
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"

.\gradlew.bat :app:assembleDebug        # 产物 app\build\outputs\apk\debug\app-debug.apk
.\gradlew.bat :app:testDebugUnitTest    # JVM 单元测试

adb install -r app\build\outputs\apk\debug\app-debug.apk
```

完整回归可运行 `python tools/check_reader.py`。脚本会临时生成并校验合成夹具。真实小说、生成的大型 TXT 和本机配置不随仓库分发，详见[基准测试素材](benchmark-fixtures/README.md)。

## 书架与封面

首页结构（对齐设计稿）：大标题「书里 + N 本 · 本地 TXT」+ 顶栏右侧 **搜索 / 笔记 / 设置** → **继续阅读卡**（封面、上次读到的章节、进度条与百分比、圆形继续按钮）→ **状态筛选**（全部 / 在读 / 未开始 / 已读完，带实时计数）→ **书架头**（排序下拉 + 网格/列表切换）→ 卡片网格 → 右下角悬浮「导入」。

### 「书架显示」弹窗（对齐 `code_artifact (4).html` 方案 A）

- **视图预设**：阅读模式 / 精校管理 / 大书库一键切换（网格 3 列 + 继续卡 / 列表标准 + 最近编辑 + 平铺 / 列表紧凑无封面 + 标签智能聚合 + 紧凑头部）；非预设时显示「· 自定义」。
- **视图与布局**：网格 / 列表；网格每行列数 2–5、纯封面模式；列表标准/紧凑密度、显示封面开关。
- **排序方式**：最近阅读 / 最近导入 / 最近编辑 / 书名 / 作者 / 阅读进度 / 文件大小 / 手动排序，对称 4×2 胶囊；标题右侧方向按钮切换新到旧/旧到新（A→Z/Z→A 等语义文案）；手动排序提示「长按拖动」。
- **分组与规则**：混合排序 / 分组置顶 / 平铺全部；聚合方式 手动 / 标签 / 作者 / 状态（智能虚拟分组，可点开查看成员）；隐藏分组管理子页；置顶优先。
- **界面与信息**：紧凑头部（收起大标题为「书里 + N 本」）、继续阅读卡片、书架分类栏开关；「管理书架分类」「书籍信息显示」二级子页。
- **分类管理**：系统内置分类（在读/未开始/已读完/有修订/有笔记/已置顶/待写回，带计数、仅可显隐不可删）；自定义分类支持手动选书或自动规则（全部满足/任一满足，状态/标签/体积/修订/笔记/待写回），可实时预览命中书数并增删改；隐藏空分类开关。
- **书籍信息显示子页**：列表副信息字段（作者/标签/章节数/文件大小/文件编码/最后阅读）、列表状态角标（阅读进度/修订/置顶/待写回）、网格封面角标（底边进度条/修订/置顶/待写回圆点）、封面下方辅助行（阅读进度/作者/章节数/标签/隐藏），按列表/网格分页签实时生效。
- **头部操作**：返回（子页）、预览（隐藏抽屉查看书架，右下角「返回书架显示」恢复）、重置（恢复 demo 默认显示配置）。
- **书籍信息编辑**：封面实时预览 + 8 组书脊底色 + 纯色纸感/细纹布面/雾光渐变/典藏线框 + 本地选图；书名智能净化；标签增删与常用标签建议；手动分类勾选与规则分类命中预览；阅读状态、置顶、200 字简介与只读技术信息；「管理分类」保存后直接进入分类管理子页。

导航：**已移除底部导航栏**。书架是唯一主页，笔记与「我的」作为二级页从顶栏右侧进入，二级页顶栏左侧是返回箭头。

- 搜索：点放大镜展开行内搜索框，按书名过滤
- 排序：最近阅读（`lastReadAt`）/ 最近导入 / 书名
- 卡片状态行：`百分比 + 圆点 + 状态`（在读=蓝、未开始=灰、已读完=绿）
- 网格与列表切换会持久化（`shelfViewMode`）
- `LocalBook` 新增 `lastReadAt`，由阅读进度写回时更新，用于「继续阅读」与「最近阅读」排序

封面（网格 3 列 / 列表左侧 48dp 缩略图）：

- **网格**：`BookCoverTemplate` 程序化绘制的实体书封面 —— Bloss 平滑圆角轮廓、书页切口叠层、书脊压痕、封底投影、右下角压印首字、书名自适应排版
- **列表**：横向卡片，左侧 48dp 缩略封面

**书名排版规则**（最多 3 行）：

| 字数 | 分行 |
|---|---|
| 1–4 | 单行 |
| 5–12 | 均衡拆 2 行（单行 ≤ 6 字，如 12 字 → 6 + 6） |
| 13+ | 截到 14 字 + 省略号，按 5 + 5 + 剩余 拆 3 行 |
| 含手动换行 | 尊重原分行，最多 3 行 |

字号从设计字号 53.8u 起算，按「最宽行不超 228u 且最后一行基线不越过 250u」等比收缩（下限 26u，收缩时留 4% 余量避免贴边截出省略号）；到下限仍放不下才在行尾省略。

封面底部自带**阅读进度条**（采用 `bloss_compose (2).kt` 的贴底通栏方案）：

- 位置：紧贴封面主体底边（`y = 394 - 6u`，高 6u），横跨整个封面宽度，由外层 Bloss `clipPath` 自然收边，底部两角被圆角裁切
- 两层结构：同色系 15% 半透明底轨 → 深调填充（每组色盘专属 `progressFill`，与底色对比度 ≈ 3.5:1–4.0:1）
- 边界：非零进度至少保留 12u 宽，越过左下 Bloss 圆角主转折区，避免 1%–3% 时切出尖角；100% 时透明度降到 75% 免抢眼
- 未读（`progress <= 0`）或非有限值时不绘制，保持纸面干净
- 绘制在质感层（漫反光 / 书脊 / 顶部亮边）之下，自然融入纸面光影；水印基线维持原 369.5u

封面配色来自模板自带的 20 组「雾 / 土」色盘（月白、燕麦、云灰、石灰、豆沙粉、胭脂灰、陶土、杏土、麦黄、茶绿、青苔、竹青、松灰、远山、雾青、雾蓝、靛灰、藕紫、烟紫、梅灰），按书名哈希稳定选取，同一本书每次进来颜色一致。

> 移植说明：`BookCoverTemplate.kt` 来自 `refer` 提供的模板文件（当前为 `bloss_compose (2).kt`，贴底通栏进度条）；`SmoothRoundedCornerShape` / `BlossShoulder` 取自 `SayIn/android/miuix-design`，包名保持 `seeyuer.miuix.*` 原样。

## 整屏分页

分页拆成两步，便于测试与复用：

1. **测量**：用 `TextMeasurer` 把段落按当前宽度（字号 / 边距 / 字体 / 缩进）拆成行，得到每行的字符区间。
2. **装箱**：`packPages()` 是纯函数，按行高、段间距、首页可用高度（要给章节标题让位）把行装进页；跨页的段落会被切成多个 fragment，渲染时仍用同一份文本，因此换行与测量完全一致。

- 章节切换 / 字号变化 / 窗口尺寸变化都会重新分页，并按「锚点段落」回到原来的位置（不会跳回章首）。
- 进度仍按「已读条目 / 全书条目」计算，与上下滚动模式共用同一套持久化。

### 大文件阅读优化

- **千章目录**：打开目录自动定位当前章；超过 30 章时右侧显示快速拖动条，点击/拖动可直达任意章节；缺名检测改为单次 `titlesSnapshot()` 快照后批量判断，不再逐章加锁。
- **超长单章兜底**：导入与重分章默认按 **25,000 字** 上限在段落/标点边界切出虚拟续章；无目录超长单段也会强制切片，且每个超长块独立成章，避免碎片段与单章无上限膨胀。
- **单章编辑页数缓存**：保存、还原或快捷纠错只重算被修改章节的页数，更新 `BookPageCounts` 前缀和并写回缓存；重分章、全书替换、净化、批量改名等跨章操作才回退全书重算。
- **搜索**：多字符查询使用 Boyer-Moore-Horspool 跳表匹配；支持「全书 / 当前章」切换，扫描时显示已扫描章节进度。
- **跨章预读**：分页阅读在倒数第 2 页起后台预读并预排下一章第 0 页，结果放入独立预热缓存，不会提前替换 `nextSlot` 或跳过本章最后一页。

39.2 MB《武炼巅峰》（6,019 章 / 1,877 万字）本机 JVM 基准：冷建库 261.36 ms、热打开 5.06 ms、单章重写 50.68 ms、全书页数重算 483.73 ms、单章重读与计数 0.059 ms、页数前缀和增量刷新 1.327 µs/次、全书稀有词搜索 49.07 ms、当前章搜索 0.81 ms、标题快照 0.13 ms（逐章加锁 0.48 ms）。

## 翻页方式

| 方式 | 行为 |
|---|---|
| 左右滑动 | 整屏分页，页面平移切换 |
| 仿真翻页 | 整屏分页，**柱面卷曲**：折痕左侧平铺、右侧卷曲带按 `sin` 分布镜像压缩，配折痕阴影与高光 |
| 上下滚动 | 整本书连续滚动（不分页） |

- 三种方式都支持手指拖动、点击左右 1/3、音量键翻页；自动翻页仅在上下滚动模式生效。
- 章节边界处翻页会直接切换章节。
- 柱面卷曲实现：页面渲染时录进 `GraphicsLayer` → 翻页开始时 `toImageBitmap()` → 按圆柱映射切成 48 条竖直带绘制（平铺段 + 卷曲带 + 阴影），不依赖裁剪或负缩放图层。

## 阅读设置

入口：阅读页右上角齿轮，或点击正文中间 1/3。底部 `OverlayBottomSheet`，分三组：

**排版**：字号 13–26sp、行距 1.2–2.4×、段间距 0–1.5em、左右边距 12–40dp、首行缩进、段落对齐（左/两端）、字体（无衬线/衬线）

**主题与显示**：深浅模式（跟随系统/浅/深）、阅读背景（默认/羊皮纸/护眼绿/纯黑，只作用于阅读页）、状态栏沉浸、阅读时屏幕常亮、亮度（跟随系统 / 0.1–1.0）

**翻页与操作**：翻页方式（左右滑动/仿真翻页/上下滚动）、音量键翻页、点击两侧翻页、自动翻页（仅上下滚动可用）

设置持久化：`ReadingPreferences`（`SharedPreferences` + `StateFlow<ReaderSettings>`），区间与默认值集中在 `ReaderSettings`，非法值由纯函数 `normalized()` 收敛（有单测）。

## TXT 导入

- **一体化底部抽屉**（参考方案 A）：首页的「+ 导入 / 添加书籍」直接打开底部抽屉，抽屉内依次完成「选择 TXT 文件 / 扫描文件夹 → 待导入队列勾选 → 批量导入」，不再有中间弹窗或独立导入页，也**不再提供「新建空白文本」**。
- **选择 TXT 文件**：`ActivityResultContracts.OpenMultipleDocuments()`（SAF），一次可多选；只保留 `.txt`（不区分大小写），忽略其他文件。
- **扫描文件夹**：`ActivityResultContracts.OpenDocumentTree()` + `DocumentsContract` 广度优先递归遍历子目录，收集全部 `.txt`（含大写 `.TXT`）；单个目录读取失败会跳过并继续，扫描结果显示忽略/无法读取数量。
- **选择与清空**：浮层右上角只保留圆形关闭按钮；队列头右侧提供「全选 / 取消勾选」和「清空」文字操作。扫描/选择完成后，非重复文件默认勾选，已在书架的同名书默认不勾选，可手动全选；底部「导入所选 (N)」才执行真正的批量导入。
- **队列核对**：显示文件名（较列表正文大一级）、大小、相对导入文件夹的路径与是否已在书架；每项可单独勾选或移出，勾选使用 Miuix 原生 `Checkbox`，底部导入按钮为胶囊形。
- **批量导入**：`BookRepository.importBatch()` 顺序导入，每个文件沿用单文件清洗/建库流程并等待后台索引完成后才开始下一本，避免大量文件并发建库；导入中显示进度，完成后在同一抽屉显示成功/失败结果。
- **编码识别**：BOM（UTF-8 / UTF-16）→ 严格 UTF-8 → 回落 GB18030 → ISO-8859-1 兜底。
- **章节切分**：按行匹配 `第X章/回/节/卷/篇/部/集` 与 `序章/楔子/前言/后记/尾声/番外`；首个标题前的内容成「前言」。
- **存储**：`files/library/index.json` + `files/library/<bookId>.slb`（章节缓存）+ `files/library/notes.json` / `revisions.json` 等；单文件上限 20 MB。

## 待办

- 书签 / 划线笔记与原文联动（笔记页仍是示例数据）
- 书库搜索、排序、分组；导入 EPUB
- 卷曲的边角圆弧（当前只有竖直折痕，没有斜向卷角）

## 注意事项

- **Miuix AAR 的 compileSdk 下限**是 `37` + `37.2`，写成 `compileSdk = 37` 会报 `Dependency requires compileSdk 37.2`。
- 启动图标来自 `refer/ShuLi-Reader-Android-Icons/res`：自适应图标（`mipmap-anydpi-v26` + `drawable/ic_launcher_background|foreground|monochrome`）与 5 档密度 PNG 已复制进 `app/src/main/res`。
- **MIUI 真机安装**：`adb install` 会被 `INSTALL_FAILED_USER_RESTRICTED` 拦住。设备已 root（Magisk）时可直接用 root 安装绕过：
  ```powershell
  adb push app\build\outputs\apk\debug\app-debug.apk /data/local/tmp/shuli-reader.apk
  adb shell "su -c 'pm install -r -t /data/local/tmp/shuli-reader.apk'"
  ```
- `settings.gradle.kts` 的阿里云镜像用于国内加速，海外网络可删除。
- 小米 / Redmi 设备 `adb install` 报 `INSTALL_FAILED_USER_RESTRICTED` 时，需在**开发者选项 → USB 安装 / USB 调试（安全设置）**授权。
- AGP 9 内置 Kotlin：只应用 `com.android.application` + `org.jetbrains.kotlin.plugin.compose`。
- 模拟器：API 35 镜像正常；`SayIn_V3_API37` 镜像在本机 `system_server` 反复重启。
- 渲染注意：翻页时每一页必须有不透明底色，否则下一页文字会从上一页背后透出来（看起来像重影）。

## 许可证

本项目采用 GNU Affero General Public License 第 3 版（仅此版本，`AGPL-3.0-only`）。完整条款见 [LICENSE](LICENSE)。第三方组件及工具保留各自的许可证。
