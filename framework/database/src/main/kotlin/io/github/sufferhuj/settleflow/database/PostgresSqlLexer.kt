package io.github.sufferhuj.settleflow.database

/**
 * PostgreSQL-aware lexical scanner used by [ReadOnlySqlGuard] to normalize comments,
 * dollar-quoted strings, escape strings, standard single-quoted literals, and double-quoted
 * identifiers without token gluing or quote-desync bypasses.
 */
internal object PostgresSqlLexer {
    private const val IDENT_PLACEHOLDER = "__ID__"
    private const val STRING_PLACEHOLDER = "''"
    private const val MAX_ASCII_CODE = 127

    data class LexResult(
        val normalizedSql: String,
        val quotedFunctionCalls: List<String>,
    )

    fun lex(sql: String): LexResult {
        val out = StringBuilder(sql.length)
        val quotedCalls = mutableListOf<String>()
        var i = 0
        while (i < sql.length) {
            val ch = sql[i]
            val next = if (i + 1 < sql.length) sql[i + 1] else '\u0000'
            i =
                when {
                    ch == '-' && next == '-' -> {
                        out.append(' ')
                        skipLineComment(sql, i + 2)
                    }
                    ch == '/' && next == '*' -> {
                        out.append(' ')
                        skipBlockComment(sql, i + 2)
                    }
                    ch == '$' -> lexDollarOrEmit(sql, i, out)
                    isEscapeStringStart(sql, i) -> {
                        out.append(' ').append(STRING_PLACEHOLDER).append(' ')
                        skipEscapeString(sql, i + 2)
                    }
                    ch == '\'' -> {
                        out.append(' ').append(STRING_PLACEHOLDER).append(' ')
                        skipSingleQuoted(sql, i + 1)
                    }
                    ch == '"' -> lexQuotedIdentifier(sql, i, out, quotedCalls)
                    else -> {
                        out.append(ch)
                        i + 1
                    }
                }
        }
        return LexResult(out.toString(), quotedCalls)
    }

    private fun lexDollarOrEmit(
        sql: String,
        start: Int,
        out: StringBuilder,
    ): Int {
        val tag = readDollarQuoteTag(sql, start)
        return if (tag != null) {
            out.append(' ').append(STRING_PLACEHOLDER).append(' ')
            skipDollarQuoted(sql, start + tag.length, tag)
        } else {
            out.append(sql[start])
            start + 1
        }
    }

    private fun lexQuotedIdentifier(
        sql: String,
        start: Int,
        out: StringBuilder,
        quotedCalls: MutableList<String>,
    ): Int {
        val (ident, nextIdx) = readDoubleQuoted(sql, start + 1)
        if (isFollowedByCallParen(sql, nextIdx)) {
            quotedCalls.add(ident.lowercase())
        }
        out.append(' ').append(IDENT_PLACEHOLDER).append(' ')
        return nextIdx
    }

    private fun isEscapeStringStart(
        sql: String,
        index: Int,
    ): Boolean {
        val ch = sql[index]
        val isE = ch == 'E' || ch == 'e'
        val hasQuote = index + 1 < sql.length && sql[index + 1] == '\''
        val prevIsIdent = index > 0 && isIdentChar(sql[index - 1])
        return isE && hasQuote && !prevIsIdent
    }

    private fun isFollowedByCallParen(
        sql: String,
        start: Int,
    ): Boolean {
        var i = start
        while (i < sql.length) {
            val ch = sql[i]
            val next = if (i + 1 < sql.length) sql[i + 1] else '\u0000'
            when {
                ch.isWhitespace() -> i++
                ch == '-' && next == '-' -> i = skipLineComment(sql, i + 2)
                ch == '/' && next == '*' -> i = skipBlockComment(sql, i + 2)
                else -> return ch == '('
            }
        }
        return false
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
        var depth = 1
        while (i < sql.length && depth > 0) {
            val ch = sql[i]
            val next = if (i + 1 < sql.length) sql[i + 1] else '\u0000'
            when {
                ch == '/' && next == '*' -> {
                    depth++
                    i += 2
                }
                ch == '*' && next == '/' -> {
                    depth--
                    i += 2
                }
                else -> i++
            }
        }
        require(depth == 0) { "Unclosed block comment in SQL statement" }
        return i
    }

    private fun readDollarQuoteTag(
        sql: String,
        start: Int,
    ): String? {
        val next = if (start + 1 < sql.length) sql[start + 1] else '\u0000'
        return when {
            next == '$' -> "$$"
            isTagStart(next) -> {
                var i = start + 2
                while (i < sql.length && isTagChar(sql[i])) i++
                if (i < sql.length && sql[i] == '$') sql.substring(start, i + 1) else null
            }
            else -> null
        }
    }

    private fun skipDollarQuoted(
        sql: String,
        start: Int,
        tag: String,
    ): Int {
        val closeIdx = sql.indexOf(tag, startIndex = start)
        require(closeIdx >= 0) { "Unclosed dollar-quoted string $tag in SQL statement" }
        return closeIdx + tag.length
    }

    private fun skipEscapeString(
        sql: String,
        start: Int,
    ): Int {
        var i = start
        while (i < sql.length) {
            val ch = sql[i]
            when {
                ch == '\\' -> {
                    require(i + 1 < sql.length) { "Unclosed escape string literal in SQL statement" }
                    i += 2
                }
                ch == '\'' && i + 1 < sql.length && sql[i + 1] == '\'' -> i += 2
                ch == '\'' -> return i + 1
                else -> i++
            }
        }
        throw IllegalArgumentException("Unclosed escape string literal in SQL statement")
    }

    private fun skipSingleQuoted(
        sql: String,
        start: Int,
    ): Int {
        var i = start
        while (i < sql.length) {
            when {
                sql[i] == '\'' && i + 1 < sql.length && sql[i + 1] == '\'' -> i += 2
                sql[i] == '\'' -> return i + 1
                else -> i++
            }
        }
        throw IllegalArgumentException("Unclosed single-quoted string literal in SQL statement")
    }

    private fun readDoubleQuoted(
        sql: String,
        start: Int,
    ): Pair<String, Int> {
        val value = StringBuilder()
        var i = start
        while (i < sql.length) {
            when {
                sql[i] == '"' && i + 1 < sql.length && sql[i + 1] == '"' -> {
                    value.append('"')
                    i += 2
                }
                sql[i] == '"' -> return value.toString() to (i + 1)
                else -> {
                    value.append(sql[i])
                    i++
                }
            }
        }
        throw IllegalArgumentException("Unclosed double-quoted identifier in SQL statement")
    }

    private fun isTagStart(ch: Char): Boolean = ch == '_' || ch.isLetter() || ch.code > MAX_ASCII_CODE

    private fun isTagChar(ch: Char): Boolean = isTagStart(ch) || ch.isDigit()

    private fun isIdentChar(ch: Char): Boolean = isTagChar(ch) || ch == '$'
}
