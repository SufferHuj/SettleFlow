package io.github.sufferhuj.settleflow.database

/**
 * Lexical read-only SQL guardrail blocking mutating statements, stacked queries,
 * SELECT INTO, locking clauses, and data-modifying CTEs before hitting the database.
 */
object ReadOnlySqlGuard {
    private val FORBIDDEN_KEYWORDS =
        setOf(
            "INSERT",
            "UPDATE",
            "DELETE",
            "DROP",
            "ALTER",
            "CREATE",
            "TRUNCATE",
            "GRANT",
            "REVOKE",
            "MERGE",
            "COPY",
            "CALL",
            "DO",
        )

    private val SELECT_INTO_REGEX = Regex("""(?is)\bSELECT\b.*\bINTO\b""")
    private val FOR_LOCK_REGEX = Regex("""(?is)\bFOR\s+(UPDATE|SHARE|NO\s+KEY\s+UPDATE|KEY\s+SHARE)\b""")

    fun validate(sql: String) {
        val stripped = stripCommentsAndStrings(sql).trim().trimEnd(';').trim()
        require(stripped.isNotEmpty()) { "SQL statement must not be blank" }
        require(';' !in stripped) { "Stacked SQL statements are forbidden in read-only layer" }

        val tokens =
            stripped
                .split(Regex("[^A-Za-z0-9_]+"))
                .filter(String::isNotEmpty)
                .map(String::uppercase)
        val first = tokens.firstOrNull()
        require(first == "SELECT" || first == "WITH") {
            "Only SELECT or WITH ... SELECT queries are allowed, got '$first'"
        }
        val bad = tokens.firstOrNull { token -> token in FORBIDDEN_KEYWORDS }
        require(bad == null) { "Mutating SQL keyword '$bad' is forbidden in read-only layer" }
        require(!SELECT_INTO_REGEX.containsMatchIn(stripped)) {
            "SELECT INTO is forbidden in read-only layer"
        }
        require(!FOR_LOCK_REGEX.containsMatchIn(stripped)) {
            "Locking FOR UPDATE/SHARE clauses are forbidden in read-only layer"
        }
    }

    private fun stripCommentsAndStrings(sql: String): String {
        val out = StringBuilder(sql.length)
        var i = 0
        while (i < sql.length) {
            val ch = sql[i]
            val next = if (i + 1 < sql.length) sql[i + 1] else '\u0000'
            when {
                ch == '-' && next == '-' -> i = skipLineComment(sql, i + 2)
                ch == '/' && next == '*' -> i = skipBlockComment(sql, i + 2)
                ch == '\'' -> {
                    out.append("''")
                    i = skipSingleQuoted(sql, i + 1)
                }
                else -> {
                    out.append(ch)
                    i++
                }
            }
        }
        return out.toString()
    }

    private fun skipLineComment(
        sql: String,
        start: Int,
    ): Int {
        var i = start
        while (i < sql.length && sql[i] != '\n') i++
        return i
    }

    private fun skipBlockComment(
        sql: String,
        start: Int,
    ): Int {
        var i = start
        while (i + 1 < sql.length && !(sql[i] == '*' && sql[i + 1] == '/')) i++
        return (i + 2).coerceAtMost(sql.length)
    }

    private fun skipSingleQuoted(
        sql: String,
        start: Int,
    ): Int {
        var i = start
        while (i < sql.length) {
            if (sql[i] == '\'' && i + 1 < sql.length && sql[i + 1] == '\'') {
                i += 2
            } else if (sql[i] == '\'') {
                return i + 1
            } else {
                i++
            }
        }
        return i
    }
}
