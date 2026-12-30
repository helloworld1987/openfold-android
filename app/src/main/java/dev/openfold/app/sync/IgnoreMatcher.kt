package dev.openfold.app.sync

/**
 * Matches relative paths (forward-slash separated, no leading slash) against ignore globs.
 * Always ignores OpenFold internal temp files and OpenCloud desktop journal files.
 */
class IgnoreMatcher(rawPatterns: String) {

    private val rules: List<Rule>

    init {
        val lines = (ALWAYS_IGNORED + rawPatterns.lines())
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }

        rules = lines.map { pattern ->
            val dirOnly = pattern.endsWith("/")
            val clean = pattern.trimEnd('/').trimStart('/')
            val hasSlash = clean.contains('/')
            Rule(
                raw = pattern,
                dirOnly = dirOnly,
                hasSlash = hasSlash,
                regex = globToRegex(clean)
            )
        }
    }

    fun isIgnored(relativePath: String, isDirectory: Boolean): Boolean {
        val cleanPath = relativePath.trim('/')
        if (cleanPath.isEmpty()) return false
        val segments = cleanPath.split('/')

        for (rule in rules) {
            if (rule.hasSlash) {
                // Match whole path or any parent directory prefix if rule is dirOnly
                if (rule.regex.matches(cleanPath)) {
                    if (!rule.dirOnly || isDirectory) return true
                }
                if (rule.dirOnly) {
                    // Check if any directory prefix of cleanPath matches
                    var prefix = ""
                    val limit = if (isDirectory) segments.size else segments.size - 1
                    for (i in 0 until limit) {
                        prefix = if (i == 0) segments[i] else "$prefix/${segments[i]}"
                        if (rule.regex.matches(prefix)) return true
                    }
                }
            } else {
                // Match against every segment (for dirOnly, exclude final file segment)
                val limit = if (rule.dirOnly && !isDirectory) segments.size - 1 else segments.size
                for (i in 0 until limit) {
                    if (rule.regex.matches(segments[i])) return true
                }
            }
        }
        return false
    }

    private data class Rule(
        val raw: String,
        val dirOnly: Boolean,
        val hasSlash: Boolean,
        val regex: Regex
    )

    companion object {
        const val TEMP_PREFIX = ".openfold.tmp."

        private val ALWAYS_IGNORED = listOf(
            ".openfold.tmp.*",
            ".sync_journal.db*",
            ".OpenCloudSync.log",
            "._sync_*.db*"
        )

        private fun globToRegex(glob: String): Regex {
            val sb = StringBuilder("^")
            var i = 0
            while (i < glob.length) {
                when (val c = glob[i]) {
                    '*' -> {
                        if (i + 1 < glob.length && glob[i + 1] == '*') {
                            sb.append(".*")
                            i++
                        } else {
                            sb.append("[^/]*")
                        }
                    }
                    '?' -> sb.append("[^/]")
                    '.', '+', '(', ')', '[', ']', '{', '}', '^', '$', '|', '\\' -> {
                        sb.append('\\').append(c)
                    }
                    else -> sb.append(c)
                }
                i++
            }
            sb.append("$")
            return Regex(sb.toString())
        }
    }
}
