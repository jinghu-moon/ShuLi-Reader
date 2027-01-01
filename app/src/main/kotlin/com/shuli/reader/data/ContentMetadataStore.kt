package com.shuli.reader.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import reader.layout.AnchorAffinity
import java.io.Closeable
import java.io.File

class ContentMetadataException(message: String) : IllegalStateException(message)

data class ContentFileRegistration(
    val fileId: String,
    val bookId: String,
    val relativePath: String,
    val kind: String,
    val format: String,
    val committedBytes: Long,
    val checksumStart: Long,
    val checksumLength: Long,
    val digest: ByteArray,
    val status: String,
)

data class ContentPieceSpec(
    val logicalStart: Long,
    val fileId: String,
    val fileCharStart: Long,
    val charCount: Int,
)

data class ChapterSpec(
    val chapterId: String,
    val start: Long,
    val end: Long,
    val headingStart: Long,
    val headingEnd: Long,
    val title: String,
    val kind: String,
    val ordinal: Int,
)

data class ContentFileRecord(
    val fileId: String,
    val bookId: String,
    val relativePath: String,
    val kind: String,
    val format: String,
    val committedBytes: Long,
    val checksumStart: Long,
    val checksumLength: Long,
    val digest: ByteArray,
    val status: String,
)

data class RevisionRecord(
    val revisionId: String,
    val bookId: String,
    val parentRevision: String?,
    val pieceRoot: String,
    val length: Long,
    val status: String,
)

data class ContentPieceRecord(
    val logicalStart: Long,
    val fileId: String,
    val fileCharStart: Long,
    val charCount: Int,
)

data class StructureRecord(
    val structureId: String,
    val bookId: String,
    val revisionId: String,
    val rulesDigest: ByteArray,
)

data class ChapterRecord(
    val chapterId: String,
    val start: Long,
    val end: Long,
    val headingStart: Long,
    val headingEnd: Long,
    val title: String,
    val kind: String,
    val ordinal: Int,
)

data class PublishedRoot(
    val bookId: String,
    val activeRevision: String,
    val activeStructure: String,
    val revision: RevisionRecord,
    val structure: StructureRecord,
    val pieces: List<ContentPieceRecord>,
    val chapters: List<ChapterRecord>,
)

data class BookSummary(
    val bookId: String,
    val activeRevision: String?,
    val activeStructure: String?,
    val sourceDigest: ByteArray,
    val importState: String,
)

/**
 * S03 v3 development metadata store: platform SQLite only, one committed version root.
 * All multi-row write paths are short transactions; publishRoot is a compare-and-set on the
 * parent revision so a reader can never see a new structure paired with an old revision.
 */
