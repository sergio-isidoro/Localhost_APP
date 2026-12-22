package com.example.server

internal enum class PyTokenType {
    INT, FLOAT, STRING, FSTRING, IDENT, KEYWORD, OP, NEWLINE, INDENT, DEDENT, EOF
}

internal data class PyToken(val type: PyTokenType, val lexeme: String, val line: Int)

internal class PythonLexer(private val src: String) {
    private val keywords = setOf(
        "False", "None", "True", "and", "as", "assert", "break", "class", "continue",
        "def", "del", "elif", "else", "except", "finally", "for", "from", "global",
        "if", "import", "in", "is", "lambda", "nonlocal", "not", "or", "pass",
        "raise", "return", "try", "while", "with"
    )

    fun tokenize(): List<PyToken> {
        val tokens = mutableListOf<PyToken>()
        val indentStack = ArrayDeque<Int>().apply { addLast(0) }
        var i = 0
        var line = 1
        var atLineStart = true
        var bracketDepth = 0
        val n = src.length

        while (i < n) {
            if (atLineStart && bracketDepth == 0) {
                var spaces = 0
                var scan = i
                while (scan < n && (src[scan] == ' ' || src[scan] == '\t')) {
                    spaces += if (src[scan] == '\t') 4 else 1
                    scan++
                }
                if (scan < n && (src[scan] == '\r' || src[scan] == '\n')) {
                    if (src[scan] == '\r' && scan + 1 < n && src[scan + 1] == '\n') scan += 2 else scan++
                    line++
                    i = scan
                    continue
                }
                if (scan < n && src[scan] == '#') {
                    while (scan < n && src[scan] != '\n') scan++
                    i = scan
                    continue
                }
                if (scan >= n) {
                    i = scan
                    break
                }
                i = scan
                atLineStart = false
                val currentIndent = indentStack.last()
                if (spaces > currentIndent) {
                    indentStack.addLast(spaces)
                    tokens.add(PyToken(PyTokenType.INDENT, "", line))
                } else if (spaces < currentIndent) {
                    while (indentStack.size > 1 && indentStack.last() > spaces) {
                        indentStack.removeLast()
                        tokens.add(PyToken(PyTokenType.DEDENT, "", line))
                    }
                    if (indentStack.last() != spaces) {
                        throw PythonScriptEngine.PythonException("IndentationError: unindent does not match any outer indentation level at line $line")
                    }
                }
                continue
            }

            val c = src[i]
            if (c == ' ' || c == '\t') {
                i++
                continue
            }
            if (c == '\\' && i + 1 < n && (src[i + 1] == '\n' || (src[i + 1] == '\r' && i + 2 < n && src[i + 2] == '\n'))) {
                i += if (src[i + 1] == '\r') 3 else 2
                line++
                continue
            }
            if (c == '#') {
                while (i < n && src[i] != '\n') i++
                continue
            }
            if (c == '\r' || c == '\n') {
                if (c == '\r' && i + 1 < n && src[i + 1] == '\n') i += 2 else i++
                line++
                if (bracketDepth == 0) {
                    if (tokens.isNotEmpty() && tokens.last().type != PyTokenType.NEWLINE && tokens.last().type != PyTokenType.INDENT) {
                        tokens.add(PyToken(PyTokenType.NEWLINE, "\n", line - 1))
                    }
                    atLineStart = true
                }
                continue
            }

            // String prefixes (f, r, b, u)
            if ((c == 'f' || c == 'F' || c == 'r' || c == 'R' || c == 'u' || c == 'U') &&
                i + 1 < n && (src[i + 1] == '\'' || src[i + 1] == '"')
            ) {
                val isF = c == 'f' || c == 'F'
                val isRaw = c == 'r' || c == 'R'
                i++
                val (strVal, nextIdx, linesAdd) = readString(src, i, isRaw)
                i = nextIdx
                line += linesAdd
                tokens.add(PyToken(if (isF) PyTokenType.FSTRING else PyTokenType.STRING, strVal, line))
                continue
            }
            if ((c == 'f' || c == 'F' || c == 'r' || c == 'R') &&
                i + 2 < n && (src[i + 1] == 'r' || src[i + 1] == 'R' || src[i + 1] == 'f' || src[i + 1] == 'F') &&
                (src[i + 2] == '\'' || src[i + 2] == '"')
            ) {
                i += 2
                val (strVal, nextIdx, linesAdd) = readString(src, i, isRaw = true)
                i = nextIdx
                line += linesAdd
                tokens.add(PyToken(PyTokenType.FSTRING, strVal, line))
                continue
            }

            if (c == '\'' || c == '"') {
                val (strVal, nextIdx, linesAdd) = readString(src, i, isRaw = false)
                i = nextIdx
                line += linesAdd
                tokens.add(PyToken(PyTokenType.STRING, strVal, line))
                continue
            }

            // Numbers
            if (c.isDigit()) {
                val start = i
                if (c == '0' && i + 1 < n && (src[i + 1] == 'x' || src[i + 1] == 'X')) {
                    i += 2
                    while (i < n && (src[i].isDigit() || src[i] in 'a'..'f' || src[i] in 'A'..'F' || src[i] == '_')) i++
                    val clean = src.substring(start + 2, i).replace("_", "")
                    tokens.add(PyToken(PyTokenType.INT, clean.toLong(16).toString(), line))
                    continue
                }
                var isFloat = false
                while (i < n && (src[i].isDigit() || src[i] == '_')) i++
                if (i < n && src[i] == '.' && i + 1 < n && src[i + 1].isDigit()) {
                    isFloat = true
                    i++
                    while (i < n && (src[i].isDigit() || src[i] == '_')) i++
                }
                if (i < n && (src[i] == 'e' || src[i] == 'E')) {
                    isFloat = true
                    i++
                    if (i < n && (src[i] == '+' || src[i] == '-')) i++
                    while (i < n && src[i].isDigit()) i++
                }
                val numStr = src.substring(start, i).replace("_", "")
                tokens.add(PyToken(if (isFloat) PyTokenType.FLOAT else PyTokenType.INT, numStr, line))
                continue
            }

            // Identifiers / Keywords
            if (c.isLetter() || c == '_') {
                val start = i
                while (i < n && (src[i].isLetterOrDigit() || src[i] == '_')) i++
                val word = src.substring(start, i)
                val type = if (word in keywords) PyTokenType.KEYWORD else PyTokenType.IDENT
                tokens.add(PyToken(type, word, line))
                continue
            }

            // Multi-char operators
            val two = if (i + 1 < n) src.substring(i, i + 2) else ""
            val three = if (i + 2 < n) src.substring(i, i + 3) else ""
            val multi = when {
                three in setOf("**=", "//=") -> three
                two in setOf("**", "//", "==", "!=", "<=", ">=", "+=", "-=", "*=", "/=", "%=", "->") -> two
                else -> null
            }
            if (multi != null) {
                tokens.add(PyToken(PyTokenType.OP, multi, line))
                i += multi.length
                continue
            }

            if (c in "([{") bracketDepth++
            if (c in ")]}") bracketDepth = (bracketDepth - 1).coerceAtLeast(0)
            if (c in "+-*/%=<>()[]{},.:;@") {
                tokens.add(PyToken(PyTokenType.OP, c.toString(), line))
                i++
                continue
            }

            throw PythonScriptEngine.PythonException("SyntaxError: unexpected character '$c' at line $line")
        }

        if (tokens.isNotEmpty() && tokens.last().type != PyTokenType.NEWLINE && tokens.last().type != PyTokenType.DEDENT) {
            tokens.add(PyToken(PyTokenType.NEWLINE, "\n", line))
        }
        while (indentStack.size > 1) {
            indentStack.removeLast()
            tokens.add(PyToken(PyTokenType.DEDENT, "", line))
        }
        tokens.add(PyToken(PyTokenType.EOF, "", line))
        return tokens
    }

