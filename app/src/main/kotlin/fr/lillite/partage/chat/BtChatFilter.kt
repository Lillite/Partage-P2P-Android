package fr.lillite.partage.chat

import fr.lillite.partage.bittorrent.vuze.chat.VuzeChat
import fr.lillite.partage.core.chat.SpamTraps

/**
 * LF-20: what a room shows. A blocked author's messages and those holding an unwanted word (the
 * list of Réglages › eMule › Communauté, read through disguised letters) are hidden, counted, and
 * shown again on demand: nothing is thrown away in silence. Our own messages always show.
 */
object BtChatFilter {
    data class Shown(val lines: List<VuzeChat.Line>, val hidden: Int)

    fun apply(lines: List<VuzeChat.Line>, blocked: Set<String>, words: List<String>, showHidden: Boolean): Shown {
        val keep = lines.filter { it.mine || (it.author !in blocked && !unwanted(it.text + " " + it.nick, words)) }
        return Shown(if (showHidden) lines else keep, lines.size - keep.size)
    }

    fun unwanted(text: String, words: List<String>): Boolean {
        val folded = SpamTraps.fold(text).lowercase()
        return words.map { it.trim().lowercase() }.any { it.isNotEmpty() && it in folded }
    }
}
