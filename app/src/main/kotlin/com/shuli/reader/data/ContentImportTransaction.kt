package com.shuli.reader.data

import reader.layout.TextContentFiles
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.CancellationException

enum class ImportStage(val dbValue: String) {
    SampleReplay("sample"),
    BodyWrite("body"),
    Sealed("sealed"),
    Failed("failed"),
    Cancelled("cancelled"),
}

internal fun importStageFromDb(value: String): ImportStage =
    ImportStage.entries.firstOrNull { it.dbValue == value }
        ?: throw ContentMetadataException("Unknown import stage: $value")

/** I06 draft state persisted separately from the active committed root. */
data class ImportDraftRecord(
    val draftId: String,
    val bookId: String,
    val sourceDigest: ByteArray,
    val sourceSize: Long,
    val consumedBytes: Long,
    val readableChars: Long,
    val fileId: String,
    val relativePath: String,
    val stage: ImportStage,
    val updatedAt: Long,
)

data class ImportRootRef(
    val revisionId: String,
    val structureId: String,
)

data class ImportCommitPayload(
    val bookId: String,
    val revisionId: String,
    val structureId: String,
    val parentRevision: String?,
    val fileId: String,
    val relativePath: String,
    val committedBytes: Long,
    val checksumStart: Long,
    val checksumLength: Long,
    val fileDigest: ByteArray,
    val length: Long,
    val sourceDigest: ByteArray,
    val rulesDigest: ByteArray,
    val chapterTitle: String,
)

data class ImportCommitResult(
    val bookId: String,
    val draftId: String,
    val revisionId: String,
    val structureId: String,
    val fileId: String,
    val relativePath: String,
    val length: Long,
    val fileDigest: ByteArray,
    val textDigest: ByteArray,
)

class ImportCommitConflictException(message: String) : IllegalStateException(message)

interface ImportDraftRepository {
    fun upsertImportDraft(draft: ImportDraftRecord): Boolean
    fun readImportDraft(draftId: String): ImportDraftRecord?
    fun listImportDrafts(bookId: String?): List<ImportDraftRecord>
    fun deleteImportDraft(draftId: String): Boolean
}

interface ImportCommitPort {
    fun ensureImportingBook(bookId: String, sourceDigest: ByteArray, now: Long): Boolean
    fun activeRoot(bookId: String): ImportRootRef?
    fun commit(payload: ImportCommitPayload): Boolean
}

/** I06 SQLite port: all file/revision/structure/root changes commit in one short transaction. */
internal class SqliteImportCommitPort(private val store: ContentMetadataStore) : ImportCommitPort {
    override fun ensureImportingBook(bookId: String, sourceDigest: ByteArray, now: Long): Boolean {
        if (store.listBookSummaries().any { it.bookId == bookId }) return true
        return store.createBook(bookId, sourceDigest, now)
    }

    override fun activeRoot(bookId: String): ImportRootRef? {
        val root = store.readRoot(bookId) ?: return null
        return ImportRootRef(root.activeRevision, root.activeStructure)
    }

    override fun commit(payload: ImportCommitPayload): Boolean = store.commitImportedBook(payload)
}

enum class ImportFaultPoint { SampleReplay, BodyWrite, BeforeVerify, BeforeRootPublish }

/**
 * I06 import coordinator. Drafts live in a separate table/files and never replace the active
 * root. Retrying checks source digest and size; a mismatched or unreadable draft is discarded
 * and rebuilt. Sealing writes/checksums/syncs the final immutable file before the single
 * SQLite commit that switches the root.
 */
