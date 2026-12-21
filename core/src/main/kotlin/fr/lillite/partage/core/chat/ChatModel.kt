package fr.lillite.partage.core.chat

import fr.lillite.partage.core.i18n.Texts

/**
 * Where a message we wrote stands, shared by every chat of the app (eMule, the Partage P2P
 * directory, the BitTorrent chat). RECEIVED and READ only come back from another Partage P2P:
 * plain eMule, aMule or BiglyBT clients never send receipts, so their messages stop at SENT.
 */
enum class MessageState(private val labelKey: String) {
    /** Waiting in the outbox: the contact is not connected; retried on its own. */
    QUEUED("chat.state.queued"),
    /** Written on a live connection. */
    SENT("chat.state.sent"),
    /** The other app confirmed it has the message. */
    RECEIVED("chat.state.received"),
    /** The other user opened the conversation. */
    READ("chat.state.read"),
    /** Given up (a plain client never reachable for a long time); can be sent again. */
    FAILED("chat.state.failed"),
    ;

    /** In the user's language (CF-62). */
    val label: String get() = Texts.get(labelKey)

    /** True when [other] is a later stage (states only move forward, never back). */
    fun before(other: MessageState): Boolean = other != FAILED && ordinal < other.ordinal

    companion object {
        fun of(name: String?): MessageState = entries.firstOrNull { it.name == name } ?: SENT
    }
}

/**
 * A file sent with a message. The file itself goes by the network's own transfer (eMule: an
 * ed2k download from the sender, who shares it with that contact only); the message only
 * carries what is needed to fetch and check it.
 */
data class Attachment(
    val name: String,
    val size: Long,
    /** Content hash used to fetch it (eMule: MD4, 32 hex characters). */
    val hash: String,
    val mime: String = "",
) {
    init {
        require(size >= 0) { Texts.get("chat.negativeSize") }
    }

    val isImage: Boolean get() = mime.startsWith("image/") || ext in IMAGE
    val isVideo: Boolean get() = mime.startsWith("video/") || ext in VIDEO
    val isAudio: Boolean get() = mime.startsWith("audio/") || ext in AUDIO
    private val ext: String get() = name.substringAfterLast('.', "").lowercase()

    companion object {
        const val MAX_PER_MESSAGE = 10
        const val MAX_NAME = 255
        private val IMAGE = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "bmp")
        private val VIDEO = setOf("mp4", "mkv", "avi", "mov", "webm", "m4v")
        private val AUDIO = setOf("mp3", "m4a", "flac", "ogg", "opus", "wav", "aac")
    }
}

/** Random 64-bit message ids (never 0, which means "no id": a message from a plain client). */
object MessageIds {
    private val rnd = java.security.SecureRandom()
    fun next(): Long {
        while (true) { val v = rnd.nextLong(); if (v != 0L) return v }
    }
}
