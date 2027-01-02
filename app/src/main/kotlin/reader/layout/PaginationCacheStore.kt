package reader.layout

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale

/** Full cache identity: never shorten this to a 32-bit hash for lookup/validation. */
data class PageCacheKey(
    val bookId: String,
    val textRevision: String,
    val structureRevision: String,
    val layoutKey: String,
)

data class ChapterBoundary(
    val chapterId: String,
    val order: Int,
    val sourceStart: Int,
    val sourceEndExclusive: Int,
)

data class PageCacheEntry(
    val boundary: ChapterBoundary,
    val pageCount: Long,
    val shardFile: String,
    val shardSha256: String,
    val complete: Boolean = true,
)

data class PageCacheManifest(
    val formatVersion: Int,
    val key: PageCacheKey,
    val boundaries: List<ChapterBoundary>,
    val entries: Map<String, PageCacheEntry>,
    val checkpoints: Map<String, List<String>>,
    val checksum: String,
) {
    /** Only a manifest with every chapter complete and no missing entries may claim a whole exact cache. */
    val wholeBookExact: Boolean
        get() = boundaries.isNotEmpty() && boundaries.all { entries[it.chapterId]?.complete == true } &&
            entries.size == boundaries.size

    val completedChapterIds: Set<String> get() = entries.keys.toSet()
}

sealed class ManifestLoad {
    data class Ready(val manifest: PageCacheManifest) : ManifestLoad()
    data class KeyMismatch(val reason: String) : ManifestLoad()
    data class Corrupt(val reason: String) : ManifestLoad()
    data object Missing : ManifestLoad()
}

sealed class ChapterStoreResult {
    data class Published(val manifestChecksum: String, val shardBytes: Int) : ChapterStoreResult()
    data class Rejected(val reason: String) : ChapterStoreResult()
}

sealed class ChapterCacheLoad {
    data class Hit(
        val chapterId: String,
        val boundary: ChapterBoundary,
        val pageCount: Long,
        val checkpoints: List<PageCheckpoint>,
        val shardSha256: String,
    ) : ChapterCacheLoad()

    data class Missing(val reason: String) : ChapterCacheLoad()
    data class Corrupt(val reason: String, val invalidated: Boolean) : ChapterCacheLoad()
}

/**
 * H07 persistent pagination cache store (cache directory only; never the book, revisions,
 * bookmarks or checkpoints as authoritative data).
 *
 * Directory identity is derived from the full [PageCacheKey]; the manifest repeats every key
 * field and its own SHA-256. A chapter shard is written to a temp file, fsynced and atomically
 * moved, then a new manifest is written atomically and only then becomes visible. A shard
 * without a manifest entry (crash before publish) is never reported as exact. A partially
 * complete manifest reports `wholeBookExact=false`. A corrupt shard is invalidated on its own
 * while other chapters remain usable; deleting the whole cache directory leaves book data,
 * revisions and bookmarks untouched; recomputation from the source equals the cached page
 * counts chapter by chapter.
 */
class PaginationCacheStore(private val rootDir: File) {
    init {
        require(rootDir.isDirectory || rootDir.mkdirs()) { "cannot create cache root ${rootDir.absolutePath}" }
    }

    @Synchronized
    fun manifestLoad(key: PageCacheKey): ManifestLoad {
        val manifestFile = manifestFile(key)
        if (!manifestFile.isFile) return ManifestLoad.Missing
        val bytes = try {
            manifestFile.readBytes()
        } catch (e: Exception) {
            return ManifestLoad.Corrupt("cannot read manifest: ${e.message}")
        }
        val parsed = parseManifest(bytes) ?: return ManifestLoad.Corrupt("malformed/checksum-invalid manifest")
        if (parsed.formatVersion != FORMAT_VERSION) {
            return ManifestLoad.Corrupt("unsupported cache format version ${parsed.formatVersion}")
        }
        if (parsed.key != key) {
            return ManifestLoad.KeyMismatch("manifest key ${parsed.key} does not match requested $key")
        }
        return ManifestLoad.Ready(parsed)
    }