internal class ImportCoordinator(
    private val drafts: ImportDraftRepository,
    private val commitPort: ImportCommitPort,
    contentRoot: File,
    private val fault: ((ImportFaultPoint) -> Unit)? = null,
) {
    private val root = contentRoot
    private val importsDir = File(contentRoot, "imports")

    fun draftFile(draftId: String): File = File(importsDir, "$draftId.utf16")

    fun beginOrResume(
        bookId: String,
        sourceDigest: ByteArray,
        sourceSize: Long,
        now: Long = System.currentTimeMillis(),
    ): ImportTransaction {
        require(bookId.isNotBlank()) { "bookId must not be blank" }
        require(sourceDigest.size == 32) { "sourceDigest must be SHA-256 (32 bytes)" }
        require(sourceSize >= 0L) { "sourceSize must be non-negative" }
        val existing = drafts.listImportDrafts(bookId).firstOrNull()
        if (existing != null) {
            val sameSource = existing.sourceDigest.contentEquals(sourceDigest) && existing.sourceSize == sourceSize
            val file = draftFile(existing.draftId)
            val expectedBytes = existing.readableChars * 2L
            val readable = expectedBytes == 0L || (file.isFile && file.length() >= expectedBytes)
            if (sameSource && readable) {
                if (file.length() > expectedBytes) {
                    RandomAccessFile(file, "rw").use { it.setLength(expectedBytes) }
                }
                return ImportTransaction(
                    initialDraft = existing,
                    drafts = drafts,
                    commitPort = commitPort,
                    draftFile = file,
                    contentRoot = root,
                    fault = fault,
                    now = now,
                )
            }
            // Source changed or draft body cannot be safely resumed: rebuild the draft.
            discard(existing.draftId)
        }
        val draftId = "draft-${UUID.randomUUID().toString().take(16)}"
        val fileId = "$draftId-file"
        val relativePath = "books/$bookId/$draftId.slb3"
        val draft = ImportDraftRecord(
            draftId = draftId,
            bookId = bookId,
            sourceDigest = sourceDigest.copyOf(),
            sourceSize = sourceSize,
            consumedBytes = 0L,
            readableChars = 0L,
            fileId = fileId,
            relativePath = relativePath,
            stage = ImportStage.SampleReplay,
            updatedAt = now,
        )
        if (!commitPort.ensureImportingBook(bookId, sourceDigest, now)) {
            throw ContentMetadataException("Cannot create importing book $bookId")
        }
        importsDir.mkdirs()
        draftFile(draftId).delete()
        if (!drafts.upsertImportDraft(draft)) {
            throw ContentMetadataException("Cannot persist import draft $draftId")
        }
        return ImportTransaction(
            initialDraft = draft,
            drafts = drafts,
            commitPort = commitPort,
            draftFile = draftFile(draftId),
            contentRoot = root,
            fault = fault,
            now = now,
        )
    }

    /** Returns null when the source no longer matches (the old draft is discarded). */
    fun resume(
        draftId: String,
        currentSourceDigest: ByteArray,
        currentSourceSize: Long,
        now: Long = System.currentTimeMillis(),
    ): ImportTransaction? {
        val existing = drafts.readImportDraft(draftId) ?: return null
        if (!existing.sourceDigest.contentEquals(currentSourceDigest) || existing.sourceSize != currentSourceSize) {
            discard(draftId)
            return null
        }
        val file = draftFile(draftId)
        val expectedBytes = existing.readableChars * 2L
        if (expectedBytes > 0L && (!file.isFile || file.length() < expectedBytes)) {
            discard(draftId)
            return null
        }
        if (file.isFile && file.length() > expectedBytes) {
            RandomAccessFile(file, "rw").use { it.setLength(expectedBytes) }
        }
        return ImportTransaction(
            initialDraft = existing,
            drafts = drafts,
            commitPort = commitPort,
            draftFile = file,
            contentRoot = root,
            fault = fault,
            now = now,
        )
    }

    fun listDrafts(bookId: String? = null): List<ImportDraftRecord> = drafts.listImportDrafts(bookId)

    fun discard(draftId: String): Boolean {
        val removed = drafts.deleteImportDraft(draftId)
        draftFile(draftId).delete()
        return removed
    }
}

