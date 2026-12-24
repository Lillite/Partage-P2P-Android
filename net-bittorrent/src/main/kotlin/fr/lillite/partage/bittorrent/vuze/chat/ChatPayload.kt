package fr.lillite.partage.bittorrent.vuze.chat

import fr.lillite.partage.bittorrent.i2p.Bencode

/**
 * LF-18: what a BiglyBT chat message carries (BuddyPluginBeta.ChatInstance.sendMessage): the text
 * [message], the author's [nick], the previous message's id and a sequence number ([previous],
 * [sequence]), BiglyBT's flags [flags]. Read: everything BiglyBT may send is accepted (unknown keys
 * ignored). Written: only the text, the nickname and the chain; never BiglyBT's time-zone offset
 * (« zo ») nor a friend key (« f_pk »), which would tell more about the author than the text.
 */
class ChatPayload(
    val message: String,
    val nick: String,
    val previous: ByteArray? = null,
    val sequence: Long? = null,
    val flags: Map<*, *>? = null,
) {
    fun encode(): ByteArray {
        val m = LinkedHashMap<String, Any>()
        m["msg"] = message.toByteArray(Charsets.UTF_8)
        m["nick"] = nick.toByteArray(Charsets.UTF_8)
        if (previous != null && sequence != null) {
            m["pre"] = previous
            m["seq"] = sequence
        }
        return Bencode.encode(m)
    }

    companion object {
        /** Longest nickname shown (ours: BiglyBT sets no limit, a long one would hide the text). */
        const val MAX_NICK = 32

        /** A payload received, or null when [content] is not one (a control message, garbage). */
        fun decode(content: ByteArray): ChatPayload? {
            val m = MsgSyncWire.decodeMap(content) ?: return null
            val msg = MsgSyncWire.bytes(m, "msg")?.toString(Charsets.UTF_8) ?: return null
            val nick = MsgSyncWire.bytes(m, "nick")?.toString(Charsets.UTF_8).orEmpty().take(MAX_NICK)
            return ChatPayload(msg, nick, MsgSyncWire.bytes(m, "pre"), MsgSyncWire.long(m, "seq"), m["f"] as? Map<*, *>)
        }
    }
}
