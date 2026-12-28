package fr.lillite.partage.ed2k

import fr.lillite.partage.core.chat.Attachment
import fr.lillite.partage.core.chat.MessageState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Conversations kept on disk (CF-1): everything a message carries comes back, attachments included. */
class ChatStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun attachmentsComeBackAfterARestart() {
        val photo = Attachment("photo d'été.jpg", 123_456, "0123456789abcdef0123456789abcdef", "image/jpeg")
        val film = Attachment("film 1/2.mkv", 5_000_000_000, "ff", "video/x-matroska")
        val list = listOf(
            Conversation(
                key = "abc", name = "Contact", host = "10.0.0.1", port = 4662, unread = 1, partage = true,
                messages = listOf(
                    ChatMessage(true, "deux fichiers\tet un onglet", time = 5, id = 1, state = MessageState.READ, sentAt = 4, attachments = listOf(photo, film)),
                    ChatMessage(false, "merci", time = 6, id = 2, state = MessageState.SENT, sentAt = 6),
                ),
            ),
        )
        val f = File(tmp.root, "conversations.tsv")
        ChatStore(f).saveNow(list)
        assertEquals(list, ChatStore(f).load())
    }
}
