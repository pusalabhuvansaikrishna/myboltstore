package com.myprivatestore.app.security

/** Client-side validation of the connection form. Messages never echo the token. */
object InputValidation {
    // GitHub user/org names: alphanumeric or single hyphens, 1-39 chars, no leading/trailing hyphen.
    private val OWNER_REGEX = Regex("^[A-Za-z0-9](?:[A-Za-z0-9]|-(?=[A-Za-z0-9])){0,38}$")
    private val REPO_REGEX = Regex("^[A-Za-z0-9._-]{1,100}$")
    private val TOKEN_REGEX = Regex("^[A-Za-z0-9_]{20,255}$")

    fun ownerError(owner: String): String? = when {
        owner.isBlank() -> "Enter the GitHub owner or organization."
        !OWNER_REGEX.matches(owner.trim()) -> "Owner may contain letters, digits and single hyphens (max 39)."
        else -> null
    }

    fun repoError(repo: String): String? {
        val r = repo.trim()
        return when {
            r.isEmpty() -> "Enter the repository name."
            r.endsWith(".git", ignoreCase = true) -> "Enter the repository name without \".git\"."
            r == "." || r == ".." || !REPO_REGEX.matches(r) -> "Repository names may contain letters, digits, '.', '_' and '-'."
            else -> null
        }
    }

    /** Returns null when the token looks structurally valid. Only GitHub can say if it works. */
    fun tokenError(token: String): String? = when {
        token.isEmpty() -> "Enter a fine-grained personal access token."
        token.any { it.isWhitespace() } -> "The token must not contain spaces or line breaks."
        !TOKEN_REGEX.matches(token) -> "This does not look like a GitHub token. Paste the complete token."
        else -> null
    }

    fun tokenAdvice(token: String): String? = when {
        token.startsWith("ghp_") -> "Classic tokens can access every repository you can. A fine-grained token limited to your app repositories with Contents: Read-only is strongly recommended."
        token.startsWith("gho_") || token.startsWith("ghu_") || token.startsWith("ghs_") ->
            "This looks like an OAuth/app token. Use \"Sign in with GitHub\" instead, or a fine-grained personal access token."
        else -> null
    }
}