internal class ImportTransaction(
    initialDraft: ImportDraftRecord,
    private val drafts: ImportDraftRepository,
    private val commitPort: ImportCommitPort,
    private val draftFile: File,
    private val contentRoot: File,
    private val fault: ((ImportFaultPoint) -> Unit)?,
    private val now: Long,
) {
    var draft: ImportDraftRecord = initialDraft
        private set

    private var committedResult: ImportCommitResult? = null
    private val parentRevision: String? = commitPort.activeRoot(initialDraft.bookId)?.revisionId

    val draftId: String get() = draft.draftId
    val readableChars: Long get() = draft.readableChars
    val consumedSourceBytes: Long get() = draft.consumedBytes

    fun replaySample(text: CharSequence, sourceBytesConsumed: Long, confirmedTitles: Int = 0) {
        require(confirmedTitles >= 0) { "confirmedTitles must be non-negative" }
        check(draft.readableChars == 0L) { "Sample replay is only valid for an empty draft" }
        try {
            appendDraftText(text)
            updateDraft(
                draft.copy(
                    stage = ImportStage.SampleReplay,
                    readableChars = draft.readableChars + text.length,
                    consumedBytes = draft.consumedBytes + sourceBytesConsumed,
                    updatedAt = now,
                ),
            )
            invokeFault(ImportFaultPoint.SampleReplay)
        } catch (error: Throwable) {
            failDraft(error)
            throw error
        }
    }

    fun appendBody(text: CharSequence, sourceBytesConsumed: Long, confirmedTitles: Int = 0) {
        require(confirmedTitles >= 0) { "confirmedTitles must be non-negative" }
        require(sourceBytesConsumed >= 0L) { "sourceBytesConsumed must be non-negative" }
        check(draft.stage != ImportStage.Sealed) { "Sealed draft cannot accept more body text" }
        try {
            appendDraftText(text)
            updateDraft(
                draft.copy(
                    stage = ImportStage.BodyWrite,
                    readableChars = draft.readableChars + text.length,
                    consumedBytes = draft.consumedBytes + sourceBytesConsumed,
                    updatedAt = now,
                ),
            )
            invokeFault(ImportFaultPoint.BodyWrite)
        } catch (error: Throwable) {
            failDraft(error)
            throw error
        }
    }

    fun cancel() {
        updateDraft(draft.copy(stage = ImportStage.Cancelled, updatedAt = now))
    }

    /**
     * Seals the draft into a checksummed fsynced `.slb3`, verifies all blocks, and only then
     * publishes one atomic SQLite root switch. Repeating the call returns the same result and
     * never publishes a second root; a crash after root commit is detected and cleaned up.
     */
    fun sealAndCommit(): ImportCommitResult {
        committedResult?.let { return it }
        val targetRevision = "${draft.draftId}-r1"
        val targetStructure = "${draft.draftId}-s1"
        val finalFile = File(contentRoot, draft.relativePath)
        try {
            val currentRoot = commitPort.activeRoot(draft.bookId)
            if (currentRoot?.revisionId == targetRevision && currentRoot.structureId == targetStructure) {
                val result = verifiedResult(finalFile, targetRevision, targetStructure)
                committedResult = result
                cleanupDraft()
                return result
            }
            if (currentRoot?.revisionId != parentRevision) {
                throw ImportCommitConflictException(
                    "Active root changed from $parentRevision to ${currentRoot?.revisionId} during import",
                )
            }
            val expectedBytes = draft.readableChars * 2L
            if (!draftFile.isFile || draftFile.length() != expectedBytes) {
                throw IOException("Draft body length does not match readableChars for ${draft.draftId}")
            }
            finalFile.parentFile?.mkdirs()
            TextContentFiles.writeFromNormalizedFile(
                draftFile = draftFile,
                file = finalFile,
                totalChars = draft.readableChars,
                sourceDigest = draft.sourceDigest,
            )
            invokeFault(ImportFaultPoint.BeforeVerify)
            val verified = verifiedResult(finalFile, targetRevision, targetStructure)
            updateDraft(draft.copy(stage = ImportStage.Sealed, updatedAt = now))
            invokeFault(ImportFaultPoint.BeforeRootPublish)
            val payload = ImportCommitPayload(
                bookId = draft.bookId,
                revisionId = targetRevision,
                structureId = targetStructure,
                parentRevision = parentRevision,
                fileId = draft.fileId,
                relativePath = draft.relativePath,
                committedBytes = finalFile.length(),
                checksumStart = 0L,
                checksumLength = finalFile.length(),
                fileDigest = verified.fileDigest,
                length = draft.readableChars,
                sourceDigest = draft.sourceDigest,
                rulesDigest = RULES_DIGEST,
                chapterTitle = "正文",
            )
            if (!commitPort.commit(payload)) {
                throw ImportCommitConflictException("Import root commit was rejected by the publisher CAS")
            }
            committedResult = verified
            cleanupDraft()
            return verified
        } catch (error: Throwable) {
            failDraft(error)
            throw error
        }
    }

    private fun verifiedResult(
        finalFile: File,
        revisionId: String,
        structureId: String,
    ): ImportCommitResult {
        var textDigest = ByteArray(0)
        TextContentFiles.open(finalFile, revisionId).use { snapshot ->
            if (snapshot.readableEnd != draft.readableChars) {
                throw IOException("Sealed file length does not match draft length")
            }
            snapshot.verifyAll()
            textDigest = snapshot.textDigest.copyOf()
        }
        val fileDigest = TextContentFiles.sha256File(finalFile)
        return ImportCommitResult(
            bookId = draft.bookId,
            draftId = draft.draftId,
            revisionId = revisionId,
            structureId = structureId,
            fileId = draft.fileId,
            relativePath = draft.relativePath,
            length = draft.readableChars,
            fileDigest = fileDigest,
            textDigest = textDigest,
        )
    }

    private fun appendDraftText(text: CharSequence) {
        if (text.isEmpty()) return
        draftFile.parentFile?.mkdirs()
        val bytes = ByteArray(text.length * 2)
        for (i in 0 until text.length) {
            val code = text[i].code
            bytes[i * 2] = (code and 0xFF).toByte()
            bytes[i * 2 + 1] = ((code ushr 8) and 0xFF).toByte()
        }
        FileOutputStream(draftFile, true).use { output ->
            output.write(bytes)
            output.fd.sync()
        }
    }

    private fun invokeFault(point: ImportFaultPoint) {
        fault?.invoke(point)
    }

    private fun updateDraft(next: ImportDraftRecord) {
        draft = next
        if (!drafts.upsertImportDraft(next)) {
            throw ContentMetadataException("Cannot update import draft ${next.draftId}")
        }
    }

    private fun failDraft(error: Throwable) {
        val stage = if (error is CancellationException) ImportStage.Cancelled else ImportStage.Failed
        val failed = draft.copy(stage = stage, updatedAt = now)
        draft = failed
        runCatching { drafts.upsertImportDraft(failed) }
    }

    private fun cleanupDraft() {
        runCatching { drafts.deleteImportDraft(draft.draftId) }
        draftFile.delete()
    }

    companion object {
        private val RULES_DIGEST: ByteArray =
            TextContentFiles.sha256("shuli-import-default-rules-v1".toByteArray(Charsets.UTF_8))
    }
}