    @Synchronized
    fun storeChapter(
        key: PageCacheKey,
        boundaries: List<ChapterBoundary>,
        chapterId: String,
        pageCount: Long,
        checkpoints: List<PageCheckpoint> = emptyList(),
    ): ChapterStoreResult {
        if (pageCount < 0) return ChapterStoreResult.Rejected("pageCount must not be negative")
        if (boundaries.isEmpty()) return ChapterStoreResult.Rejected("boundaries must not be empty")
        if (boundaries.map { it.chapterId }.distinct().size != boundaries.size ||
            boundaries.map { it.order }.distinct().size != boundaries.size
        ) {
            return ChapterStoreResult.Rejected("duplicate chapter id/order in boundaries")
        }
        val boundary = boundaries.firstOrNull { it.chapterId == chapterId }
            ?: return ChapterStoreResult.Rejected("chapter $chapterId not in boundaries")
        if (boundary.sourceEndExclusive < boundary.sourceStart) return ChapterStoreResult.Rejected("reversed boundary")
        val sortedBoundaries = boundaries.sortedBy { it.order }
        val encodedCheckpoints = try {
            checkpoints.map { CheckpointCodec.encode(it) }
        } catch (e: Exception) {
            return ChapterStoreResult.Rejected("checkpoint cannot be encoded: ${e.message}")
        }
        var manifest = when (val loaded = manifestLoad(key)) {
            is ManifestLoad.Ready -> {
                if (loaded.manifest.boundaries != sortedBoundaries) {
                    invalidateAll(key) // structure boundaries changed: the old cache is not reusable
                    null
                } else {
                    loaded.manifest
                }
            }
            is ManifestLoad.Corrupt, is ManifestLoad.KeyMismatch -> {
                invalidateAll(key)
                null
            }
            ManifestLoad.Missing -> null
        }
        val shardFile = shardFile(key, chapterId)
        val shardBytes = buildShard(boundary, pageCount, encodedCheckpoints).toByteArray(Charsets.UTF_8)
        val shardSha = sha256Hex(shardBytes)
        try {
            writeAtomic(shardFile, shardBytes)
        } catch (e: Exception) {
            return ChapterStoreResult.Rejected("cannot publish chapter shard: ${e.message}")
        }
        val newEntry = PageCacheEntry(boundary, pageCount, shardFile.name, shardSha, complete = true)
        val existing = manifest
        val entries = LinkedHashMap<String, PageCacheEntry>()
        existing?.entries?.let { entries.putAll(it) }
        entries[chapterId] = newEntry
        val allCheckpoints = LinkedHashMap<String, List<String>>()
        existing?.checkpoints?.let { allCheckpoints.putAll(it) }
        allCheckpoints[chapterId] = encodedCheckpoints
        val updated = PageCacheManifest(
            formatVersion = FORMAT_VERSION,
            key = key,
            boundaries = sortedBoundaries,
            entries = entries,
            checkpoints = allCheckpoints,
            checksum = "",
        )
        val bytes = serializeManifest(updated)
        val manifestFile = manifestFile(key)
        return try {
            writeAtomic(manifestFile, bytes)
            val checksum = sha256Hex(bytes)
            ChapterStoreResult.Published(checksum, shardBytes.size)
        } catch (e: Exception) {
            // The old manifest is untouched; the new shard is an unreferenced orphan. Remove it
            // so the old completed ranges remain the only visible state.
            runCatching { shardFile.delete() }
            ChapterStoreResult.Rejected("cannot publish manifest: ${e.message}")
        }
    }

    /** Write a shard without publishing a manifest entry (simulates kill between shard and manifest). */
    @Synchronized
    fun writeShardOnlyForTest(
        key: PageCacheKey,
        boundary: ChapterBoundary,
        pageCount: Long,
        checkpoints: List<PageCheckpoint> = emptyList(),
    ): File {
        val encoded = checkpoints.map { CheckpointCodec.encode(it) }
        val bytes = buildShard(boundary, pageCount, encoded).toByteArray(Charsets.UTF_8)
        val file = shardFile(key, boundary.chapterId)
        writeAtomic(file, bytes)
        return file
    }