    private fun readString(src: String, startIdx: Int, isRaw: Boolean): Triple<String, Int, Int> {
        val quote = src[startIdx]
        val isTriple = startIdx + 2 < src.length && src[startIdx + 1] == quote && src[startIdx + 2] == quote
        var i = startIdx + if (isTriple) 3 else 1
        val sb = StringBuilder()
        var linesAdded = 0
        while (i < src.length) {
            val ch = src[i]
            if (isTriple) {
                if (ch == quote && i + 2 < src.length && src[i + 1] == quote && src[i + 2] == quote) {
                    return Triple(sb.toString(), i + 3, linesAdded)
                }
                if (ch == '\n') linesAdded++
            } else {
                if (ch == quote) {
                    return Triple(sb.toString(), i + 1, linesAdded)
                }
                if (ch == '\n' || ch == '\r') {
                    throw PythonScriptEngine.PythonException("SyntaxError: EOL while scanning string literal")
                }
            }
            if (ch == '\\' && i + 1 < src.length && !isRaw) {
                val esc = src[i + 1]
                when (esc) {
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    '\\' -> sb.append('\\')
                    '\'' -> sb.append('\'')
                    '"' -> sb.append('"')
                    '0' -> sb.append('\u0000')
                    else -> {
                        sb.append('\\').append(esc)
                    }
                }
                i += 2
            } else {
                sb.append(ch)
                i++
            }
        }
        throw PythonScriptEngine.PythonException("SyntaxError: unterminated string literal")
    }
}
