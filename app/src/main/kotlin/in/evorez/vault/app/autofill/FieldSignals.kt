package `in`.evorez.vault.app.autofill

import android.app.assist.AssistStructure

/**
 * Field and origin extraction shared between the AutofillService and the
 * optional save-to-vault flow. Pure logic over platform node objects so the
 * decision rules can be reviewed in one place.
 */
internal object FieldSignals {

    /** Autofill ids plus their semantic hints for one AssistStructure. */
    data class Field(
        val id: android.view.autofill.AutofillId,
        val autofillType: Int,
        val hint: String,
        val isPassword: Boolean,
        val isUsername: Boolean
    )

    private fun hintsOf(node: AssistStructure.ViewNode): String {
        val builder = StringBuilder()
        node.autofillHints?.forEach { h -> builder.append(h.toString().lowercase()).append(' ') }
        node.hint?.let { builder.append(it.toString().lowercase()).append(' ') }
        node.contentDescription?.let { builder.append(it.toString().lowercase()).append(' ') }
        return builder.toString()
    }

    fun collect(structure: AssistStructure, max: Int): List<Field> {
        val out = ArrayList<Field>()
        val stack = ArrayDeque<AssistStructure.ViewNode>()
        for (i in 0 until structure.windowNodeCount) {
            structure.getWindowNodeAt(i).rootViewNode?.let { stack.addLast(it) }
        }
        while (stack.isNotEmpty() && out.size < max) {
            val node = stack.removeLast()
            for (i in 0 until node.childCount) {
                node.getChildAt(i)?.let { stack.addLast(it) }
            }
            val id = node.autofillId ?: continue
            val hints = hintsOf(node)
            val className = (node.className ?: "").lowercase()
            val isPassword = hints.contains("password") || className.contains("password") ||
                node.autofillType == android.view.View.AUTOFILL_TYPE_TEXT && hints.contains("pass")
            val isUsername = hints.contains("username") || hints.contains("email") || hints.contains("phone") ||
                hints.contains("user") || className.contains("email") || hints.contains("login")
            if (isPassword || isUsername) {
                out.add(Field(id, node.autofillType, hints, isPassword, isUsername))
            }
        }
        return out
    }

    fun passwordField(structure: AssistStructure): Field? = collect(structure, 40).firstOrNull { it.isPassword }

    fun usernameField(structure: AssistStructure): Field? = collect(structure, 40).firstOrNull { it.isUsername && !it.isPassword }

    /**
     * Every distinct web domain reported by a WebView node in the request.
     * Zero domains means a native-app form; more than one is treated as
     * ambiguous by [in`.evorez.vault.core.autofill.AutofillPolicy].
     */
    fun webDomains(structure: AssistStructure): Set<String> {
        val out = LinkedHashSet<String>()
        val stack = ArrayDeque<AssistStructure.ViewNode>()
        for (i in 0 until structure.windowNodeCount) {
            structure.getWindowNodeAt(i).rootViewNode?.let { stack.addLast(it) }
        }
        while (stack.isNotEmpty()) {
            val node = stack.removeLast()
            node.webDomain?.let { if (it.isNotBlank()) out.add(it) }
            for (i in 0 until node.childCount) node.getChildAt(i)?.let { stack.addLast(it) }
        }
        return out
    }

    fun webDomain(structure: AssistStructure): String? = webDomains(structure).singleOrNull()

    /** Package name of the activity being filled (the requesting app). */
    fun packageName(structure: AssistStructure): String? {
        val component = structure.activityComponent ?: return null
        return component.packageName?.takeIf { it.isNotBlank() }
    }

    /** The current text in the first password field, or null when unavailable. */
    fun passwordValue(structure: AssistStructure): String? {
        val stack = ArrayDeque<AssistStructure.ViewNode>()
        for (i in 0 until structure.windowNodeCount) {
            structure.getWindowNodeAt(i).rootViewNode?.let { stack.addLast(it) }
        }
        while (stack.isNotEmpty()) {
            val node = stack.removeLast()
            for (i in 0 until node.childCount) node.getChildAt(i)?.let { stack.addLast(it) }
            val hints = hintsOf(node)
            val cls = (node.className ?: "").lowercase()
            val isPassword = hints.contains("password") || cls.contains("password")
            if (isPassword && node.autofillType == android.view.View.AUTOFILL_TYPE_TEXT) {
                val raw = node.autofillValue
                if (raw != null && raw.isText) {
                    return raw.textValue?.toString()
                }
            }
        }
        return null
    }

    /** The current text in the first username/email field, or null when unavailable. */
    fun usernameValue(structure: AssistStructure): String? {
        val stack = ArrayDeque<AssistStructure.ViewNode>()
        for (i in 0 until structure.windowNodeCount) {
            structure.getWindowNodeAt(i).rootViewNode?.let { stack.addLast(it) }
        }
        while (stack.isNotEmpty()) {
            val node = stack.removeLast()
            for (i in 0 until node.childCount) node.getChildAt(i)?.let { stack.addLast(it) }
            val hints = hintsOf(node)
            val cls = (node.className ?: "").lowercase()
            val isPassword = hints.contains("password") || cls.contains("password")
            val isUsername = hints.contains("username") || hints.contains("email") ||
                hints.contains("phone") || hints.contains("user") || cls.contains("email") || hints.contains("login")
            if (isUsername && !isPassword && node.autofillType == android.view.View.AUTOFILL_TYPE_TEXT) {
                val raw = node.autofillValue
                if (raw != null && raw.isText) {
                    val text = raw.textValue?.toString().orEmpty().trim()
                    return text.ifEmpty { null }
                }
            }
        }
        return null
    }
}
