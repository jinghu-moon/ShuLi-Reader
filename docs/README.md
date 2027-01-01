# 本地 TXT 小说阅读器 · 设计与验证

**现在运行的是 v2。** v3.0 要让读者尽早看到正文，翻过超长章节，改字号、重分章、退出再回来时仍能接上原句。首版阶段顺序见 03 第 7 节，逐项执行与后续功能见 [08 全功能 TDD 任务计划](08-reader-tdd-plan.md)。

| 入口 | 负责的决定 | 进度 |
|---|---|---|
| [01 阅读体验](01-reading-experience-upgrade.md) | 读者旅程、首版范围和不做项 | 首版设计范围已收敛 |
| [02 前后验证](02-reading-experience-validation.md) | 基线、输入、命令、故障矩阵、设备预算 | v2、夹具与存储探针已测。v3 待实现 |
| [ADR-001 存储选型](ADR-001-storage.md) | 选择 B，说明代价和复审条件 | 已选设计路线，单机存储实测 |
| [03 架构](03-reader-architecture-refactor.md) | 事实归属、快照、提交、回收、实施顺序 | 待实施 |
| [04 格式化](04-text-preprocessing-and-formatting.md) | 识别目录、基础整理、原文与显示坐标 | 基础整理纳入首版，重度规则延期 |
| [05 中文排版](05-chinese-typesetting-engine.md) | 普通段沿用旧算法，巨段有界处理 | 已有 v2 对照，后续质量实验分开 |
| [06 分页与进度](06-book-pagination-and-layout-cache.md) | 当前句优先、全书按需精算、无精确值时降级 | 待实施，缓存预算待校准 |
| [07 书库保护](07-library-safety.md) | 旧版校对出口、本地隐私、备份与删除 | 设计要求，切换前需演练 |
| [08 全功能 TDD 任务计划](08-reader-tdd-plan.md) | 首版与后续功能的测试、实现、重构、依赖和交叉验收 | 待执行，按证据逐项勾选 |
| [09 执行进度与恢复记录](09-reader-implementation-progress.md) | 当前阶段、并行分工、真实测试证据、提交与恢复入口 | 阶段 0 收尾中 |

## 同类项目中值得借鉴的做法

| 公开实现 | 观察 | 在书里阅读中的取舍 |
|---|---|---|
| [Legado 的 MD3 分支 · TextFile](https://github.com/HapeLee/legado-with-MD3/blob/1061cc2fb023e754ea4b109906a59d6af189e8fc/app/src/main/java/io/legado/app/model/localBook/TextFile.kt#L82-L146) 与[长章处理](https://github.com/HapeLee/legado-with-MD3/blob/1061cc2fb023e754ea4b109906a59d6af189e8fc/app/src/main/java/io/legado/app/model/localBook/TextFile.kt#L326-L366) | 先探测编码与目录规则，再按章节范围取内容，带有可选超长章拆分逻辑 | 复用候选与范围的分工。实际读取窗口再小于章，编辑和书签指向源位置，不因字数增加目录项 |
| [Readest · TXT 识别](https://github.com/readest/readest/blob/59e2dba3dc2c3a6540b6c01100d7b6938e17e5c7/apps/readest-app/src/utils/txt.ts#L520-L548) 与[段落回退](https://github.com/readest/readest/blob/59e2dba3dc2c3a6540b6c01100d7b6938e17e5c7/apps/readest-app/src/utils/txt.ts#L621-L649) | 校验匹配和编号序列，在没有命中的分段按段落数回退 | 借鉴序列证据。小说分卷可重置编号，不能全书强制递增。长前言或单个未命中窗口不足以证明整书无目录，虚拟分节等全书确认或用户指定 |
| [KOReader · ReaderFooter](https://github.com/koreader/koreader/blob/f2b9777d223179e4c208c2c845d1c6bf3d11d4f3/frontend/apps/reader/modules/readerfooter.lua#L243-L302) | 页脚区分文档页标签、当前阅读流页码与剩余页 | TXT 没有出版页标签。页脚只承诺当前版式和所选范围的页码。已有正文锚点即可先恢复，精确分母后台补齐 |

以上源码只用来比较设计取舍。项目中的可读首屏、断行一致性和数据安全仍按本地样本验收。
