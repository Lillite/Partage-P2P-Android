package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.i18n.Texts
import org.junit.Assert.assertEquals
import org.junit.Test

/** PN-34: what the torrent's log says of a move or a rename refused, as it is shown. */
class TextesDeplacementTest {
    @Test
    fun theReasonIsWrittenInPlainFrench() {
        assertEquals("Des fichiers du même nom existent déjà dans /films : rien n'est déplacé", Texts.get("bt.move.exists", "/films"))
        assertEquals("a.mkv existe déjà : rien n'est renommé", Texts.get("bt.rename.exists", "a.mkv"))
    }
}
