# 基准测试素材

仓库保留生成规则、清单与说明。真实小说和脚本生成的大型 TXT 仅在本地使用，不提交到 Git，也不进入 App 的 APK 或测试资源打包。

## 真实小说

| 文件 | 大小 | 编码 | 字符数 | 章节规模 | SHA-256 |
|---|---:|---|---:|---|---|
| `校花的贴身高手_鱼人二代.txt` | 85,528,917 B | UTF-8 | 28,957,562 | 末章编号 10488 | `93f07d9bb91300d5ad87cbbff3906c64f1dcadca2a52caa0640bd5df2093e231` |

- 实书基准按需启用。可将合法取得的本地副本放在本目录，或用 `SHULI_BENCH_FILE` 指向其他位置。
- 该文件含 `null` 分隔行，以及 `第0001章 神奇的任务` / `第0001章．神奇的任务` 这种重复章标题变体；按 `第N章` 形态能扫出 13,888 行，但末章为 `第10488章`。做回归时应以 App 实际目录识别结果为准，不宜把 13,888 当作章节数硬断言。
- 基准用途：大体积真实书籍的导入建库、目录识别、搜索、翻页、编辑和页数统计。

## 合成大章

[`large-chapters/`](large-chapters/) 下有 8 个固定种子的随机小说夹具，覆盖 3 万、50 万、200 万字长章，约 39 MiB UTF-8 和 18,767,099 字 GB18030 大章，50 万字单段、无目录 6 万字单段及短章夹长章。

[生成器](../tools/generate_large_chapter_fixtures.py) 只使用[原创场景和词库](../tools/novel_text.py)。段长、对白占比、段首缩进等参数参考《校花的贴身高手》的汇总统计。生成和校验均可离线运行，无需任何小说文件。真实书籍继续单独用于整书测试。

文件规格、定位标记、现有分章基线和测试命令见 [夹具说明](large-chapters/README.md) 与 [manifest.json](large-chapters/manifest.json)。

## 复验

```powershell
# 仅实书对照需要核对摘要
# Get-FileHash -Algorithm SHA256 -LiteralPath "benchmark-fixtures\校花的贴身高手_鱼人二代.txt"
python tools\generate_large_chapter_fixtures.py
python tools\generate_large_chapter_fixtures.py --verify
```
