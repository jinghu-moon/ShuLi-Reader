# 合成大章测试夹具

这 8 个 TXT 用于复现长章拆分问题、比较阅读器重构前后的导入结果，以及测试分页、搜索、书签恢复和编辑。放在仓库根目录下的 `benchmark-fixtures/large-chapters/`，不放入 App 或测试 APK 的资源目录。

## 正文如何生成

[生成器](../../tools/generate_large_chapter_fixtures.py) 逐段写入[原创小说场景](../../tools/novel_text.py)。地方志采访者走访沿河小镇，途中问路、遇见熟人、查找旧物。一次走访内沿用同一组人物、地点和线索，问句与回答成对选择。固定种子结合文件名、从零开始的章序决定随机序列。生成和校验均不打开任何参考书或外部素材目录。

《校花的贴身高手》只用于确定排版相关的统计目标。参考书逐行去掉首尾空白，排除空行、`null` 和按“第 + 数字 + 章、节、回、卷、集、部或篇”匹配的标题行。夹具取六个多段文件的全部正文段，去掉缩进、标题和标记。按 Unicode 码点统计段长，包含左双引号 `“` 的段落计入对白。

| 指标 | 参考书 | 合成多段正文 |
|---|---:|---:|
| 段落数 | 507,069 | 646,653 |
| 平均段长 | 53.75 | 53.82 |
| 段长中位数 | 50 | 49 |
| 段长 P90 | 92 | 91 |
| 含对白段落 | 41.27% | 41.61% |
| 每千字逗号 | 60.33 | 56.88 |
| 每千字句号 | 13.16 | 22.84 |

短句、问答和场景会重复，跨场景没有完整的长篇情节。最大 GB18030 文件中约 88.85% 的段落去重后保留，模板复用可能提高文本或排版缓存的命中率。性能回归应分开记录冷、热缓存，并保留真实整书作为对照。

## 文件与分章基线

“标题”指输入文件中明确写出的章节标题。“当前条目”来自现有 JVM 版 `TextPreprocessor().processFile` 默认参数的 `onChapter` 次数，含旧版续章。30,000 字已超过旧上限 25,000 字。重构目标是保持所有识别出的逻辑章，无目录时单独按配置兜底。

| 文件 | 文件字节 | 正文字符 | 标题 | 当前条目 | 重构目标 |
|---|---:|---:|---:|---:|---|
| `single_chapter_30k_chars.txt` | 93,965 | 30,000 | 1 | 2 | 1 章 |
| `single_chapter_500k_chars.txt` | 1,563,580 | 500,000 | 1 | 20 | 1 章 |
| `single_chapter_2m_chars.txt` | 6,252,577 | 2,000,000 | 1 | 80 | 1 章 |
| `single_chapter_500k_single_paragraph.txt` | 1,498,070 | 500,000 | 1 | 21 | 1 章，单段 |
| `single_chapter_13m_chars_utf8_39mb.txt` | 40,638,767 | 13,000,000 | 1 | 520 | 1 章 |
| `single_chapter_18_7m_chars_gb18030.txt` | 39,243,349 | 18,767,099 | 1 | 750 | 1 章 |
| `no_toc_60k_single_paragraph.txt` | 179,798 | 60,000 | 0 | 3 | 按配置生成第 N 节 |
| `three_chapters_500k_middle.txt` | 1,575,546 | 2,000 + 500,000 + 2,000 | 3 | 22 | 3 章 |

除文件名标明 GB18030 的一份外均为 UTF-8，无 BOM。多段正文每段前有两个全角空格，段间用一个 LF，标题与正文、前后章之间留一个空行。单段正文无缩进、无换行，所有文件末尾均无换行。

## 字数与定位

- [manifest.json](manifest.json) 中 `target_body_text_chars` 只计正文码点，含标点，不计标题、缩进、定位标记或换行。`file_chars_excluding_newlines` 包含标题、缩进和标记。UTF-16 码元数和编码后字节数另计。
- 六个多段文件各有一章在正文达到 25%、50%、75% 后的第一个段落边界插入独立一行的 `【合成定位标记25】`、`【合成定位标记50】`、`【合成定位标记75】`。三章文件只在中章插入。两个单段文件不加标记。
- `markers` 中的 `chapter_index` 从零开始。`raw_char_offset` 和 `utf16_offset` 都从解码后原文件开头算至标记首字符，分别使用码点和 UTF-16 码元。阅读器去除缩进、整理空行后偏移会变化，比较搜索结果时应先映射到同一文本坐标系。

## 生成与复验

在项目根目录使用 Python 3.10 以上版本和标准库。本次以 Python 3.12.8 生成。比较不同轮次的字节结果时，固定 Python 版本与脚本版本。

```powershell
python tools\generate_large_chapter_fixtures.py
python tools\generate_large_chapter_fixtures.py --verify
python -m unittest discover -s tools -v
```

`--verify` 默认要求清单覆盖全部 8 个文件。它按种子重放生成过程，比对每个文件的 SHA-256 和完整清单字段，包括正文长度、标题与标记位置。[独立回归测试](../../tools/test_large_chapter_fixtures.py) 还检查短尾收束、段长和对白分布、单段格式、首尾章差异、UTF-16 偏移及损坏清单。阅读器实际行为仍需通过 App 测试验证。

只生成或校验部分文件时，用 `--only` 明确指定文件名或别名。可用别名为 `30k`、`500k`、`2m`、`500k-single`、`13m`、`18.7m`、`no-toc` 和 `three`。脚本指纹变更后先全量生成，避免混用旧文件。

```powershell
python tools\generate_large_chapter_fixtures.py --only 500k,2m --force
python tools\generate_large_chapter_fixtures.py --only 500k,2m --verify
```