    @Synchronized
    fun loadChapter(key: PageCacheKey, chapterId: String): ChapterCacheLoad {
        val manifest = when (val loaded = manifestLoad(key)) {
            is ManifestLoad.Ready -> loaded.manifest
            ManifestLoad.Missing -> return ChapterCacheLoad.Missing("no cache manifest")
            is ManifestLoad.KeyMismatch -> return ChapterCacheLoad.Corrupt("key mismatch: ${loaded.reason}", false)
            is ManifestLoad.Corrupt -> return ChapterCacheLoad.Corrupt("manifest corrupt: ${loaded.reason}", false)
        }
        val entry = manifest.entries[chapterId]
            ?: return ChapterCacheLoad.Missing("chapter $chapterId is not in completed ranges")
        val shard = File(keyDirectory(key), entry.shardFile)
        if (!shard.isFile) {
            invalidateChapter(key, chapterId)
            return ChapterCacheLoad.Corrupt("shard missing for $chapterId", true)
        }
        val bytes = try {
            shard.readBytes()
        } catch (e: Exception) {
            invalidateChapter(key, chapterId)
            return ChapterCacheLoad.Corrupt("cannot read shard: ${e.message}", true)
        }
        if (sha256Hex(bytes) != entry.shardSha256) {
            invalidateChapter(key, chapterId)
            return ChapterCacheLoad.Corrupt("shard checksum mismatch for $chapterId", true)
        }
        val parsed = try {
            parseShard(bytes, encodedCheckpoints = manifest.checkpoints[chapterId] ?: emptyList())
        } catch (e: Exception) {
            invalidateChapter(key, chapterId)
            return ChapterCacheLoad.Corrupt("malformed shard for $chapterId: ${e.message}", true)
        }
        if (parsed.boundary != entry.boundary || parsed.pageCount != entry.pageCount) {
            invalidateChapter(key, chapterId)
            return ChapterCacheLoad.Corrupt("shard metadata does not match manifest entry for $chapterId", true)
        }
        return ChapterCacheLoad.Hit(chapterId, parsed.boundary, parsed.pageCount, parsed.checkpoints, entry.shardSha256)
    }

