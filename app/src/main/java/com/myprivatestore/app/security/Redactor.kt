package com.myprivatestore.app.security

/**
 * Defensive redaction for any text that might reach a log. The app never intentionally logs
 * a token, but this is applied to diagnostic strings as a second line of defence.
 */
object Redactor {
    const val MASK = "[REDACTED]"

    private val TOKEN_PATTERNS = listOf(
        Regex("github_pat_[A-Za-z0-9_]{10,}"),
        Regex("\\bgh[pousr]_[A-Za-z0-9]{20,}"),
        Regex("(?i)(bearer|token)\\s+[A-Za-z0-9_\\-.=]{8,}"),
    )

    /** Removes any known secret and anything shaped like a GitHub token from [text]. */
    fun redact(text: String, vararg knownSecrets: String?): String {
        var result = text
        knownSecrets.filterNotNull().filter { it.length >= 4 }.forEach { result = result.replace(it, MASK) }
        TOKEN_PATTERNS.forEach { pattern ->
            result = pattern.replace(result) { match ->
                val prefix = match.groupValues.getOrNull(1)
                if (!prefix.isNullOrEmpty() && match.value.contains(' ')) "$prefix $MASK" else MASK
            }
        }
        return result
    }

    /** Header names whose values must never be logged. */
    val SENSITIVE_HEADERS = setOf("authorization", "cookie", "set-cookie", "proxy-authorization")
}
