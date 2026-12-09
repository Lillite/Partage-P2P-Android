package fr.lillite.partage.core

import fr.lillite.partage.core.SearchExpr.And
import fr.lillite.partage.core.SearchExpr.Not
import fr.lillite.partage.core.SearchExpr.Or
import fr.lillite.partage.core.SearchExpr.Term

/**
 * A search text with eMule's operators: words side by side must all be there, AND says the
 * same, OR gives alternatives, NOT excludes (« a NOT b »), quotes keep a phrase together and
 * parentheses group. Operators are in capitals, as in eMule, so « or » stays a plain word.
 * Precedence as eMule's parser: NOT before AND before OR.
 */
sealed interface SearchExpr {
    fun matches(normalizedTitle: String): Boolean

    data class Term(val text: String) : SearchExpr {
        private val norm = normalize(text)
        override fun matches(normalizedTitle: String) = norm.isEmpty() || containsWords(normalizedTitle, norm)
    }

    data class And(val items: List<SearchExpr>) : SearchExpr {
        override fun matches(normalizedTitle: String) = items.all { it.matches(normalizedTitle) }
    }

    data class Or(val items: List<SearchExpr>) : SearchExpr {
        override fun matches(normalizedTitle: String) = items.any { it.matches(normalizedTitle) }
    }

    /** [base] without [excluded]; a leading NOT has [base] null (everything but). */
    data class Not(val base: SearchExpr?, val excluded: SearchExpr) : SearchExpr {
        override fun matches(normalizedTitle: String) = (base?.matches(normalizedTitle) ?: true) && !excluded.matches(normalizedTitle)
    }

    companion object {
        
        /** True when the text uses an operator, a quote or a parenthesis (more than a word list). */
        fun isAdvanced(text: String): Boolean =
            text.contains('"') || text.contains('(') || hasOperator(text)

        fun parse(text: String): SearchExpr = Parser(searchTokens(text)).parse()

        /** Words that must or may be there (never the excluded ones): for relevance and keyword choice. */
        fun positiveTerms(e: SearchExpr): List<String> = when (e) {
            is Term -> normalize(e.text).split(' ').filter { it.isNotEmpty() }
            is And -> e.items.flatMap { positiveTerms(it) }
            is Or -> e.items.flatMap { positiveTerms(it) }
            is Not -> e.base?.let { positiveTerms(it) }.orEmpty()
        }

        /** Words every match must contain (AND branches only): what Kad can look up. */
        fun requiredTerms(e: SearchExpr): List<String> = when (e) {
            is Term -> normalize(e.text).split(' ').filter { it.isNotEmpty() }
            is And -> e.items.flatMap { requiredTerms(it) }
            is Or -> emptyList()
            is Not -> e.base?.let { requiredTerms(it) }.orEmpty()
        }

        /** A word-boundary containment: « star » finds « star wars » and « stars », as eMule's substring match does. */
        internal fun containsWords(title: String, phrase: String): Boolean = title.contains(phrase)

    }
}

private sealed interface Tok {
    data class Word(val text: String) : Tok
    data class Op(val name: String) : Tok
    data object Open : Tok
    data object Close : Tok
}

private fun searchTokens(text: String): List<Tok> {
    val out = ArrayList<Tok>()
    var i = 0
    val sb = StringBuilder()
    fun flush() {
        if (sb.isEmpty()) return
        val w = sb.toString(); sb.clear()
        out += if (w in OPERATORS) Tok.Op(w) else Tok.Word(w)
    }
    while (i < text.length) {
        val c = text[i]
        when {
            c == '"' -> {
                flush()
                val end = text.indexOf('"', i + 1).let { if (it < 0) text.length else it }
                val phrase = text.substring(i + 1, end).trim()
                if (phrase.isNotEmpty()) out += Tok.Word(phrase)
                i = end
            }
            c == '(' -> { flush(); out += Tok.Open }
            c == ')' -> { flush(); out += Tok.Close }
            c.isWhitespace() -> flush()
            else -> sb.append(c)
        }
        i++
    }
    flush()
    return out
}

private class Parser(val toks: List<Tok>) {
    var pos = 0
    fun peek() = toks.getOrNull(pos)

    fun parse(): SearchExpr {
        val e = or() ?: Term("")
        return e
    }

    private fun or(): SearchExpr? {
        val items = ArrayList<SearchExpr>()
        and()?.let { items += it }
        while (peek() == Tok.Op("OR")) {
            pos++
            and()?.let { items += it }
        }
        return when (items.size) { 0 -> null; 1 -> items[0]; else -> Or(items) }
    }

    private fun and(): SearchExpr? {
        val items = ArrayList<SearchExpr>()
        while (true) {
            val t = peek() ?: break
            if (t == Tok.Close || t == Tok.Op("OR")) break
            if (t == Tok.Op("AND")) { pos++; continue }
            if (t == Tok.Op("NOT")) {
                // « a b NOT c »: c is excluded from what comes before
                pos++
                val ex = primary() ?: continue
                val base = when (items.size) { 0 -> null; 1 -> items[0]; else -> And(items.toList()) }
                items.clear()
                items += Not(base, ex)
                continue
            }
            primary()?.let { items += it } ?: break
        }
        return when (items.size) { 0 -> null; 1 -> items[0]; else -> And(items) }
    }

    private fun primary(): SearchExpr? {
        return when (val t = peek()) {
            is Tok.Word -> { pos++; Term(t.text) }
            Tok.Open -> {
                pos++
                val e = or()
                if (peek() == Tok.Close) pos++
                e
            }
            else -> null
        }
    }
}

private val OPERATORS = setOf("AND", "OR", "NOT")

private fun hasOperator(text: String) = searchTokens(text).any { it is Tok.Op }