    @Synchronized
    fun invalidateChapter(key: PageCacheKey, chapterId: String): Boolean {
        val manifest = (manifestLoad(key) as? ManifestLoad.Ready)?.manifest ?: return false
        val entry = manifest.entries[chapterId] ?: return false
        runCatching { File(keyDirectory(key), entry.shardFile).delete() }
        val entries = LinkedHashMap(manifest.entries)
        entries.remove(chapterId)
        val checkpoints = LinkedHashMap(manifest.checkpoints)
        checkpoints.remove(chapterId)
        val updated = manifest.copy(entries = entries, checkpoints = checkpoints)
        return try {
            writeAtomic(manifestFile(key), serializeManifest(updated))
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Delete only this cache key's directory; book files outside it are never touched. */
    @Synchronized
    fun invalidateAll(key: PageCacheKey): Boolean {
        val dir = keyDirectory(key)
        if (!dir.exists()) return false
        return dir.deleteRecursively()
    }

    /** Remove orphan/temporary files in the key directory without touching published shards. */
    @Synchronized
    fun cleanupTempFiles(key: PageCacheKey): Int {
        val dir = keyDirectory(key)
        if (!dir.isDirectory) return 0
        var removed = 0
        dir.listFiles()?.forEach { f ->
            if (f.isFile && (f.name.endsWith(".tmp") || f.name.endsWith(".shard.tmp"))) {
                if (f.delete()) removed++
            }
        }
        return removed
    }

    fun keyDirectory(key: PageCacheKey): File = File(rootDir, sha256Hex(keyMaterial(key).toByteArray(Charsets.UTF_8)).take(32))
    fun manifestFile(key: PageCacheKey): File = File(keyDirectory(key), MANIFEST_FILE)
    fun shardFile(key: PageCacheKey, chapterId: String): File =
        File(keyDirectory(key), "chapter-${sha256Hex(chapterId.toByteArray(Charsets.UTF_8)).take(16)}.dat")

    /** Diagnostic/test hook: replace a published shard with arbitrary bytes. */
    fun injectCorruptShardForTest(key: PageCacheKey, chapterId: String, bytes: ByteArray) {
        val file = shardFile(key, chapterId)
        if (file.parentFile?.isDirectory == true) file.writeBytes(bytes)
    }

    private data class ParsedShard(
        val boundary: ChapterBoundary,
        val pageCount: Long,
        val checkpoints: List<PageCheckpoint>,
    )

    private fun buildShard(boundary: ChapterBoundary, pageCount: Long, encodedCheckpoints: List<String>): String = buildString {
        appendLine(SHARD_HEADER)
        appendLine(hex(boundary.chapterId))
        appendLine(boundary.order)
        appendLine(boundary.sourceStart)
        appendLine(boundary.sourceEndExclusive)
        appendLine(pageCount)
        appendLine(encodedCheckpoints.size)
        for (cp in encodedCheckpoints) appendLine(hex(cp))
    }

    private fun parseShard(bytes: ByteArray, encodedCheckpoints: List<String>): ParsedShard {
        val text = String(bytes, Charsets.UTF_8)
        val lines = text.split("\n").filter { it.isNotEmpty() }
        require(lines.isNotEmpty() && lines[0] == SHARD_HEADER) { "bad shard header" }
        require(lines.size >= 7) { "short shard" }
        val chapterId = unhex(lines[1])
        val order = lines[2].toInt()
        val start = lines[3].toInt()
        val end = lines[4].toInt()
        val pageCount = lines[5].toLong()
        val cpCount = lines[6].toInt()
        require(cpCount == encodedCheckpoints.size) { "checkpoint count mismatch" }
        val checkpoints = ArrayList<PageCheckpoint>(cpCount)
        for (i in 0 until cpCount) {
            val line = lines.getOrNull(7 + i) ?: error("missing shard checkpoint line")
            val decoded = CheckpointCodec.decode(unhex(line))
            require(decoded.version == CheckpointCodec.FORMAT_VERSION) { "stale checkpoint version" }
            // The shard checkpoints must be the ones referenced by the manifest entry.
            require(decoded == CheckpointCodec.decode(encodedCheckpoints[i])) { "checkpoint digest mismatch" }
            checkpoints += decoded
        }
        return ParsedShard(ChapterBoundary(chapterId, order, start, end), pageCount, checkpoints)
    }

    private fun serializeManifest(m: PageCacheManifest): ByteArray {
        val body = buildString {
            appendLine("key=${hex(m.key.bookId)}|${hex(m.key.textRevision)}|${hex(m.key.structureRevision)}|${hex(m.key.layoutKey)}")
            for (b in m.boundaries.sortedBy { it.order }) {
                appendLine("boundary=${b.order}|${hex(b.chapterId)}|${b.sourceStart}|${b.sourceEndExclusive}")
            }
            for ((id, e) in m.entries) {
                appendLine(
                    "entry=${e.boundary.order}|${hex(id)}|${e.pageCount}|${e.shardFile}|" +
                        "${e.shardSha256}|${if (e.complete) 1 else 0}",
                )
            }
            for ((id, list) in m.checkpoints) {
                for (cp in list) appendLine("checkpoint=${hex(id)}|${hex(cp)}")
            }
        }
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val checksum = sha256Hex(bodyBytes)
        return ("$MANIFEST_HEADER\n" + body + "checksum=$checksum\n").toByteArray(Charsets.UTF_8)
    }

    private fun parseManifest(bytes: ByteArray): PageCacheManifest? {
        val text = String(bytes, Charsets.UTF_8)
        val lines = text.split("\n").filter { it.isNotEmpty() }
        if (lines.size < 3 || lines.first() != MANIFEST_HEADER) return null
        val checksumLine = lines.last()
        if (!checksumLine.startsWith("checksum=")) return null
        val expectedChecksum = checksumLine.removePrefix("checksum=")
        val body = lines.drop(1).dropLast(1).joinToString("\n") + "\n"
        if (sha256Hex(body.toByteArray(Charsets.UTF_8)) != expectedChecksum) return null
        var key: PageCacheKey? = null
        val boundaries = ArrayList<ChapterBoundary>()
        val entries = LinkedHashMap<String, PageCacheEntry>()
        val checkpoints = LinkedHashMap<String, MutableList<String>>()
        for (line in lines.drop(1).dropLast(1)) {
            when {
                line.startsWith("key=") -> {
                    val f = line.removePrefix("key=").split("|")
                    if (f.size != 4) return null
                    key = PageCacheKey(unhex(f[0]), unhex(f[1]), unhex(f[2]), unhex(f[3]))
                }
                line.startsWith("boundary=") -> {
                    val f = line.removePrefix("boundary=").split("|")
                    if (f.size != 4) return null
                    boundaries += ChapterBoundary(unhex(f[1]), f[0].toInt(), f[2].toInt(), f[3].toInt())
                }
                line.startsWith("entry=") -> {
                    val f = line.removePrefix("entry=").split("|")
                    if (f.size != 6) return null
                    val id = unhex(f[1])
                    val boundary = boundaries.firstOrNull { it.chapterId == id }
                        ?: ChapterBoundary(id, f[0].toInt(), 0, 0)
                    entries[id] = PageCacheEntry(boundary, f[2].toLong(), f[3], f[4], f[5] == "1")
                }
                line.startsWith("checkpoint=") -> {
                    val f = line.removePrefix("checkpoint=").split("|")
                    if (f.size != 2) return null
                    checkpoints.getOrPut(unhex(f[0])) { ArrayList() } += unhex(f[1])
                }
                else -> return null
            }
        }
        return PageCacheManifest(
            formatVersion = MANIFEST_VERSION,
            key = key ?: return null,
            boundaries = boundaries,
            entries = entries,
            checkpoints = checkpoints.mapValues { it.value.toList() },
            checksum = expectedChecksum,
        )
    }

    private fun writeAtomic(target: File, bytes: ByteArray) {
        val parent = target.parentFile ?: error("target has no parent")
        if (!parent.exists()) require(parent.mkdirs()) { "cannot create ${parent.absolutePath}" }
        val tmp = File(parent, target.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }
        try {
            Files.move(
                tmp.toPath(), target.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: Exception) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun keyMaterial(key: PageCacheKey): String =
        "$MANIFEST_VERSION|${key.bookId}|${key.textRevision}|${key.structureRevision}|${key.layoutKey}"

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return buildString(digest.size * 2) {
            for (b in digest) append(String.format(Locale.ROOT, "%02x", b.toInt() and 0xFF))
        }
    }

    private fun hex(text: String): String = buildString(text.length * 4) {
        for (ch in text) {
            val v = ch.code
            append(HEX[(v ushr 12) and 0xF])
            append(HEX[(v ushr 8) and 0xF])
            append(HEX[(v ushr 4) and 0xF])
            append(HEX[v and 0xF])
        }
    }

    private fun unhex(text: String): String {
        require(text.length % 4 == 0) { "bad hex string" }
        return buildString(text.length / 4) {
            var i = 0
            while (i < text.length) {
                var v = 0
                for (k in 0 until 4) {
                    val d = Character.digit(text[i + k], 16)
                    require(d >= 0) { "bad hex digit" }
                    v = (v shl 4) or d
                }
                append(v.toChar())
                i += 4
            }
        }
    }

    companion object {
        const val FORMAT_VERSION: Int = 1
        const val MANIFEST_VERSION: Int = 1
        const val MANIFEST_FILE: String = "manifest.txt"
        const val MANIFEST_HEADER: String = "PAGECACHE1"
        const val SHARD_HEADER: String = "PAGES1"
        private const val HEX = "0123456789abcdef"
    }
}
