package `in`.evorez.vault.app.autofill

import `in`.evorez.vault.core.autofill.SaveRequestPolicy

/**
 * In-memory queue of save observations that passed the origin-trust gate and
 * are waiting for the user to confirm. Nothing here is persisted; the queue is
 * cleared on session lock, and the app copies an entry into a confirmation
 * screen the next time it is in the foreground.
 */
object PendingSaves {

    private data class Entry(val vaultId: String?, val accepted: SaveRequestPolicy.Accepted)

    private val queue = ArrayDeque<Entry>()

    @Synchronized
    fun queue(vaultId: String?, accepted: SaveRequestPolicy.Accepted) {
        // De-dupe identical pending saves so repeated retries don't stack.
        if (queue.lastOrNull()?.let { it.vaultId == vaultId && it.accepted == accepted } == true) return
        queue.addLast(Entry(vaultId, accepted))
        while (queue.size > MAX_PENDING) queue.removeFirst()
    }

    /** Looks at the oldest pending save without removing it. */
    @Synchronized
    fun peek(): Pair<String?, SaveRequestPolicy.Accepted>? {
        val e = queue.firstOrNull() ?: return null
        return e.vaultId to e.accepted
    }

    /** Takes the oldest pending save, or null when there is none. */
    @Synchronized
    fun take(): Pair<String?, SaveRequestPolicy.Accepted>? {
        val e = queue.removeFirstOrNull() ?: return null
        return e.vaultId to e.accepted
    }

    @Synchronized
    fun clear() = queue.clear()

    const val MAX_PENDING = 5
}
