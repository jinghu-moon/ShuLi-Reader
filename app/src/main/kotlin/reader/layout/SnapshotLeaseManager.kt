package reader.layout

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap

/**
 * S04: lease/pin manager for immutable content snapshots.
 *
 * Active readers pin an entry by reference count. LRU eviction only closes idle entries;
 * delete/replace requests return false while a lease is pinned. Close/release is idempotent.
 */
internal class SnapshotLeaseManager<K, V : Closeable>(
    private val maxIdleEntries: Int = 4,
    private val closer: (V) -> Unit = { it.close() },
) : Closeable {
    internal class Entry<V>(val value: V, var refs: Int = 0, var closed: Boolean = false)

    private val lock = Any()
    private val entries = LinkedHashMap<K, Entry<V>>()
    private var managerClosed = false

    inner class Lease internal constructor(
        private val key: K,
        val value: V,
        private val entry: Entry<V>,
    ) : Closeable {
        private var released = false

        override fun close() {
            if (released) return
            released = true
            release(key, entry)
        }
    }

    fun acquire(key: K, opener: () -> V): Lease = synchronized(lock) {
        check(!managerClosed) { "SnapshotLeaseManager is closed" }
        val existing = entries.remove(key)
        val entry: Entry<V>
        if (existing != null) {
            entry = existing
        } else {
            entry = Entry(opener())
        }
        entry.refs += 1
        entries[key] = entry
        trimIdleLocked()
        Lease(key, entry.value, entry)
    }

    /** Removes and closes an idle entry; returns false while any lease pins it. */
    fun delete(key: K): Boolean = synchronized(lock) {
        val entry = entries[key] ?: return@synchronized true
        if (entry.refs > 0) return@synchronized false
        entries.remove(key)
        closeEntryLocked(entry)
        true
    }

    fun activeCount(key: K): Int = synchronized(lock) { entries[key]?.refs ?: 0 }
    fun liveCount(): Int = synchronized(lock) { entries.size }
    fun idleCount(): Int = synchronized(lock) { entries.values.count { it.refs == 0 } }

    /** Drop idle entries beyond capacity, least-recently used first. Never evicts pinned ones. */
    fun trimIdle(now: Long = System.nanoTime()): Int = synchronized(lock) { trimIdleLocked() }

    private fun trimIdleLocked(): Int {
        var evicted = 0
        while (entries.size > maxIdleEntries) {
            var victimKey: K? = null
            var victim: Entry<V>? = null
            for ((key, entry) in entries) {
                if (entry.refs == 0) {
                    victimKey = key
                    victim = entry
                    break
                }
            }
            if (victimKey == null || victim == null) break
            entries.remove(victimKey)
            closeEntryLocked(victim)
            evicted += 1
        }
        return evicted
    }

    private fun release(key: K, entry: Entry<V>) = synchronized(lock) {
        if (entries[key] !== entry) return@synchronized
        if (entry.refs > 0) entry.refs -= 1
        if (entry.refs == 0) {
            // Move to most-recent position so LRU evicts the least recently used idle entry.
            entries.remove(key)
            entries[key] = entry
            trimIdleLocked()
        }
    }

    private fun closeEntryLocked(entry: Entry<V>) {
        if (entry.closed) return
        entry.closed = true
        closer(entry.value)
    }

    override fun close() {
        synchronized(lock) {
            if (managerClosed) return
            managerClosed = true
            entries.values.forEach { closeEntryLocked(it) }
            entries.clear()
        }
    }
}

/** S04: per-book write serialization; different books may prepare files concurrently. */
internal class PerBookSerialGate {
    private val locks = ConcurrentHashMap<String, Mutex>()

    suspend fun <T> run(bookId: String, block: suspend () -> T): T =
        locks.computeIfAbsent(bookId) { Mutex() }.withLock { block() }
}
