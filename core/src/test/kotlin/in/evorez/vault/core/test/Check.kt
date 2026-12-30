package `in`.evorez.vault.core.test

/**
 * A very small dependency-free test harness.
 *
 * The :core module is verified on a bare JVM (see scripts/test-core.sh).  This
 * harness keeps the security-critical assertions explicit and readable without
 * pulling JUnit into the restricted build sandbox.  The same test sources are
 * also runnable under JUnit in a normal Android Studio checkout.
 */
object Check {

    data class Case(val name: String, val block: () -> Unit)

    private val cases = ArrayList<Case>()
    private val failures = ArrayList<String>()
    private var passed = 0

    fun test(name: String, block: () -> Unit) {
        cases += Case(name, block)
    }

    fun eq(expected: Any?, actual: Any?, message: String = "") {
        if (expected != actual) {
            throw AssertionError(
                (if (message.isEmpty()) "assertion failed" else message) +
                    "\n  expected: $expected\n  actual:   $actual"
            )
        }
    }

    fun eqHex(expected: String, actual: ByteArray, message: String = "") =
        eq(expected, `in`.evorez.vault.core.util.Bytes.toHex(actual), message)

    fun truth(value: Boolean, message: String = "expected true") {
        if (!value) throw AssertionError(message)
    }

    fun fails(block: () -> Unit): Throwable? = try {
        block(); null
    } catch (t: Throwable) {
        t
    }

    fun runAll(): Boolean {
        val start = System.currentTimeMillis()
        for (c in cases) {
            try {
                c.block()
                passed++
                println("  PASS  ${c.name}")
            } catch (t: Throwable) {
                failures += c.name
                println("  FAIL  ${c.name}\n        ${t.message}")
            }
        }
        val ms = System.currentTimeMillis() - start
        println()
        println("-------------------------------------------------------------")
        println("  ${cases.size} tests, $passed passed, ${failures.size} failed in ${ms}ms")
        if (failures.isNotEmpty()) {
            println("  failures: ${failures.joinToString(", ")}")
        }
        println("-------------------------------------------------------------")
        return failures.isEmpty()
    }
}

/** Convenience entry point used by scripts/test-core.sh. */
fun runCoreTests(): Boolean = Check.runAll()