class ContentMetadataStore private constructor(private val db: SQLiteDatabase) : Closeable, ImportDraftRepository {
    companion object {
        const val SCHEMA_VERSION = 4

        fun open(file: File): ContentMetadataStore = openInternal(file, createVersion = SCHEMA_VERSION)

        internal fun openForTest(file: File, createVersion: Int): ContentMetadataStore =
            openInternal(file, createVersion = createVersion)

        private fun openInternal(file: File, createVersion: Int): ContentMetadataStore {
            file.parentFile?.mkdirs()
            val db = SQLiteDatabase.openOrCreateDatabase(file, null)
            try {
                db.execSQL("PRAGMA foreign_keys=ON")
                db.rawQuery("PRAGMA busy_timeout=5000", null).use { it.moveToFirst() }
                val current = db.version
                when {
                    current == 0 -> {
                        createSchema(db, createVersion)
                        db.version = createVersion
                    }
                    current < SCHEMA_VERSION -> migrate(db, current)
                    current > SCHEMA_VERSION -> throw ContentMetadataException(
                        "Unsupported schema version $current (supports $SCHEMA_VERSION)",
                    )
                }
            } catch (error: Throwable) {
                runCatching { db.close() }
                throw error
            }
            return ContentMetadataStore(db)
        }

        private fun createSchema(db: SQLiteDatabase, version: Int) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS books(" +
                    "book_id TEXT PRIMARY KEY NOT NULL," +
                    "active_revision TEXT," +
                    "active_structure TEXT," +
                    "source_digest BLOB NOT NULL," +
                    "import_state TEXT NOT NULL CHECK(import_state IN ('importing','ready','failed'))," +
                    "updated_at INTEGER NOT NULL)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS content_files(" +
                    "file_id TEXT PRIMARY KEY NOT NULL," +
                    "book_id TEXT NOT NULL REFERENCES books(book_id) ON DELETE CASCADE," +
                    "relative_path TEXT NOT NULL," +
                    "kind TEXT NOT NULL CHECK(kind IN ('base','delta'))," +
                    "format TEXT NOT NULL," +
                    "committed_bytes INTEGER NOT NULL CHECK(committed_bytes >= 0)," +
                    "checksum_start INTEGER NOT NULL CHECK(checksum_start >= 0)," +
                    "checksum_length INTEGER NOT NULL CHECK(checksum_length >= 0)," +
                    "digest BLOB NOT NULL," +
                    "status TEXT NOT NULL CHECK(status IN ('syncing','committed','failed'))," +
                    "UNIQUE(book_id, relative_path)," +
                    "CHECK(checksum_start + checksum_length <= committed_bytes))",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS content_revisions(" +
                    "revision_id TEXT PRIMARY KEY NOT NULL," +
                    "book_id TEXT NOT NULL REFERENCES books(book_id) ON DELETE CASCADE," +
                    "parent_revision TEXT," +
                    "piece_root TEXT NOT NULL," +
                    "length INTEGER NOT NULL CHECK(length >= 0)," +
                    "status TEXT NOT NULL CHECK(status IN ('draft','committed','failed'))," +
                    "created_at INTEGER NOT NULL)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS content_pieces(" +
                    "piece_root TEXT NOT NULL," +
                    "logical_start INTEGER NOT NULL CHECK(logical_start >= 0)," +
                    "file_id TEXT NOT NULL REFERENCES content_files(file_id)," +
                    "file_char_start INTEGER NOT NULL CHECK(file_char_start >= 0)," +
                    "char_count INTEGER NOT NULL CHECK(char_count > 0)," +
                    "PRIMARY KEY(piece_root, logical_start))",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_content_pieces_root_start ON content_pieces(piece_root, logical_start)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS structures(" +
                    "structure_id TEXT PRIMARY KEY NOT NULL," +
                    "book_id TEXT NOT NULL REFERENCES books(book_id) ON DELETE CASCADE," +
                    "revision_id TEXT NOT NULL REFERENCES content_revisions(revision_id)," +
                    "rules_digest BLOB NOT NULL," +
                    "created_at INTEGER NOT NULL)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS chapters(" +
                    "structure_id TEXT NOT NULL REFERENCES structures(structure_id) ON DELETE CASCADE," +
                    "chapter_id TEXT NOT NULL," +
                    "start INTEGER NOT NULL CHECK(start >= 0)," +
                    "end INTEGER NOT NULL CHECK(end >= start)," +
                    "heading_start INTEGER NOT NULL," +
                    "heading_end INTEGER NOT NULL," +
                    "title TEXT NOT NULL," +
                    "kind TEXT NOT NULL," +
                    "ordinal INTEGER NOT NULL," +
                    "PRIMARY KEY(structure_id, chapter_id)," +
                    "UNIQUE(structure_id, ordinal)," +
                    "CHECK(heading_start >= start AND heading_end <= end AND heading_start <= heading_end))",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_chapters_structure_start ON chapters(structure_id, start)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS revisions(" +
                    "edit_id TEXT PRIMARY KEY NOT NULL," +
                    "book_id TEXT NOT NULL REFERENCES books(book_id) ON DELETE CASCADE," +
                    "parent_revision TEXT NOT NULL," +
                    "child_revision TEXT NOT NULL," +
                    "range_start INTEGER NOT NULL," +
                    "range_end INTEGER NOT NULL," +
                    "old_snippet TEXT NOT NULL," +
                    "new_snippet TEXT NOT NULL," +
                    "delta INTEGER NOT NULL," +
                    "created_at INTEGER NOT NULL," +
                    "source TEXT NOT NULL)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS reading_positions(" +
                    "book_id TEXT PRIMARY KEY NOT NULL REFERENCES books(book_id) ON DELETE CASCADE," +
                    "revision_id TEXT NOT NULL REFERENCES content_revisions(revision_id)," +
                    "utf16 INTEGER NOT NULL CHECK(utf16 >= 0)," +
                    "affinity TEXT NOT NULL CHECK(affinity IN ('before','after'))," +
                    "context TEXT NOT NULL," +
                    "write_sequence INTEGER NOT NULL CHECK(write_sequence >= 0)," +
                    "updated_at INTEGER NOT NULL)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS bookmarks(" +
                    "bookmark_id TEXT PRIMARY KEY NOT NULL," +
                    "book_id TEXT NOT NULL REFERENCES books(book_id) ON DELETE CASCADE," +
                    "revision_id TEXT NOT NULL REFERENCES content_revisions(revision_id)," +
                    "utf16 INTEGER NOT NULL CHECK(utf16 >= 0)," +
                    "affinity TEXT NOT NULL CHECK(affinity IN ('before','after'))," +
                    "context TEXT NOT NULL," +
                    "label TEXT NOT NULL DEFAULT ''," +
                    "created_at INTEGER NOT NULL," +
                    "updated_at INTEGER NOT NULL," +
                    "write_sequence INTEGER NOT NULL DEFAULT 0)",
            )
            if (version >= 2) createReadingSessions(db)
            if (version >= 3) createImportDrafts(db)
            if (version >= 4) createStructureDrafts(db)
        }

        private fun createStructureDrafts(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS structure_drafts(" +
                    "draft_id TEXT PRIMARY KEY NOT NULL," +
                    "book_id TEXT NOT NULL REFERENCES books(book_id) ON DELETE CASCADE," +
                    "revision_id TEXT NOT NULL REFERENCES content_revisions(revision_id)," +
                    "base_structure_id TEXT NOT NULL," +
                    "spec_digest BLOB NOT NULL," +
                    "state TEXT NOT NULL CHECK(state IN ('editing','committed','discarded'))," +
                    "created_at INTEGER NOT NULL," +
                    "updated_at INTEGER NOT NULL)",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_structure_drafts_book ON structure_drafts(book_id, updated_at)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS structure_draft_chapters(" +
                    "draft_id TEXT NOT NULL REFERENCES structure_drafts(draft_id) ON DELETE CASCADE," +
                    "chapter_id TEXT NOT NULL," +
                    "start INTEGER NOT NULL CHECK(start >= 0)," +
                    "end INTEGER NOT NULL CHECK(end >= start)," +
                    "heading_start INTEGER NOT NULL," +
                    "heading_end INTEGER NOT NULL," +
                    "title TEXT NOT NULL," +
                    "kind TEXT NOT NULL," +
                    "ordinal INTEGER NOT NULL," +
                    "PRIMARY KEY(draft_id, chapter_id)," +
                    "UNIQUE(draft_id, ordinal)," +
                    "CHECK(heading_start >= start AND heading_end <= end AND heading_start <= heading_end))",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS structure_draft_mappings(" +
                    "draft_id TEXT NOT NULL REFERENCES structure_drafts(draft_id) ON DELETE CASCADE," +
                    "ordinal INTEGER NOT NULL," +
                    "kind TEXT NOT NULL CHECK(kind IN ('split','merge'))," +
                    "source_ids TEXT NOT NULL," +
                    "result_ids TEXT NOT NULL," +
                    "PRIMARY KEY(draft_id, ordinal))",
            )
        }

        private fun createImportDrafts(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS import_drafts(" +
                    "draft_id TEXT PRIMARY KEY NOT NULL," +
                    "book_id TEXT NOT NULL REFERENCES books(book_id) ON DELETE CASCADE," +
                    "source_digest BLOB NOT NULL," +
                    "source_size INTEGER NOT NULL CHECK(source_size >= 0)," +
                    "consumed_bytes INTEGER NOT NULL CHECK(consumed_bytes >= 0)," +
                    "readable_chars INTEGER NOT NULL CHECK(readable_chars >= 0)," +
                    "file_id TEXT NOT NULL," +
                    "relative_path TEXT NOT NULL," +
                    "stage TEXT NOT NULL CHECK(stage IN ('sample','body','sealed','failed','cancelled'))," +
                    "updated_at INTEGER NOT NULL)",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_import_drafts_book ON import_drafts(book_id, updated_at)")
        }

        private fun createReadingSessions(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS reading_sessions(" +
                    "session_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                    "book_id TEXT NOT NULL REFERENCES books(book_id) ON DELETE CASCADE," +
                    "revision_id TEXT NOT NULL REFERENCES content_revisions(revision_id)," +
                    "started_at INTEGER NOT NULL," +
                    "active_ms INTEGER NOT NULL CHECK(active_ms >= 0)," +
                    "start_utf16 INTEGER NOT NULL CHECK(start_utf16 >= 0)," +
                    "end_utf16 INTEGER NOT NULL CHECK(end_utf16 >= 0))",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_reading_sessions_book_start ON reading_sessions(book_id, started_at)")
        }

        private fun migrate(db: SQLiteDatabase, fromVersion: Int) {
            db.beginTransaction()
            try {
                var version = fromVersion
                if (version < 2) {
                    createReadingSessions(db)
                    version = 2
                }
                if (version < 3) {
                    createImportDrafts(db)
                    version = 3
                }
                if (version < 4) {
                    createStructureDrafts(db)
                    version = 4
                }
                db.version = version
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }

        private fun validRelativePath(path: String): Boolean {
            if (path.isBlank() || path.startsWith("/") || path.contains('\\') || path.contains('\u0000')) return false
            if (path.contains(':')) return false
            val parts = path.split('/')
            if (parts.any { it.isEmpty() || it == "." || it == ".." }) return false
            return true
        }
    }

    fun schemaVersion(): Int = db.version

    fun tableExists(name: String): Boolean =
        db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", arrayOf(name)).use { it.moveToFirst() }

    fun createBook(bookId: String, sourceDigest: ByteArray, now: Long = System.currentTimeMillis()): Boolean {
        if (bookId.isBlank() || sourceDigest.size != 32) throw ContentMetadataException("Invalid book identity or digest")
        return runCatching {
            val values = ContentValues().apply {
                put("book_id", bookId)
                putNull("active_revision")
                putNull("active_structure")
                put("source_digest", sourceDigest)
                put("import_state", "importing")
                put("updated_at", now)
            }
            db.insertOrThrow("books", null, values) >= 0L
        }.getOrElse { throw ContentMetadataException("Cannot create book $bookId: ${it.message}") }
    }

    fun registerFile(registration: ContentFileRegistration): Boolean {
        val r = registration
        if (!validRelativePath(r.relativePath)) throw ContentMetadataException("Non-private relative path")
        if (r.kind !in setOf("base", "delta")) throw ContentMetadataException("Invalid file kind")
        if (r.format != "utf16le") throw ContentMetadataException("Unsupported content format ${r.format}")
        if (r.status !in setOf("syncing", "committed", "failed")) throw ContentMetadataException("Invalid file status")
        if (r.digest.size != 32) throw ContentMetadataException("File digest must be SHA-256")
        if (r.committedBytes < 0L || r.checksumStart < 0L || r.checksumLength < 0L ||
            r.checksumStart > r.committedBytes - r.checksumLength
        ) {
            throw ContentMetadataException("Invalid committed byte range")
        }
        return runCatching {
            val values = ContentValues().apply {
                put("file_id", r.fileId)
                put("book_id", r.bookId)
                put("relative_path", r.relativePath)
                put("kind", r.kind)
                put("format", r.format)
                put("committed_bytes", r.committedBytes)
                put("checksum_start", r.checksumStart)
                put("checksum_length", r.checksumLength)
                put("digest", r.digest)
                put("status", r.status)
            }
            db.insertOrThrow("content_files", null, values) >= 0L
        }.getOrElse { throw ContentMetadataException("Cannot register file ${r.fileId}: ${it.message}") }
    }

    fun markFileCommitted(fileId: String, committedBytes: Long, checksumStart: Long, checksumLength: Long, digest: ByteArray): Boolean {
        if (digest.size != 32 || committedBytes < 0L || checksumStart < 0L || checksumLength < 0L ||
            checksumStart > committedBytes - checksumLength
        ) throw ContentMetadataException("Invalid committed file range")
        val rows = db.update(
            "content_files",
            ContentValues().apply {
                put("committed_bytes", committedBytes)
                put("checksum_start", checksumStart)
                put("checksum_length", checksumLength)
                put("digest", digest)
                put("status", "committed")
            },
            "file_id=?",
            arrayOf(fileId),
        )
        return rows == 1
    }

    fun publishRevision(
        revisionId: String,
        bookId: String,
        parentRevision: String?,
        length: Long,
        pieces: List<ContentPieceSpec>,
    ): Boolean {
        if (revisionId.isBlank() || length < 0L) throw ContentMetadataException("Invalid revision")
        val sorted = pieces.sortedBy { it.logicalStart }
        if (length == 0L && sorted.isNotEmpty()) throw ContentMetadataException("Empty revision cannot have pieces")
        if (length > 0L && sorted.isEmpty()) throw ContentMetadataException("Non-empty revision needs pieces")
        var cursor = 0L
        for (piece in sorted) {
            if (piece.logicalStart != cursor || piece.charCount <= 0) {
                throw ContentMetadataException("Revision pieces must be contiguous and non-empty at $cursor")
            }
            if (piece.fileCharStart < 0L) throw ContentMetadataException("Negative file offset")
            cursor += piece.charCount.toLong()
            if (cursor > length) throw ContentMetadataException("Pieces exceed revision length")
        }
        if (cursor != length) throw ContentMetadataException("Revision pieces do not cover full length")

        return transaction {
            if (!bookExists(bookId)) throw ContentMetadataException("Unknown book $bookId")
            if (parentRevision != null && revisionRow(parentRevision)?.bookId != bookId) {
                throw ContentMetadataException("Parent revision $parentRevision is not in book $bookId")
            }
            if (revisionRow(revisionId) != null) throw ContentMetadataException("Duplicate revision $revisionId")
            for (piece in sorted) validatePieceFile(piece, bookId)
            db.insertOrThrow(
                "content_revisions", null,
                ContentValues().apply {
                    put("revision_id", revisionId)
                    put("book_id", bookId)
                    put("parent_revision", parentRevision)
                    put("piece_root", revisionId)
                    put("length", length)
                    put("status", "committed")
                    put("created_at", System.currentTimeMillis())
                },
            )
            for (piece in sorted) {
                db.insertOrThrow(
                    "content_pieces", null,
                    ContentValues().apply {
                        put("piece_root", revisionId)
                        put("logical_start", piece.logicalStart)
                        put("file_id", piece.fileId)
                        put("file_char_start", piece.fileCharStart)
                        put("char_count", piece.charCount)
                    },
                )
            }
            true
        }
    }

    fun publishStructure(
        structureId: String,
        bookId: String,
        revisionId: String,
        rulesDigest: ByteArray,
        chapters: List<ChapterSpec>,
    ): Boolean {
        if (structureId.isBlank() || rulesDigest.size != 32) throw ContentMetadataException("Invalid structure")
        val revision = revisionRow(revisionId) ?: throw ContentMetadataException("Unknown revision $revisionId")
        if (revision.bookId != bookId) throw ContentMetadataException("Revision does not belong to book")
        if (revision.status != "committed") throw ContentMetadataException("Revision not committed")
        val sorted = chapters.sortedBy { it.ordinal }
        if (revision.length == 0L && sorted.isNotEmpty()) throw ContentMetadataException("Empty book must not have chapters")
        if (revision.length > 0L && sorted.isEmpty()) throw ContentMetadataException("Non-empty book needs chapters")
        var expectedStart = 0L
        for ((index, chapter) in sorted.withIndex()) {
            if (chapter.ordinal != index || chapter.chapterId.isBlank()) throw ContentMetadataException("Invalid chapter ordinal/id")
            if (chapter.start != expectedStart || chapter.end < chapter.start) throw ContentMetadataException("Chapters must be contiguous and ordered")
            if (chapter.headingStart < chapter.start || chapter.headingEnd > chapter.end || chapter.headingStart > chapter.headingEnd) {
                throw ContentMetadataException("Heading range outside chapter")
            }
            expectedStart = chapter.end
        }
        if (expectedStart != revision.length) throw ContentMetadataException("Chapters do not cover revision length")
        return transaction {
            if (structureRow(structureId) != null) throw ContentMetadataException("Duplicate structure $structureId")
            db.insertOrThrow(
                "structures", null,
                ContentValues().apply {
                    put("structure_id", structureId)
                    put("book_id", bookId)
                    put("revision_id", revisionId)
                    put("rules_digest", rulesDigest)
                    put("created_at", System.currentTimeMillis())
                },
            )
            for (chapter in sorted) {
                db.insertOrThrow(
                    "chapters", null,
                    ContentValues().apply {
                        put("structure_id", structureId)
                        put("chapter_id", chapter.chapterId)
                        put("start", chapter.start)
                        put("end", chapter.end)
                        put("heading_start", chapter.headingStart)
                        put("heading_end", chapter.headingEnd)
                        put("title", chapter.title)
                        put("kind", chapter.kind)
                        put("ordinal", chapter.ordinal)
                    },
                )
            }
            true
        }
    }

    /**
     * Compare-and-set root publish. expectedRevision == null only succeeds for a book that has
     * never published a root. Returns false when another publisher already advanced the root.
     */
    fun publishRoot(
        bookId: String,
        expectedRevision: String?,
        revisionId: String,
        structureId: String,
    ): Boolean = transaction {
        if (!bookExists(bookId)) throw ContentMetadataException("Unknown book $bookId")
        val current = bookSummary(bookId)!!.activeRevision
        if (current != expectedRevision) return@transaction false
        val revision = revisionRow(revisionId) ?: throw ContentMetadataException("Unknown revision $revisionId")
        if (revision.bookId != bookId || revision.status != "committed") throw ContentMetadataException("Revision not publishable")
        val structure = structureRow(structureId) ?: throw ContentMetadataException("Unknown structure $structureId")
        if (structure.bookId != bookId || structure.revisionId != revisionId) {
            throw ContentMetadataException("Structure and revision do not describe the same version")
        }
        validateStoredRevision(revisionId, bookId, revision.length)
        validateStoredStructure(structureId, revision.length)
        db.update(
            "books",
            ContentValues().apply {
                put("active_revision", revisionId)
                put("active_structure", structureId)
                put("import_state", "ready")
                put("updated_at", System.currentTimeMillis())
            },
            "book_id=? AND COALESCE(active_revision,'')=?",
            arrayOf(bookId, expectedRevision ?: ""),
        ) == 1
    }

    fun readRoot(bookId: String): PublishedRoot? = transaction {
        val summary = bookSummary(bookId) ?: return@transaction null
        val revisionId = summary.activeRevision ?: return@transaction null
        val structureId = summary.activeStructure ?: return@transaction null
        val revision = revisionRow(revisionId) ?: throw ContentMetadataException("Missing active revision $revisionId")
        if (revision.bookId != bookId || revision.status != "committed") throw ContentMetadataException("Invalid active revision")
        val structure = structureRow(structureId) ?: throw ContentMetadataException("Missing active structure $structureId")
        if (structure.bookId != bookId || structure.revisionId != revisionId) {
            throw ContentMetadataException("Reader-visible revision/structure mismatch")
        }
        validateStoredRevision(revisionId, bookId, revision.length)
        validateStoredStructure(structureId, revision.length)
        PublishedRoot(
            bookId = bookId,
            activeRevision = revisionId,
            activeStructure = structureId,
            revision = revision,
            structure = structure,
            pieces = pieceRows(revision.pieceRoot),
            chapters = chapterRows(structureId),
        )
    }

    internal fun readBookSummary(bookId: String): BookSummary? = bookSummary(bookId)

    /** S06: all book rows, used by the shelf binding to decide visibility from committed roots. */
    fun listBookSummaries(): List<BookSummary> =
        db.rawQuery(
            "SELECT book_id,active_revision,active_structure,source_digest,import_state FROM books ORDER BY book_id",
            null,
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(
                    BookSummary(
                        bookId = c.getString(0),
                        activeRevision = if (c.isNull(1)) null else c.getString(1),
                        activeStructure = if (c.isNull(2)) null else c.getString(2),
                        sourceDigest = c.getBlob(3),
                        importState = c.getString(4),
                    ),
                )
            }
        }

    override fun upsertImportDraft(draft: ImportDraftRecord): Boolean {
        if (draft.draftId.isBlank() || draft.bookId.isBlank() || draft.sourceDigest.size != 32 ||
            draft.sourceSize < 0L || draft.consumedBytes < 0L || draft.readableChars < 0L
        ) {
            throw ContentMetadataException("Invalid import draft ${draft.draftId}")
        }
        val values = ContentValues().apply {
            put("draft_id", draft.draftId)
            put("book_id", draft.bookId)
            put("source_digest", draft.sourceDigest)
            put("source_size", draft.sourceSize)
            put("consumed_bytes", draft.consumedBytes)
            put("readable_chars", draft.readableChars)
            put("file_id", draft.fileId)
            put("relative_path", draft.relativePath)
            put("stage", draft.stage.dbValue)
            put("updated_at", draft.updatedAt)
        }
        return runCatching {
            db.insertWithOnConflict("import_drafts", null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L
        }.getOrElse { throw ContentMetadataException("Cannot persist import draft ${draft.draftId}: ${it.message}") }
    }

    override fun readImportDraft(draftId: String): ImportDraftRecord? =
        db.rawQuery(
            "SELECT draft_id,book_id,source_digest,source_size,consumed_bytes,readable_chars," +
                "file_id,relative_path,stage,updated_at FROM import_drafts WHERE draft_id=?",
            arrayOf(draftId),
        ).use { c ->
            if (!c.moveToFirst()) null else importDraftFromRow(c)
        }

    override fun listImportDrafts(bookId: String?): List<ImportDraftRecord> {
        val query = "SELECT draft_id,book_id,source_digest,source_size,consumed_bytes,readable_chars," +
            "file_id,relative_path,stage,updated_at FROM import_drafts"
        val (sql, args) = if (bookId == null) {
            "$query ORDER BY updated_at DESC, draft_id" to null
        } else {
            "$query WHERE book_id=? ORDER BY updated_at DESC, draft_id" to arrayOf(bookId)
        }
        return db.rawQuery(sql, args).use { c ->
            buildList {
                while (c.moveToNext()) add(importDraftFromRow(c))
            }
        }
    }

    override fun deleteImportDraft(draftId: String): Boolean =
        db.delete("import_drafts", "draft_id=?", arrayOf(draftId)) > 0

    private fun importDraftFromRow(c: Cursor): ImportDraftRecord = ImportDraftRecord(
        draftId = c.getString(0),
        bookId = c.getString(1),
        sourceDigest = c.getBlob(2),
        sourceSize = c.getLong(3),
        consumedBytes = c.getLong(4),
        readableChars = c.getLong(5),
        fileId = c.getString(6),
        relativePath = c.getString(7),
        stage = importStageFromDb(c.getString(8)),
        updatedAt = c.getLong(9),
    )

    /**
     * I06 atomic import commit: file registration, revision, structure and CAS root switch
     * share one SQLite transaction, so an interruption leaves either the old root or the
     * complete new root. Callers must have fsynced and verified the referenced file first.
     */
    fun commitImportedBook(payload: ImportCommitPayload): Boolean {
        if (payload.fileDigest.size != 32 || payload.sourceDigest.size != 32 || payload.rulesDigest.size != 32) {
            throw ContentMetadataException("Invalid import digests")
        }
        if (payload.committedBytes < 0L || payload.length < 0L || payload.length > Int.MAX_VALUE.toLong() ||
            payload.checksumStart < 0L || payload.checksumLength < 0L ||
            payload.checksumStart > payload.committedBytes - payload.checksumLength
        ) {
            throw ContentMetadataException("Invalid import bounds")
        }
        if (payload.revisionId.isBlank() || payload.structureId.isBlank() || payload.fileId.isBlank()) {
            throw ContentMetadataException("Invalid import ids")
        }
        return transaction {
            val summary = bookSummary(payload.bookId) ?: throw ContentMetadataException("Unknown book ${payload.bookId}")
            if (summary.activeRevision == payload.revisionId && summary.activeStructure == payload.structureId) {
                return@transaction true
            }
            if (summary.activeRevision != payload.parentRevision) return@transaction false
            val registered = registerFile(
                ContentFileRegistration(
                    fileId = payload.fileId,
                    bookId = payload.bookId,
                    relativePath = payload.relativePath,
                    kind = "base",
                    format = "utf16le",
                    committedBytes = payload.committedBytes,
                    checksumStart = payload.checksumStart,
                    checksumLength = payload.checksumLength,
                    digest = payload.fileDigest,
                    status = "committed",
                ),
            )
            if (!registered) throw ContentMetadataException("Import file registration failed")
            val pieces = if (payload.length == 0L) {
                emptyList()
            } else {
                listOf(ContentPieceSpec(0L, payload.fileId, 0L, payload.length.toInt()))
            }
            if (!publishRevision(payload.revisionId, payload.bookId, payload.parentRevision, payload.length, pieces)) {
                throw ContentMetadataException("Import revision publish failed")
            }
            val chapters = if (payload.length == 0L) {
                emptyList()
            } else {
                listOf(
                    ChapterSpec(
                        chapterId = "${payload.revisionId}-c1",
                        start = 0L,
                        end = payload.length,
                        headingStart = 0L,
                        headingEnd = minOf(1L, payload.length),
                        title = payload.chapterTitle,
                        kind = "body",
                        ordinal = 0,
                    ),
                )
            }
            if (!publishStructure(payload.structureId, payload.bookId, payload.revisionId, payload.rulesDigest, chapters)) {
                throw ContentMetadataException("Import structure publish failed")
            }
            if (!publishRoot(payload.bookId, payload.parentRevision, payload.revisionId, payload.structureId)) {
                throw ContentMetadataException("Import root publish failed")
            }
            true
        }
    }

    /** C06: persists one complete structure draft separately from the active root. */
    fun saveStructureDraft(draft: StructureDraft, now: Long = System.currentTimeMillis()): Boolean {
        if (draft.draftId.isBlank() || draft.bookId.isBlank() || draft.revisionId.isBlank() ||
            draft.baseStructureId.isBlank() || draft.specDigest.size != 32
        ) {
            throw StructureDraftException("Invalid structure draft ${draft.draftId}")
        }
        val normalized = draft.normalized()
        StructureDraftPolicy.validateChapters(normalized.chapters)
        return transaction {
            val summary = bookSummary(normalized.bookId) ?: throw StructureDraftException("Unknown book ${normalized.bookId}")
            val revision = revisionRow(normalized.revisionId)
                ?: throw StructureDraftException("Unknown revision ${normalized.revisionId}")
            if (revision.bookId != normalized.bookId) {
                throw StructureDraftException("Draft revision does not belong to book ${normalized.bookId}")
            }
            if (normalized.chapters.isNotEmpty() && normalized.chapters.last().end > revision.length) {
                throw StructureDraftException("Draft chapters exceed revision length ${revision.length}")
            }
            val base = structureRow(normalized.baseStructureId)
                ?: throw StructureDraftException("Unknown base structure ${normalized.baseStructureId}")
            if (base.bookId != normalized.bookId || base.revisionId != normalized.revisionId) {
                throw StructureDraftException("Base structure does not describe revision ${normalized.revisionId}")
            }
            val existing = structureDraftRow(normalized.draftId)
            val createdAt = existing?.createdAt ?: now
            db.insertWithOnConflict(
                "structure_drafts",
                null,
                ContentValues().apply {
                    put("draft_id", normalized.draftId)
                    put("book_id", normalized.bookId)
                    put("revision_id", normalized.revisionId)
                    put("base_structure_id", normalized.baseStructureId)
                    put("spec_digest", normalized.specDigest)
                    put("state", StructureDraftState.Editing.dbValue)
                    put("created_at", createdAt)
                    put("updated_at", now)
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            db.delete("structure_draft_chapters", "draft_id=?", arrayOf(normalized.draftId))
            db.delete("structure_draft_mappings", "draft_id=?", arrayOf(normalized.draftId))
            for (chapter in normalized.chapters) {
                db.insertOrThrow(
                    "structure_draft_chapters",
                    null,
                    ContentValues().apply {
                        put("draft_id", normalized.draftId)
                        put("chapter_id", chapter.chapterId)
                        put("start", chapter.start)
                        put("end", chapter.end)
                        put("heading_start", chapter.headingStart)
                        put("heading_end", chapter.headingEnd)
                        put("title", chapter.title)
                        put("kind", chapter.kind)
                        put("ordinal", chapter.ordinal)
                    },
                )
            }
            var mappingOrdinal = 0
            for (split in normalized.splits) {
                db.insertOrThrow(
                    "structure_draft_mappings",
                    null,
                    ContentValues().apply {
                        put("draft_id", normalized.draftId)
                        put("ordinal", mappingOrdinal++)
                        put("kind", "split")
                        put("source_ids", StructureDraft.joinIds(listOf(split.sourceChapterId)))
                        put("result_ids", StructureDraft.joinIds(split.resultingChapterIds))
                    },
                )
            }
            for (merge in normalized.merges) {
                db.insertOrThrow(
                    "structure_draft_mappings",
                    null,
                    ContentValues().apply {
                        put("draft_id", normalized.draftId)
                        put("ordinal", mappingOrdinal++)
                        put("kind", "merge")
                        put("source_ids", StructureDraft.joinIds(merge.sourceChapterIds))
                        put("result_ids", StructureDraft.joinIds(listOf(merge.resultingChapterId)))
                    },
                )
            }
            true
        }
    }

    fun readStructureDraft(draftId: String): StructureDraftRecord? = transaction {
        val row = structureDraftRow(draftId) ?: return@transaction null
        val chapters = structureDraftChapters(draftId)
        val splits = ArrayList<DraftSplitMapping>()
        val merges = ArrayList<DraftMergeMapping>()
        db.rawQuery(
            "SELECT kind,source_ids,result_ids FROM structure_draft_mappings WHERE draft_id=? ORDER BY ordinal",
            arrayOf(draftId),
        ).use { c ->
            while (c.moveToNext()) {
                val kind = c.getString(0)
                val sources = StructureDraft.splitIds(c.getString(1))
                val results = StructureDraft.splitIds(c.getString(2))
                when (kind) {
                    "split" -> splits += DraftSplitMapping(sources.firstOrNull() ?: "", results)
                    "merge" -> merges += DraftMergeMapping(sources, results.firstOrNull() ?: "")
                }
            }
        }
        val draft = StructureDraft(
            draftId = row.draftId,
            bookId = row.bookId,
            revisionId = row.revisionId,
            baseStructureId = row.baseStructureId,
            specDigest = row.specDigest,
            chapters = chapters,
            splits = splits,
            merges = merges,
        )
        StructureDraftRecord(draft, row.state, row.createdAt, row.updatedAt)
    }

    fun listStructureDrafts(bookId: String): List<StructureDraftRecord> {
        val ids = db.rawQuery(
            "SELECT draft_id FROM structure_drafts WHERE book_id=? ORDER BY updated_at DESC, draft_id",
            arrayOf(bookId),
        ).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
        return ids.mapNotNull { readStructureDraft(it) }
    }

    /** Cancel/return a draft without touching the active root. */
    fun discardStructureDraft(draftId: String, now: Long = System.currentTimeMillis()): Boolean =
        db.update(
            "structure_drafts",
            ContentValues().apply {
                put("state", StructureDraftState.Discarded.dbValue)
                put("updated_at", now)
            },
            "draft_id=? AND state=?",
            arrayOf(draftId, StructureDraftState.Editing.dbValue),
        ) == 1

    /**
     * C06 commit: publishes the complete draft as a new structure and switches the active
     * structure in ONE transaction. Content files/revisions/digests are never touched; the
     * draft must match the current committed revision, base structure and spec digest.
     */
    fun commitStructureDraft(
        draftId: String,
        newStructureId: String,
        currentSpecDigest: ByteArray,
        now: Long = System.currentTimeMillis(),
    ): Boolean {
        if (newStructureId.isBlank() || currentSpecDigest.size != 32) {
            throw StructureDraftException("Invalid commit arguments")
        }
        return transaction {
            val record = readStructureDraft(draftId)
                ?: throw StructureDraftException("Unknown structure draft $draftId")
            if (record.state != StructureDraftState.Editing) {
                throw StaleStructureDraftException("Structure draft $draftId is ${record.state.dbValue}, not editable")
            }
            val draft = record.draft
            val summary = bookSummary(draft.bookId)
                ?: throw StaleStructureDraftException("Unknown book ${draft.bookId}")
            val stale = StructureDraftPolicy.staleReason(
                draft = draft,
                currentRevisionId = summary.activeRevision,
                currentStructureId = summary.activeStructure,
                currentSpecDigest = currentSpecDigest,
            )
            if (stale != null) throw StaleStructureDraftException(stale)
            val revision = revisionRow(draft.revisionId)
                ?: throw StaleStructureDraftException("Active revision ${draft.revisionId} is missing")
            if (revision.bookId != draft.bookId || revision.status != "committed") {
                throw StaleStructureDraftException("Revision ${draft.revisionId} is not committed")
            }
            StructureDraftPolicy.validateChapters(draft.chapters, revision.length)
            if (structureRow(newStructureId) != null) {
                throw ContentMetadataException("Duplicate structure $newStructureId")
            }
            db.insertOrThrow(
                "structures",
                null,
                ContentValues().apply {
                    put("structure_id", newStructureId)
                    put("book_id", draft.bookId)
                    put("revision_id", draft.revisionId)
                    put("rules_digest", draft.specDigest)
                    put("created_at", now)
                },
            )
            for (chapter in draft.chapters) {
                db.insertOrThrow(
                    "chapters",
                    null,
                    ContentValues().apply {
                        put("structure_id", newStructureId)
                        put("chapter_id", chapter.chapterId)
                        put("start", chapter.start)
                        put("end", chapter.end)
                        put("heading_start", chapter.headingStart)
                        put("heading_end", chapter.headingEnd)
                        put("title", chapter.title)
                        put("kind", chapter.kind)
                        put("ordinal", chapter.ordinal)
                    },
                )
            }
            val updated = db.update(
                "books",
                ContentValues().apply {
                    put("active_structure", newStructureId)
                    put("updated_at", now)
                },
                "book_id=? AND active_revision=? AND active_structure=?",
                arrayOf(draft.bookId, draft.revisionId, draft.baseStructureId),
            )
            if (updated != 1) throw StaleStructureDraftException("Active root changed concurrently")
            db.update(
                "structure_drafts",
                ContentValues().apply {
                    put("state", StructureDraftState.Committed.dbValue)
                    put("updated_at", now)
                },
                "draft_id=?",
                arrayOf(draftId),
            )
            true
        }
    }

    private data class StructureDraftRow(
        val draftId: String,
        val bookId: String,
        val revisionId: String,
        val baseStructureId: String,
        val specDigest: ByteArray,
        val state: StructureDraftState,
        val createdAt: Long,
        val updatedAt: Long,
    )

    private fun structureDraftRow(draftId: String): StructureDraftRow? =
        db.rawQuery(
            "SELECT draft_id,book_id,revision_id,base_structure_id,spec_digest,state,created_at,updated_at " +
                "FROM structure_drafts WHERE draft_id=?",
            arrayOf(draftId),
        ).use { c ->
            if (!c.moveToFirst()) null else StructureDraftRow(
                draftId = c.getString(0),
                bookId = c.getString(1),
                revisionId = c.getString(2),
                baseStructureId = c.getString(3),
                specDigest = c.getBlob(4),
                state = structureDraftStateFromDb(c.getString(5)),
                createdAt = c.getLong(6),
                updatedAt = c.getLong(7),
            )
        }

    private fun structureDraftChapters(draftId: String): List<StructureDraftChapter> =
        db.rawQuery(
            "SELECT chapter_id,start,end,heading_start,heading_end,title,kind,ordinal " +
                "FROM structure_draft_chapters WHERE draft_id=? ORDER BY ordinal",
            arrayOf(draftId),
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        StructureDraftChapter(
                            chapterId = c.getString(0),
                            start = c.getLong(1),
                            end = c.getLong(2),
                            headingStart = c.getLong(3),
                            headingEnd = c.getLong(4),
                            title = c.getString(5),
                            kind = c.getString(6),
                            ordinal = c.getInt(7),
                        ),
                    )
                }
            }
        }

    /**
     * S05: persists only the revision-bound anchor. Never touches content files, structures
     * or chapters. Returns false for a stale revision or a non-increasing write sequence.
     */
    fun saveReadingPosition(position: ContentReadingPosition): Boolean = transaction {
        val summary = bookSummary(position.bookId) ?: throw ContentMetadataException("Unknown book ${position.bookId}")
        if (!PositionWritePolicy.acceptsRevision(position.revisionId, summary.activeRevision)) {
            return@transaction false
        }
        val revision = revisionRow(position.revisionId) ?: return@transaction false
        if (revision.bookId != position.bookId || revision.status != "committed") return@transaction false
        if (!PositionWritePolicy.anchorFits(position.utf16, revision.length)) {
            throw ContentMetadataException(
                "Reading position ${position.utf16} outside revision length ${revision.length}",
            )
        }
        val existing = readingPositionRow(position.bookId)
        if (!PositionWritePolicy.acceptsSequence(existing?.writeSequence, position.writeSequence)) {
            return@transaction false
        }
        val updatedAt = if (position.updatedAt > 0L) position.updatedAt else System.currentTimeMillis()
        val values = ContentValues().apply {
            put("book_id", position.bookId)
            put("revision_id", position.revisionId)
            put("utf16", position.utf16)
            put("affinity", affinityToDb(position.affinity))
            put("context", position.context)
            put("write_sequence", position.writeSequence)
            put("updated_at", updatedAt)
        }
        if (existing == null) {
            db.insertOrThrow("reading_positions", null, values)
            true
        } else {
            // Parent-sequence CAS: an older writer that lost the race cannot replace a newer save.
            db.update(
                "reading_positions",
                values,
                "book_id=? AND write_sequence=?",
                arrayOf(position.bookId, existing.writeSequence.toString()),
            ) == 1
        }
    }

    fun readReadingPosition(bookId: String): ContentReadingPosition? = readingPositionRow(bookId)

    /**
     * S05: adds a bookmark association bound to a committed revision of the same book.
     * Returns false only when the same bookmark id already exists.
     */
    fun addBookmark(bookmark: ContentBookmark): Boolean = transaction {
        if (!bookExists(bookmark.bookId)) throw ContentMetadataException("Unknown book ${bookmark.bookId}")
        val revision = revisionRow(bookmark.revisionId)
            ?: throw ContentMetadataException("Unknown revision ${bookmark.revisionId}")
        if (revision.bookId != bookmark.bookId || revision.status != "committed") {
            throw ContentMetadataException("Bookmark revision does not belong to a committed book revision")
        }
        if (!PositionWritePolicy.anchorFits(bookmark.utf16, revision.length)) {
            throw ContentMetadataException(
                "Bookmark offset ${bookmark.utf16} outside revision length ${revision.length}",
            )
        }
        if (bookmarkRow(bookmark.bookmarkId) != null) return@transaction false
        val now = System.currentTimeMillis()
        val createdAt = if (bookmark.createdAt > 0L) bookmark.createdAt else now
        val updatedAt = if (bookmark.updatedAt > 0L) bookmark.updatedAt else createdAt
        db.insertOrThrow(
            "bookmarks",
            null,
            ContentValues().apply {
                put("bookmark_id", bookmark.bookmarkId)
                put("book_id", bookmark.bookId)
                put("revision_id", bookmark.revisionId)
                put("utf16", bookmark.utf16)
                put("affinity", affinityToDb(bookmark.affinity))
                put("context", bookmark.context)
                put("label", bookmark.label)
                put("created_at", createdAt)
                put("updated_at", updatedAt)
                put("write_sequence", bookmark.writeSequence)
            },
        )
        true
    }

    fun readBookmark(bookmarkId: String): ContentBookmark? = bookmarkRow(bookmarkId)

    fun listBookmarks(bookId: String): List<ContentBookmark> =
        db.rawQuery(
            "SELECT bookmark_id,book_id,revision_id,utf16,affinity,context,label,created_at,updated_at,write_sequence " +
                "FROM bookmarks WHERE book_id=? ORDER BY created_at, bookmark_id",
            arrayOf(bookId),
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(bookmarkFromRow(c))
            }
        }

    /** Removing a bookmark changes only the bookmark table, never content or position. */
    fun deleteBookmark(bookmarkId: String): Boolean =
        db.delete("bookmarks", "bookmark_id=?", arrayOf(bookmarkId)) > 0

    private fun validateStoredRevision(revisionId: String, bookId: String, length: Long) {
        val revision = revisionRow(revisionId) ?: throw ContentMetadataException("Missing revision")
        val pieces = pieceRows(revision.pieceRoot)
        var cursor = 0L
        for (piece in pieces) {
            if (piece.logicalStart != cursor || piece.charCount <= 0) throw ContentMetadataException("Stored pieces not contiguous")
            val file = fileRow(piece.fileId) ?: throw ContentMetadataException("Missing file ${piece.fileId}")
            if (file.bookId != bookId || file.status != "committed" || file.format != "utf16le") {
                throw ContentMetadataException("Referenced file is not committed/private to this book")
            }
            val endChar = piece.fileCharStart + piece.charCount.toLong()
            if (piece.fileCharStart < 0L || endChar > file.committedBytes / 2L) {
                throw ContentMetadataException("Piece references beyond committed file tail")
            }
            cursor += piece.charCount.toLong()
        }
        if (cursor != length) throw ContentMetadataException("Stored pieces do not cover revision length")
    }

    private fun validateStoredStructure(structureId: String, revisionLength: Long) {
        val chapters = chapterRows(structureId)
        if (revisionLength == 0L) {
            if (chapters.isNotEmpty()) throw ContentMetadataException("Empty book has chapters")
            return
        }
        if (chapters.isEmpty()) throw ContentMetadataException("Non-empty book has no chapters")
        var expectedStart = 0L
        for ((index, chapter) in chapters.withIndex()) {
            if (chapter.ordinal != index || chapter.start != expectedStart || chapter.end < chapter.start) {
                throw ContentMetadataException("Stored chapters not contiguous")
            }
            if (chapter.headingStart < chapter.start || chapter.headingEnd > chapter.end) {
                throw ContentMetadataException("Stored heading outside chapter")
            }
            expectedStart = chapter.end
        }
        if (expectedStart != revisionLength) throw ContentMetadataException("Stored chapters do not cover revision length")
    }

    private fun validatePieceFile(piece: ContentPieceSpec, bookId: String) {
        val file = fileRow(piece.fileId) ?: throw ContentMetadataException("Unknown file ${piece.fileId}")
        if (file.bookId != bookId || file.status != "committed" || file.format != "utf16le") {
            throw ContentMetadataException("Piece file must be committed UTF-16LE in the same book")
        }
        val endChar = piece.fileCharStart + piece.charCount.toLong()
        if (piece.fileCharStart < 0L || endChar > file.committedBytes / 2L) {
            throw ContentMetadataException("Piece references beyond committed file tail")
        }
    }

    private fun bookExists(bookId: String): Boolean =
        db.rawQuery("SELECT 1 FROM books WHERE book_id=?", arrayOf(bookId)).use { it.moveToFirst() }

    private fun bookSummary(bookId: String): BookSummary? =
        db.rawQuery(
            "SELECT book_id,active_revision,active_structure,source_digest,import_state FROM books WHERE book_id=?",
            arrayOf(bookId),
        ).use { c ->
            if (!c.moveToFirst()) null else BookSummary(
                bookId = c.getString(0),
                activeRevision = if (c.isNull(1)) null else c.getString(1),
                activeStructure = if (c.isNull(2)) null else c.getString(2),
                sourceDigest = c.getBlob(3),
                importState = c.getString(4),
            )
        }

    private fun revisionRow(revisionId: String): RevisionRecord? =
        db.rawQuery(
            "SELECT revision_id,book_id,parent_revision,piece_root,length,status FROM content_revisions WHERE revision_id=?",
            arrayOf(revisionId),
        ).use { c ->
            if (!c.moveToFirst()) null else RevisionRecord(
                revisionId = c.getString(0),
                bookId = c.getString(1),
                parentRevision = if (c.isNull(2)) null else c.getString(2),
                pieceRoot = c.getString(3),
                length = c.getLong(4),
                status = c.getString(5),
            )
        }

    private fun structureRow(structureId: String): StructureRecord? =
        db.rawQuery(
            "SELECT structure_id,book_id,revision_id,rules_digest FROM structures WHERE structure_id=?",
            arrayOf(structureId),
        ).use { c ->
            if (!c.moveToFirst()) null else StructureRecord(
                structureId = c.getString(0),
                bookId = c.getString(1),
                revisionId = c.getString(2),
                rulesDigest = c.getBlob(3),
            )
        }

    private fun fileRow(fileId: String): ContentFileRecord? =
        db.rawQuery(
            "SELECT file_id,book_id,relative_path,kind,format,committed_bytes,checksum_start,checksum_length,digest,status FROM content_files WHERE file_id=?",
            arrayOf(fileId),
        ).use { c ->
            if (!c.moveToFirst()) null else ContentFileRecord(
                fileId = c.getString(0),
                bookId = c.getString(1),
                relativePath = c.getString(2),
                kind = c.getString(3),
                format = c.getString(4),
                committedBytes = c.getLong(5),
                checksumStart = c.getLong(6),
                checksumLength = c.getLong(7),
                digest = c.getBlob(8),
                status = c.getString(9),
            )
        }

    private fun pieceRows(pieceRoot: String): List<ContentPieceRecord> =
        db.rawQuery(
            "SELECT logical_start,file_id,file_char_start,char_count FROM content_pieces WHERE piece_root=? ORDER BY logical_start",
            arrayOf(pieceRoot),
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(
                    ContentPieceRecord(c.getLong(0), c.getString(1), c.getLong(2), c.getInt(3)),
                )
            }
        }

    private fun chapterRows(structureId: String): List<ChapterRecord> =
        db.rawQuery(
            "SELECT chapter_id,start,end,heading_start,heading_end,title,kind,ordinal FROM chapters WHERE structure_id=? ORDER BY ordinal",
            arrayOf(structureId),
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(
                    ChapterRecord(
                        chapterId = c.getString(0), start = c.getLong(1), end = c.getLong(2),
                        headingStart = c.getLong(3), headingEnd = c.getLong(4),
                        title = c.getString(5), kind = c.getString(6), ordinal = c.getInt(7),
                    ),
                )
            }
        }

    private fun readingPositionRow(bookId: String): ContentReadingPosition? =
        db.rawQuery(
            "SELECT book_id,revision_id,utf16,affinity,context,write_sequence,updated_at " +
                "FROM reading_positions WHERE book_id=?",
            arrayOf(bookId),
        ).use { c ->
            if (!c.moveToFirst()) null else ContentReadingPosition(
                bookId = c.getString(0),
                revisionId = c.getString(1),
                utf16 = c.getLong(2),
                affinity = affinityFromDb(c.getString(3)),
                context = c.getString(4),
                writeSequence = c.getLong(5),
                updatedAt = c.getLong(6),
            )
        }

    private fun bookmarkRow(bookmarkId: String): ContentBookmark? =
        db.rawQuery(
            "SELECT bookmark_id,book_id,revision_id,utf16,affinity,context,label,created_at,updated_at,write_sequence " +
                "FROM bookmarks WHERE bookmark_id=?",
            arrayOf(bookmarkId),
        ).use { c ->
            if (!c.moveToFirst()) null else bookmarkFromRow(c)
        }

    private fun bookmarkFromRow(c: Cursor): ContentBookmark = ContentBookmark(
        bookmarkId = c.getString(0),
        bookId = c.getString(1),
        revisionId = c.getString(2),
        utf16 = c.getLong(3),
        affinity = affinityFromDb(c.getString(4)),
        context = c.getString(5),
        label = c.getString(6),
        createdAt = c.getLong(7),
        updatedAt = c.getLong(8),
        writeSequence = c.getLong(9),
    )

    private fun affinityToDb(value: AnchorAffinity): String = when (value) {
        AnchorAffinity.Before -> "before"
        AnchorAffinity.After -> "after"
    }

    private fun affinityFromDb(value: String): AnchorAffinity = when (value) {
        "before" -> AnchorAffinity.Before
        "after" -> AnchorAffinity.After
        else -> throw ContentMetadataException("Unknown stored anchor affinity: $value")
    }

    private inline fun <T> transaction(block: () -> T): T {
        if (db.inTransaction()) return block()
        db.beginTransaction()
        try {
            val result = block()
            db.setTransactionSuccessful()
            return result
        } catch (error: SQLiteException) {
            throw ContentMetadataException("SQLite metadata failure: ${error.message}")
        } finally {
            db.endTransaction()
        }
    }

    override fun close() {
        db.close()
    }
}
