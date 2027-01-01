package com.shuli.reader.data

import android.net.Uri

/** 待导入的一个 TXT 文件（来自多选文件列表或文件夹递归扫描）。 */
data class ImportCandidate(
    val uri: Uri,
    val name: String,
    /** 相对所选文件夹的路径；多选文件时为文件名本身。 */
    val relativePath: String = name,
    val sizeBytes: Long? = null,
)

/** 文件夹递归扫描结果。 */
data class FolderScanResult(
    val folderName: String,
    val files: List<ImportCandidate>,
    /** 无法读取或查询失败的子文件夹数量，不影响其余目录继续扫描。 */
    val skippedFolders: Int = 0,
)

/** 批量导入中单个文件失败的信息。 */
data class ImportFailure(
    val uri: String,
    val name: String,
    val message: String,
)

/** 一次批量导入的结果。 */
data class ImportBatchOutcome(
    val imported: List<LocalBook>,
    val failed: List<ImportFailure>,
)

/** 通用批量导入结果摘要（供抽屉结果页展示，书籍与字体共用）。 */
data class BatchImportSummary(
    val importedCount: Int,
    val failed: List<ImportFailure>,
    val unitLabel: String = "项",
    val successHint: String = "导入完成",
)

/** 导入阶段共用的小型纯规则，便于单测。 */
object TxtImportRules {
    /** 只接受扩展名为 .txt（不区分大小写）的文件。 */
    fun isTxtFileName(name: String): Boolean = name.trim().endsWith(".txt", ignoreCase = true)

    /** 接受常见本地字体扩展名（.ttf / .otf / .ttc，不区分大小写）。 */
    fun isFontFileName(name: String): Boolean {
        val lower = name.trim().lowercase()
        return lower.endsWith(".ttf") || lower.endsWith(".otf") || lower.endsWith(".ttc")
    }

    /** 规范化文件夹内展示用的相对路径。 */
    fun childPath(parentPath: String, name: String): String =
        if (parentPath.isBlank()) name else "$parentPath/$name"
}
