package `in`.evorez.vault.app.autofill

import `in`.evorez.vault.core.autofill.Decision
import `in`.evorez.vault.core.autofill.RequestContext

/**
 * A small in-memory ring of recent autofill decisions, shown in the Security
 * tab so the user can see WHY something was (or was not) offered.
 *
 * What is kept: timestamp, requesting package, web domain, outcome, refusal
 * reason and a non-secret reason string. What is never kept: usernames,
 * passwords, certificate bytes, or anything from the vault payload.
 *
 * The ring lives only in this process (no disk write), so closing the app
 * clears it.
 */
object AutofillDiagnostics {

    data class Entry(
        val at: Long,
        val packageName: String?,
        val domain: String?,
        val served: Boolean,
        val refusal: String?,
        val reason: String,
        val candidateCount: Int
    )

    private const val CAPACITY = 40
    private val entries = ArrayDeque<Entry>()

    @Synchronized
    fun record(ctx: RequestContext, decision: Decision) {
        val entry = Entry(
            at = System.currentTimeMillis(),
            packageName = ctx.requestPackage,
            domain = ctx.webDomains.singleOrNull(),
            served = decision.serve,
            refusal = decision.refusal?.name,
            reason = decision.reason.take(160),
            candidateCount = decision.candidates.size
        )
        entries.addFirst(entry)
        while (entries.size > CAPACITY) entries.removeLast()
    }

    @Synchronized
    fun recent(): List<Entry> = entries.toList()

    @Synchronized
    fun clear() = entries.clear()
}
