package io.github.sufferhuj.settleflow.database

/**
 * PostgreSQL-aware lexical read-only SQL guardrail blocking mutating statements,
 * stacked queries, SELECT INTO, locking clauses, data-modifying CTEs, unclosed
 * comments/quotes, and side-effecting admin/sequence functions before hitting the database.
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
            "LOCK",
            "LISTEN",
            "NOTIFY",
            "UNLISTEN",
            "SET",
            "RESET",
            "EXPLAIN",
            "EXECUTE",
            "PREPARE",
            "DEALLOCATE",
            "DISCARD",
            "REASSIGN",
            "SECURITY",
            "VACUUM",
            "ANALYZE",
            "CLUSTER",
            "REINDEX",
            "COMMENT",
            "REFRESH",
            "CHECKPOINT",
        )

    private val FORBIDDEN_FUNCTIONS =
        setOf(
            "set_config",
            "pg_terminate_backend",
            "pg_cancel_backend",
            "pg_reload_conf",
            "pg_rotate_logfile",
            "pg_switch_wal",
            "pg_create_restore_point",
            "lo_import",
            "lo_export",
            "lo_create",
            "lo_unlink",
            "lo_open",
            "lo_write",
            "lo_put",
            "lo_truncate",
            "lo_truncate64",
            "setval",
            "nextval",
            "dblink",
            "dblink_exec",
            "pg_advisory_lock",
            "pg_try_advisory_lock",
            "pg_advisory_xact_lock",
            "pg_try_advisory_xact_lock",
            "pg_advisory_lock_shared",
            "pg_advisory_xact_lock_shared",
        )

    private val TOKEN_SPLIT_REGEX = Regex("[^A-Za-z0-9_]+")
    private val SELECT_INTO_REGEX = Regex("""(?is)\bSELECT\b.*\bINTO\b""")
    private val FOR_LOCK_REGEX = Regex("""(?is)\bFOR\s+(UPDATE|SHARE|NO\s+KEY\s+UPDATE|KEY\s+SHARE)\b""")
    private val FUNCTION_CALL_REGEX = Regex("""(?i)\b([A-Za-z_][A-Za-z0-9_]*)\s*\(""")

    fun validate(sql: String) {
        val lexResult = PostgresSqlLexer.lex(sql)
        val stripped =
            lexResult.normalizedSql
                .trim()
                .trimEnd(';')
                .trim()
        require(stripped.isNotEmpty()) { "SQL statement must not be blank" }
        require(';' !in stripped) { "Stacked SQL statements are forbidden in read-only layer" }

        val tokens =
            stripped
                .split(TOKEN_SPLIT_REGEX)
                .filter(String::isNotEmpty)
                .map(String::uppercase)
        val first = tokens.firstOrNull()
        require(first == "SELECT" || first == "WITH") {
            "Only SELECT or WITH ... SELECT queries are allowed, got '$first'"
        }
        val badKeyword = tokens.firstOrNull { token -> token in FORBIDDEN_KEYWORDS }
        require(badKeyword == null) { "Mutating SQL keyword '$badKeyword' is forbidden in read-only layer" }
        require(!SELECT_INTO_REGEX.containsMatchIn(stripped)) {
            "SELECT INTO is forbidden in read-only layer"
        }
        require(!FOR_LOCK_REGEX.containsMatchIn(stripped)) {
            "Locking FOR UPDATE/SHARE clauses are forbidden in read-only layer"
        }
        validateFunctions(stripped, lexResult.quotedFunctionCalls)
    }

    private fun validateFunctions(
        stripped: String,
        quotedFunctionCalls: List<String>,
    ) {
        val badUnquoted =
            FUNCTION_CALL_REGEX
                .findAll(stripped)
                .map { match -> match.groupValues[1].lowercase() }
                .firstOrNull { fn -> fn in FORBIDDEN_FUNCTIONS }
        require(badUnquoted == null) {
            "Side-effecting SQL function '$badUnquoted' is forbidden in read-only layer"
        }
        val badQuoted = quotedFunctionCalls.firstOrNull { fn -> fn in FORBIDDEN_FUNCTIONS }
        require(badQuoted == null) {
            "Side-effecting SQL function '$badQuoted' is forbidden in read-only layer"
        }
    }
}
