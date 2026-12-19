package com.screenai.assistant.code

/** Tiny offline error finder: brackets, quotes, missing colons / semicolons, unclosed HTML tags. Not a compiler. */
object Linter {
    enum class Level { ERROR, WARN, INFO }
    class Issue(val line: Int, val message: String, val level: Level)

    fun check(lang: Lang, code: String): List<Issue> {
        val found = try {
            when (lang) {
                Lang.PYTHON -> python(code)
                Lang.C -> c(code)
                Lang.HTML -> html(code)
                else -> generic(code, lang.hash)
            }
        } catch (t: Throwable) {
            emptyList()
        }
        return found.sortedWith(compareBy({ it.line }, { it.level.ordinal }))
    }

    // ------------------------------------------------------------ shared helpers
    private class Open(val ch: Char, val line: Int, val init: Boolean)

    /** Blanks out strings and comments (keeping line structure) and reports unclosed strings/comments. */
    private fun clean(code: String, python: Boolean, issues: MutableList<Issue>): List<String> {
        val src = code.replace("\r", "").split("\n")
        val out = ArrayList<String>()
        var inBlock = false
        var triple: String? = null
        var tripleStart = 0
        for ((idx, line) in src.withIndex()) {
            val sb = StringBuilder()
            var i = 0
            while (i < line.length) {
                val ch = line[i]
                if (inBlock) {
                    if (ch == '*' && i + 1 < line.length && line[i + 1] == '/') {
                        inBlock = false; sb.append("  "); i += 2
                    } else {
                        sb.append(' '); i++
                    }
                    continue
                }
                val tr = triple
                if (tr != null) {
                    if (line.startsWith(tr, i)) {
                        triple = null; sb.append("   "); i += 3
                    } else {
                        sb.append(' '); i++
                    }
                    continue
                }
                if (python) {
                    if (ch == '#') break
                    if ((ch == '"' || ch == '\'') && line.startsWith("" + ch + ch + ch, i)) {
                        triple = "" + ch + ch + ch
                        tripleStart = idx + 1
                        sb.append("   "); i += 3
                        continue
                    }
                } else {
                    if (ch == '/' && i + 1 < line.length && line[i + 1] == '/') break
                    if (ch == '/' && i + 1 < line.length && line[i + 1] == '*') {
                        inBlock = true; sb.append("  "); i += 2
                        continue
                    }
                }
                if (ch == '"' || ch == '\'') {
                    sb.append(ch)
                    i++
                    var closed = false
                    while (i < line.length) {
                        val d = line[i]
                        if (d == '\\') {
                            sb.append("  "); i += 2
                            continue
                        }
                        if (d == ch) {
                            closed = true; sb.append(ch); i++
                            break
                        }
                        sb.append(' '); i++
                    }
                    if (!closed && !line.endsWith("\\")) {
                        issues.add(Issue(idx + 1, "Unclosed string: missing a closing $ch", Level.ERROR))
                    }
                    continue
                }
                sb.append(ch)
                i++
            }
            out.add(sb.toString())
        }
        if (triple != null) issues.add(Issue(tripleStart, "This triple-quoted string is never closed", Level.ERROR))
        if (inBlock) issues.add(Issue(1, "A /* ... */ comment is never closed", Level.ERROR))
        return out
    }

    /** Checks (), [] and {} pairing. Returns, per line, whether it starts inside an initializer like = { ... }. */
    private fun brackets(lines: List<String>, issues: MutableList<Issue>): List<Boolean> {
        val stack = ArrayList<Open>()
        val initAtStart = ArrayList<Boolean>()
        for ((idx, line) in lines.withIndex()) {
            val top0 = stack.lastOrNull()
            initAtStart.add(top0 != null && top0.ch == '{' && top0.init)
            for ((col, ch) in line.withIndex()) {
                when (ch) {
                    '(', '[', '{' -> {
                        val parentInit = stack.lastOrNull()?.let { it.ch == '{' && it.init } ?: false
                        val init = ch == '{' && (parentInit || line.substring(0, col).trimEnd().endsWith("="))
                        stack.add(Open(ch, idx + 1, init))
                    }
                    ')', ']', '}' -> {
                        val want = when (ch) { ')' -> '('; ']' -> '['; else -> '{' }
                        val top = stack.lastOrNull()
                        if (top == null) {
                            issues.add(Issue(idx + 1, "Unexpected '$ch': nothing is open to close", Level.ERROR))
                        } else {
                            if (top.ch != want) {
                                issues.add(Issue(idx + 1, "'$ch' does not match the '${top.ch}' opened on line ${top.line}", Level.ERROR))
                            }
                            stack.removeAt(stack.size - 1)
                        }
                    }
                }
            }
        }
        for (o in stack) issues.add(Issue(o.line, "'${o.ch}' is opened here but never closed", Level.ERROR))
        return initAtStart
    }

    private fun nextCode(lines: List<String>, from: Int): String {
        for (j in from + 1 until lines.size) {
            val t = lines[j].trim()
            if (t.isNotEmpty()) return t
        }
        return ""
    }

