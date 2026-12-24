package fr.lillite.partage.search.irc

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

/**
 * LF-21: a tracker definition in the public format of autodl-irssi (« .tracker » files, read as
 * TrackerXmlParser.pm reads them): the settings the user fills in (a key, a passkey…), the IRC
 * servers, channels and announcers, how an announce line is read (one line or several), what is
 * built from it (the torrent's address with the account's key) and the lines to ignore. Read with
 * jsoup's XML parser: no DTD, no external entity is ever fetched.
 */
class AutodlTracker(
    val type: String,
    val shortName: String,
    val longName: String,
    val siteName: String,
    val settings: List<Setting>,
    val servers: List<Server>,
    val linePatterns: List<Extract>,
    val multiLinePatterns: List<Extract>,
    val lineMatched: List<Step>,
    val ignore: List<Pattern>,
    /** The definition's help texts (« description » tags), shown above its settings. */
    val descriptions: List<String> = emptyList(),
) {
    /** A value the user gives (TYPE textbox, bool, integer) or a text shown (description). */
    data class Setting(val name: String, val type: String, val defaultValue: String, val isDownloadVar: Boolean, val tag: String)

    /** A server (or IRC network), its channels and the nicknames that announce there (comma lists). */
    data class Server(val name: String, val channels: List<String>, val announcers: List<String>)

    /** A regular expression; [expected] false: the step applies when it does not match (ignore lines). */
    data class Pattern(val regex: Regex, val expected: Boolean)

    /** Matches [pattern] on a line, or on [srcvar], and stores the groups in [vars] in order. */
    data class Extract(val pattern: Pattern, val vars: List<String>, val optional: Boolean, val srcvar: String?)

    /** One step of « linematched », run in order once an announce was read. */
    sealed class Step {
        /** Builds the variable (or the HTTP header, [http]) [name] from strings, variables and URL-encoded variables. */
        data class Var(val name: String, val parts: List<Part>, val http: Boolean) : Step()

        data class DoExtract(val extract: Extract) : Step()

        data class ExtractOne(val extracts: List<Extract>) : Step()

        data class ExtractTags(val srcvar: String, val split: Regex, val setVarIfs: List<SetVarIf>, val ignore: List<Pattern>) : Step()

        data class VarReplace(val name: String, val srcvar: String, val regex: Regex, val replace: String) : Step()

        data class SetRegex(val srcvar: String, val regex: Regex, val varName: String, val newValue: String) : Step()

        data class If(val srcvar: String, val regex: Regex, val children: List<Step>) : Step()
    }

    sealed class Part {
        data class Text(val value: String) : Part()

        data class Variable(val name: String) : Part()

        data class Encoded(val name: String) : Part()

        data class Delta(val idName: String, val deltaName: String) : Part()
    }

    data class SetVarIf(val varName: String, val value: String?, val regex: Regex?, val newValue: String?)

    class Invalid(message: String) : Exception(message)

    // one reader per element of the format, side by side as in TrackerXmlParser.pm
    @Suppress("TooManyFunctions")
    companion object {
        /** Longest definition read (the public ones are a few kilobytes). */
        const val MAX_BYTES = 256 * 1024

        /** Reads a definition; throws [Invalid] with the reason when it is not one. */
        fun parse(xml: String): AutodlTracker {
            xml.takeIf { it.length <= MAX_BYTES }.need("définition trop grande")
            val doc = Jsoup.parse(xml, "", Parser.xmlParser())
            val root = doc.selectFirst("trackerinfo").need("pas de trackerinfo")
            val info = root.child("parseinfo").need("pas de parseinfo")
            val lines = info.child("linepatterns")?.let { extracts(it, "linepatterns") }.orEmpty()
            val multi = info.child("multilinepatterns")?.let { extracts(it, "multilinepatterns") }.orEmpty()
            if (lines.isEmpty() && multi.isEmpty()) throw Invalid("aucun motif de ligne")
            return AutodlTracker(
                root.attr("type"), root.attr("shortName"), root.attr("longName"), root.attr("siteName"),
                settings(root), servers(root), lines, multi,
                steps(info.child("linematched").need("pas de linematched")),
                info.child("ignore")?.children()?.filter { it.tagName() == "regex" }?.map(::pattern).orEmpty(),
                descriptions(root),
            )
        }

        /** The help texts of the settings (TrackerXmlParser: the « text » of description tags). */
        private fun descriptions(root: Element): List<String> = root.child("settings")?.children().orEmpty()
            .filter { it.tagName() in setOf("description", "gazelle_description", "cookie_description") }
            .map { it.attr("text").trim() }.filter { it.isNotEmpty() }

        private fun settings(root: Element): List<Setting> {
            val el = root.child("settings").need("pas de settings")
            // added by autodl to every tracker (TrackerXmlParser.parseSettings)
            val base = listOf(
                Setting("enabled", "bool", "true", false, ""),
                Setting("upload-delay-secs", "integer", "0", false, ""),
                Setting("force-ssl", "bool", "false", false, ""),
            )
            return base + el.children().mapNotNull(::setting)
        }

        /** The short tags of autodl (gazelle_authkey, passkey, cookie…) and their names, as initializeSetting gives them. */
        private fun setting(e: Element): Setting? {
            val tag = e.tagName()
            val (type, name) = when (tag) {
                "gazelle_description", "description", "cookie_description" -> "description" to e.attr("name")
                "gazelle_authkey", "authkey" -> "textbox" to (e.attr("name").ifEmpty { "authkey" })
                "gazelle_torrent_pass" -> "textbox" to (e.attr("name").ifEmpty { "torrent_pass" })
                "passkey" -> "textbox" to (e.attr("name").ifEmpty { "passkey" })
                "cookie" -> "textbox" to (e.attr("name").ifEmpty { "cookie" })
                "delta" -> "integer" to (e.attr("name").ifEmpty { "delta" })
                "integer", "textbox" -> tag to e.attr("name")
                else -> e.attr("type") to e.attr("name")
            }
            val t = e.attr("type").ifEmpty { type }
            if (t !in setOf("bool", "textbox", "integer", "delta", "description")) throw Invalid("réglage inconnu : $t")
            if (t != "description" && name.isEmpty()) throw Invalid("réglage sans nom")
            return if (name.isEmpty()) null else Setting(name, t, e.attr("defaultValue"), e.attr("isDownloadVar") != "false", tag)
        }

        private fun servers(root: Element): List<Server> {
            val list = root.child("servers")?.children()?.filter { it.tagName() == "server" }.orEmpty().flatMap { e ->
                // one IRC word each: a space or a line break in a name would make the line another command
                val channels = e.attr("channelNames").split(',').map { it.trim() }.filter(::ircWord)
                val announcers = e.attr("announcerNames").split(',').map { it.trim() }.filter(::ircWord)
                if (channels.isEmpty() || announcers.isEmpty()) throw Invalid("serveur sans salon ou sans annonceur")
                val names = e.attr("serverNames").split(',').map { it.trim().lowercase() } + e.attr("network").trim().lowercase()
                names.filter { it.isNotEmpty() }.map { Server(it, channels, announcers) }
            }
            if (list.isEmpty()) throw Invalid("aucun serveur")
            return list
        }

        private fun extracts(e: Element, what: String): List<Extract> {
            val l = e.children().filter { it.tagName() == "extract" }.map(::extract)
            if (l.isEmpty()) throw Invalid("$what vide")
            return l
        }

        private fun extract(e: Element): Extract {
            val regex = e.child("regex").need("extract sans regex")
            val vars = e.child("vars")?.children()?.filter { it.tagName() == "var" }?.map { v -> v.attr("name").ifEmpty { throw Invalid("var sans nom") } }
                .need("extract sans vars")
            return Extract(pattern(regex), vars, e.attr("optional") == "true", e.attr("srcvar").ifEmpty { null })
        }

        private fun pattern(e: Element, flags: Set<RegexOption> = emptySet()): Pattern =
            Pattern(regex(e.attr("value"), flags), e.attr("expected") != "false")

        /** Perl's regular expressions as Java reads them; a broken one makes the whole definition refused. */
        private fun regex(s: String, flags: Set<RegexOption> = emptySet()): Regex =
            runCatching { Regex(s, flags) }.getOrElse { throw Invalid("expression invalide : ${it.message}") }

        private val CI = setOf(RegexOption.IGNORE_CASE)

        private fun Element.child(name: String): Element? = children().firstOrNull { it.tagName() == name }

        private fun <T> T?.need(why: String): T = this ?: throw Invalid(why)

        /** A channel or a nickname as IRC takes it: not empty, no space, no control character. */
        fun ircWord(s: String): Boolean = s.isNotEmpty() && s.none { it.isWhitespace() || it.isISOControl() || it == ',' }

        private fun steps(root: Element): List<Step> = root.children().map { e ->
            when (e.tagName()) {
                "var", "http" -> Step.Var(e.attr("name").ifEmpty { throw Invalid("var sans nom") }, e.children().map(::part), e.tagName() == "http")

                "extract" -> Step.DoExtract(extract(e))

                "extractone" -> Step.ExtractOne(e.children().filter { it.tagName() == "extract" }.map(::extract))

                "extracttags" -> Step.ExtractTags(
                    e.attr("srcvar"), regex(e.attr("split")),
                    e.children().filter { it.tagName() == "setvarif" }.map(::setVarIf),
                    e.children().filter { it.tagName() == "regex" }.map { pattern(it) },

                )

                "varreplace" -> Step.VarReplace(e.attr("name"), e.attr("srcvar"), regex(e.attr("regex")), e.attr("replace"))

                "setregex" -> Step.SetRegex(e.attr("srcvar"), regex(e.attr("regex"), CI), e.attr("varName"), e.attr("newValue"))

                "if" -> Step.If(e.attr("srcvar"), regex(e.attr("regex"), CI), steps(e))

                else -> throw Invalid("balise inconnue : ${e.tagName()}")
            }
        }

        private fun part(e: Element): Part = when (e.tagName()) {
            "var" -> Part.Variable(e.attr("name").ifEmpty { throw Invalid("var sans nom") })
            "varenc" -> Part.Encoded(e.attr("name").ifEmpty { throw Invalid("varenc sans nom") })
            "string" -> Part.Text(e.attr("value"))
            "delta" -> Part.Delta(e.attr("idName"), e.attr("deltaName"))
            else -> throw Invalid("balise inconnue : ${e.tagName()}")
        }

        private fun setVarIf(e: Element) = SetVarIf(
            e.attr("varName"), e.attr("value").takeIf { e.hasAttr("value") },
            e.attr("regex").takeIf { e.hasAttr("regex") }?.let { regex(it, CI) }, e.attr("newValue").takeIf { e.hasAttr("newValue") },
        )
    }
}
