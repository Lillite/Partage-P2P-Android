package fr.lillite.partage.search.cardigann

import fr.lillite.partage.core.i18n.Texts

/**
 * The small part of Go's text/template that Cardigann definitions use: `{{ .Var.Path }}`,
 * `if / else if / else / end` with `and`, `or`, `not`, `eq`, `ne`, `range` (with `$i, $e :=`),
 * `join` and `re_replace`. Values are strings (null = empty) or lists of strings.
 */
object Template {
    /** Variables: ".Keywords", ".Config.sitelink", ".Result.title", ".Categories" (a list)… */
    class Scope(private val vars: Map<String, Any?>, private val parent: Scope? = null, val dot: Any? = null) {
        operator fun get(name: String): Any? =
            if (vars.containsKey(name)) vars[name] else parent?.get(name)
        fun with(extra: Map<String, Any?>, dot: Any? = this.dot) = Scope(extra, this, dot)
    }

    private val cache = object : LinkedHashMap<String, List<Node>>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Node>>?) = size > 512
    }

    /** Renders [text]; [encode] is applied to every printed value (paths are URL-encoded this way). */
    fun render(text: String?, scope: Scope, encode: ((String) -> String)? = null): String {
        if (text == null) return ""
        if (!text.contains("{{")) return text
        val nodes = synchronized(cache) { cache.getOrPut(text) { parse(text) } }
        val sb = StringBuilder()
        exec(nodes, scope, sb, encode)
        return sb.toString()
    }

    // ---- nodes ----

    private sealed interface Node
    private class Text(val s: String) : Node
    private class Out(val e: Expr) : Node
    private class If(val branches: List<Pair<Expr, List<Node>>>, val otherwise: List<Node>) : Node
    private class Range(val index: String?, val elem: String?, val e: Expr, val body: List<Node>, val otherwise: List<Node>) : Node

    private sealed interface Expr
    private class Lit(val v: String) : Expr
    private class Var(val path: String) : Expr // ".Keywords", "$i", "."
    private class Call(val fn: String, val args: List<Expr>) : Expr

    // ---- parsing ----

    private fun parse(text: String): List<Node> {
        val actions = ArrayList<Pair<Boolean, String>>() // (isAction, content)
        var i = 0
        while (i < text.length) {
            val open = text.indexOf("{{", i)
            if (open < 0) { actions += false to text.substring(i); break }
            var pre = text.substring(i, open)
            var start = open + 2
            if (text.startsWith("-", start) && text.getOrNull(start + 1)?.isWhitespace() == true) { pre = pre.trimEnd(); start++ }
            val close = findClose(text, start)
            var body = text.substring(start, close)
            var next = close + 2
            if (body.endsWith(" -") || body.endsWith("\t-")) {
                body = body.dropLast(1)
                while (next < text.length && text[next].isWhitespace()) next++
            }
            if (pre.isNotEmpty()) actions += false to pre
            actions += true to body.trim()
            i = next
        }
        val it = actions.iterator()
        return block(it, setOf()).first
    }

    /** End of an action, skipping quoted strings that may hold "}}". */
    private fun findClose(t: String, from: Int): Int {
        var i = from
        var quote = false
        while (i < t.length - 1) {
            val c = t[i]
            if (quote) {
                if (c == '\\') i++ else if (c == '"') quote = false
            } else if (c == '"') quote = true
            else if (c == '}' && t[i + 1] == '}') return i
            i++
        }
        throw IllegalArgumentException(Texts.get("search.cardigann.unclosed", t))
    }

    /** Parses until one of [stops] ("else", "end"); returns the nodes and the stop action. */
    private fun block(it: Iterator<Pair<Boolean, String>>, stops: Set<String>): Pair<List<Node>, String?> {
        val out = ArrayList<Node>()
        while (it.hasNext()) {
            val (action, s) = it.next()
            if (!action) { out += Text(s); continue }
            val word = s.substringBefore(' ')
            when {
                word == "end" || word == "else" -> {
                    if (stops.isEmpty()) throw IllegalArgumentException("« $s » inattendu")
                    return out to s
                }
                word == "if" -> out += parseIf(s.removePrefix("if").trim(), it)
                word == "range" -> out += parseRange(s.removePrefix("range").trim(), it)
                s.startsWith("/*") -> Unit // comment
                else -> out += Out(expr(s))
            }
        }
        if (stops.isNotEmpty()) throw IllegalArgumentException("« end » manquant")
        return out to null
    }

    private fun parseIf(cond: String, it: Iterator<Pair<Boolean, String>>): Node {
        val branches = ArrayList<Pair<Expr, List<Node>>>()
        var c = cond
        while (true) {
            val (body, stop) = block(it, setOf("else", "end"))
            branches += expr(c) to body
            when {
                stop == "end" -> return If(branches, emptyList())
                stop!!.startsWith("else if") -> c = stop.removePrefix("else if").trim()
                else -> {
                    val (other, end) = block(it, setOf("end"))
                    if (end != "end") throw IllegalArgumentException(Texts.get("search.cardigann.noEnd"))
                    return If(branches, other)
                }
            }
        }
    }

    private fun parseRange(spec: String, it: Iterator<Pair<Boolean, String>>): Node {
        var index: String? = null
        var elem: String? = null
        var e = spec
        if (spec.contains(":=")) {
            val vars = spec.substringBefore(":=").split(',').map { it.trim() }
            if (vars.size == 2) { index = vars[0]; elem = vars[1] } else elem = vars[0]
            e = spec.substringAfter(":=").trim()
        }
        val (body, stop) = block(it, setOf("else", "end"))
        val other = if (stop == "else") block(it, setOf("end")).first else emptyList()
        return Range(index, elem, expr(e), body, other)
    }

    private fun tokens(s: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c.isWhitespace() -> i++
                c == '(' || c == ')' -> { out += c.toString(); i++ }
                c == '"' || c == '`' -> {
                    val sb = StringBuilder("\"")
                    i++
                    while (i < s.length && s[i] != c) {
                        if (c == '"' && s[i] == '\\' && i + 1 < s.length) {
                            when (val n = s[i + 1]) { 'n' -> sb.append('\n'); 't' -> sb.append('\t'); else -> sb.append(n) }
                            i += 2
                        } else sb.append(s[i++])
                    }
                    i++
                    out += sb.toString()
                }
                else -> {
                    val st = i
                    while (i < s.length && !s[i].isWhitespace() && s[i] != '(' && s[i] != ')') i++
                    out += s.substring(st, i)
                }
            }
        }
        return out
    }

    private fun expr(s: String): Expr = Parser(tokens(s)).command()

    private class Parser(val t: List<String>) {
        var pos = 0
        fun command(): Expr {
            if (pos >= t.size) return Lit("")
            val tok = t[pos]
            val isFn = !tok.startsWith(".") && !tok.startsWith("$") && !tok.startsWith("\"") && tok != "(" &&
                !tok.first().isDigit() && tok != "true" && tok != "false" && tok != "nil"
            if (isFn) {
                pos++
                val args = ArrayList<Expr>()
                while (pos < t.size && t[pos] != ")") args += term()
                return Call(tok, args)
            }
            val first = term()
            // a pipeline such as ".Keywords | urlquery" is not used by definitions: ignore the rest
            return first
        }

        fun term(): Expr {
            val tok = t[pos++]
            return when {
                tok == "(" -> { val e = command(); if (pos < t.size && t[pos] == ")") pos++; e }
                tok.startsWith("\"") -> Lit(tok.substring(1))
                tok.startsWith(".") || tok.startsWith("$") -> Var(tok)
                tok == "true" -> Lit("True")
                tok == "false" || tok == "nil" -> Lit("")
                else -> Lit(tok)
            }
        }
    }

    // ---- evaluation ----

    private fun exec(nodes: List<Node>, scope: Scope, sb: StringBuilder, encode: ((String) -> String)?) {
        for (n in nodes) when (n) {
            is Text -> sb.append(n.s)
            is Out -> str(eval(n.e, scope)).let { sb.append(encode?.invoke(it) ?: it) }
            is If -> {
                val hit = n.branches.firstOrNull { truthy(eval(it.first, scope)) }
                exec(hit?.second ?: n.otherwise, scope, sb, encode)
            }
            is Range -> {
                val items = list(eval(n.e, scope))
                if (items.isEmpty()) exec(n.otherwise, scope, sb, encode)
                items.forEachIndexed { i, v ->
                    val vars = HashMap<String, Any?>()
                    n.index?.let { vars[it] = i.toString() }
                    n.elem?.let { vars[it] = v }
                    exec(n.body, scope.with(vars, dot = v), sb, encode)
                }
            }
        }
    }

    private fun eval(e: Expr, scope: Scope): Any? = when (e) {
        is Lit -> e.v
        is Var -> when {
            e.path == "." -> scope.dot
            e.path.startsWith("$") -> scope[e.path]
            else -> scope[e.path]
        }
        is Call -> call(e.fn, e.args.map { eval(it, scope) })
    }

    private fun call(fn: String, a: List<Any?>): Any? = when (fn) {
        "and" -> a.firstOrNull { !truthy(it) } ?: a.lastOrNull()
        "or" -> a.firstOrNull { truthy(it) } ?: a.lastOrNull()
        "not" -> if (truthy(a.firstOrNull())) "" else "True"
        "eq" -> if (a.size >= 2 && a.drop(1).any { str(it) == str(a[0]) }) "True" else ""
        "ne" -> if (a.size >= 2 && str(a[0]) != str(a[1])) "True" else ""
        "join" -> list(a.getOrNull(0)).joinToString(str(a.getOrNull(1)))
        "re_replace" -> runCatching { Filters.regex(str(a.getOrNull(1))).replace(str(a.getOrNull(0)), Filters.replacement(str(a.getOrNull(2)))) }.getOrDefault(str(a.getOrNull(0)))
        "len" -> (a.getOrNull(0)?.let { if (it is List<*>) it.size else str(it).length } ?: 0).toString()
        "print", "printf" -> a.joinToString("") { str(it) }
        "urlquery" -> java.net.URLEncoder.encode(str(a.getOrNull(0)), "UTF-8")
        else -> a.firstOrNull()
    }

    fun truthy(v: Any?): Boolean = when (v) {
        null -> false
        is List<*> -> v.isNotEmpty()
        is Boolean -> v
        else -> v.toString().isNotEmpty()
    }

    fun str(v: Any?): String = when (v) {
        null -> ""
        is List<*> -> v.joinToString(",")
        else -> v.toString()
    }

    private fun list(v: Any?): List<Any?> = when (v) {
        null -> emptyList()
        is List<*> -> v
        is String -> if (v.isEmpty()) emptyList() else listOf(v)
        else -> listOf(v)
    }
}