    private fun indentWidth(raw: String): Int {
        var n = 0
        for (ch in raw) {
            if (ch == ' ') n++ else if (ch == '\t') n += 4 else break
        }
        return n
    }

    // ------------------------------------------------------------------ Python
    private fun hasTopColon(t: String): Boolean {
        var depth = 0
        for ((i, ch) in t.withIndex()) {
            when (ch) {
                '(', '[', '{' -> depth++
                ')', ']', '}' -> if (depth > 0) depth--
                ':' -> if (depth == 0 && !(i + 1 < t.length && t[i + 1] == '=')) return true
            }
        }
        return false
    }

    private fun python(code: String): List<Issue> {
        val issues = ArrayList<Issue>()
        val raw = code.replace("\r", "").split("\n")
        val lines = clean(code, true, issues)
        brackets(lines, issues)

        val depthEnd = IntArray(lines.size)
        var d = 0
        for ((i, l) in lines.withIndex()) {
            for (ch in l) {
                if (ch == '(' || ch == '[' || ch == '{') d++ else if (ch == ')' || ch == ']' || ch == '}') d = maxOf(0, d - 1)
            }
            depthEnd[i] = d
        }

        val header = Regex("^(if|elif|else|for|while|def|class|try|except|finally|with)\\b")
        var prevIndent = 0
        var prevColon = false
        var prevHad = false
        for (i in lines.indices) {
            val t = lines[i].trim()
            if (t.isEmpty()) continue
            val startDepth = if (i == 0) 0 else depthEnd[i - 1]
            if (startDepth > 0) continue

            val lead = raw[i].takeWhile { it == ' ' || it == '\t' }
            if (lead.contains(' ') && lead.contains('\t')) {
                issues.add(Issue(i + 1, "Indentation mixes tabs and spaces", Level.WARN))
            }
            val ind = indentWidth(raw[i])
            if (prevHad && !prevColon && ind > prevIndent) {
                issues.add(Issue(i + 1, "Unexpected indent", Level.ERROR))
            }

            var endsColon = false
            if (header.containsMatchIn(t) && depthEnd[i] == 0 && !t.endsWith("\\")) {
                if (!hasTopColon(t)) {
                    issues.add(Issue(i + 1, "Missing ':' at the end of this line", Level.ERROR))
                } else if (t.endsWith(":")) {
                    endsColon = true
                    val next = (i + 1 until lines.size).firstOrNull { lines[it].isNotBlank() }
                    if (next == null) {
                        issues.add(Issue(i + 1, "Expected an indented block after this line", Level.ERROR))
                    } else if (indentWidth(raw[next]) <= ind) {
                        issues.add(Issue(next + 1, "Expected an indented block after line ${i + 1}", Level.ERROR))
                    }
                }
            } else if (t.endsWith(":") && depthEnd[i] == 0) {
                endsColon = true
            }
            if (Regex("^print\\s+[^(=\\s]").containsMatchIn(t)) {
                issues.add(Issue(i + 1, "In Python 3, print needs parentheses: print(...)", Level.ERROR))
            }
            prevIndent = ind
            prevColon = endsColon
            prevHad = !t.endsWith("\\")
        }
        return issues
    }

    // ----------------------------------------------------------------------- C
    private val C_HEADERS = listOf(
        "stdio.h" to Regex("\\b(printf|scanf|puts|gets|fgets|getchar|putchar|fopen|fclose|fprintf|sprintf|snprintf|fscanf)\\s*\\("),
        "stdlib.h" to Regex("\\b(malloc|calloc|realloc|free|exit|atoi|atof|rand|srand|abs|qsort|system)\\s*\\("),
        "string.h" to Regex("\\b(strlen|strcpy|strncpy|strcmp|strncmp|strcat|strchr|strstr|memset|memcpy|memcmp)\\s*\\("),
        "math.h" to Regex("\\b(sqrt|pow|sin|cos|tan|floor|ceil|fabs|log|exp)\\s*\\(")
    )

    private fun c(code: String): List<Issue> {
        val issues = ArrayList<Issue>()
        val lines = clean(code, false, issues)
        val initFlags = brackets(lines, issues)

        if (!Regex("\\bmain\\s*\\(").containsMatchIn(lines.joinToString("\n"))) {
            issues.add(Issue(1, "No main() function found: the program has nowhere to start", Level.WARN))
        }
        for ((header, regex) in C_HEADERS) {
            if (lines.any { it.contains("#include") && it.contains(header) }) continue
            for ((i, l) in lines.withIndex()) {
                if (l.trim().startsWith("#")) continue
                val m = regex.find(l) ?: continue
                issues.add(Issue(i + 1, "${m.groupValues[1]}() is used but #include <$header> is missing", Level.WARN))
                break
            }
        }

        val control = setOf("if", "for", "while", "switch")
        for (i in lines.indices) {
            val t = lines[i].trim()
            if (t.isEmpty() || t.startsWith("#")) continue

            for (m in Regex("\\b(if|while)\\s*\\(([^()]*)\\)").findAll(t)) {
                if (Regex("(?<![=!<>])=(?!=)").containsMatchIn(m.groupValues[2])) {
                    issues.add(Issue(i + 1, "'=' assigns a value; use '==' to compare", Level.WARN))
                }
            }

            if (initFlags[i]) continue
            if (i > 0 && lines[i - 1].trimEnd().endsWith("\\")) continue
            val last = t.last()
            if (last in ";{},:(\\") continue
            if (t == "else" || t == "do" || t.startsWith("case ") || t.startsWith("default")) continue
            val next = nextCode(lines, i)
            if (next.startsWith("{") || next.startsWith("\"")) continue
            if (last == ')') {
                val m = Regex("^([A-Za-z_]\\w*)\\s*\\(").find(t) ?: continue
                if (m.groupValues[1] in control) continue
                issues.add(Issue(i + 1, "Possible missing ';' at the end of this line", Level.WARN))
            } else {
                if (last in "+-*/%&|^?=<>!.") continue
                if (next.isNotEmpty() && next[0] in "+-*/%&|^?:.,)]=<>") continue
                issues.add(Issue(i + 1, "Possible missing ';' at the end of this line", Level.WARN))
            }
        }
        return issues
    }

    // -------------------------------------------------------------------- HTML
    private val VOID = setOf("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "source", "track", "wbr", "param")
    private val OPTIONAL_CLOSE = setOf("p", "li", "td", "th", "tr", "thead", "tbody", "tfoot", "dt", "dd", "option", "html", "head", "body", "colgroup")

    /** Other languages: only brackets and unclosed strings/comments (no language rules). */
    private fun generic(code: String, hash: Boolean): List<Issue> {
        val issues = ArrayList<Issue>()
        val lines = clean(code, hash, issues)
        brackets(lines, issues)
        return issues
    }

    private fun blank(s: String): String = s.map { if (it == '\n') '\n' else ' ' }.joinToString("")

    private fun html(code: String): List<Issue> {
        val issues = ArrayList<Issue>()
        var work = code.replace("\r", "")
        val text = work
        work = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL).replace(work) { blank(it.value) }
        work = Regex("(<script\\b[^>]*>)(.*?)(</script>)", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .replace(work) { it.groupValues[1] + blank(it.groupValues[2]) + it.groupValues[3] }
        work = Regex("(<style\\b[^>]*>)(.*?)(</style>)", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .replace(work) { it.groupValues[1] + blank(it.groupValues[2]) + it.groupValues[3] }

        val lineStarts = ArrayList<Int>()
        lineStarts.add(0)
        for ((i, ch) in work.withIndex()) if (ch == '\n') lineStarts.add(i + 1)
        fun lineOf(index: Int): Int = lineStarts.indexOfLast { it <= index } + 1

        if (!Regex("<!doctype\\s+html", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
            issues.add(Issue(1, "Add <!DOCTYPE html> at the very top", Level.INFO))
        }

        val tagRegex = Regex("<(/?)([A-Za-z][A-Za-z0-9-]*)((?:\"[^\"]*\"|'[^']*'|[^'\">])*)>")
        val starts = HashSet<Int>()
        val stack = ArrayList<Pair<String, Int>>()
        for (m in tagRegex.findAll(work)) {
            starts.add(m.range.first)
            val closing = m.groupValues[1] == "/"
            val name = m.groupValues[2].lowercase()
            val attrs = m.groupValues[3]
            val line = lineOf(m.range.first)
            if (!closing) {
                if (name == "img" && !Regex("\\balt\\s*=", RegexOption.IGNORE_CASE).containsMatchIn(attrs)) {
                    issues.add(Issue(line, "<img> has no alt text", Level.INFO))
                }
                if (name in VOID || attrs.trimEnd().endsWith("/")) continue
                stack.add(name to line)
            } else {
                val idx = stack.indexOfLast { it.first == name }
                if (idx < 0) {
                    if (name !in VOID) issues.add(Issue(line, "Stray </$name>: there is no matching <$name>", Level.ERROR))
                } else {
                    for (k in stack.size - 1 downTo idx + 1) {
                        val o = stack[k]
                        if (o.first !in OPTIONAL_CLOSE) {
                            issues.add(Issue(o.second, "<${o.first}> is never closed (before </$name> on line $line)", Level.ERROR))
                        }
                    }
                    while (stack.size > idx) stack.removeAt(stack.size - 1)
                }
            }
        }
        for (o in stack) {
            if (o.first !in OPTIONAL_CLOSE) issues.add(Issue(o.second, "<${o.first}> is never closed", Level.ERROR))
        }
        for (m in Regex("<[A-Za-z/]").findAll(work)) {
            if (m.range.first !in starts) {
                issues.add(Issue(lineOf(m.range.first), "This tag looks broken: a '>' or a closing quote is missing", Level.ERROR))
            }
        }
        return issues
    }
}
