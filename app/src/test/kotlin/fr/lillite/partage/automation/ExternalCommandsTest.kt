package fr.lillite.partage.automation

import org.junit.Assert.assertEquals
import org.junit.Test

/** CF-87: what the state sent to every app says of a command. */
class ExternalCommandsTest {
    @Test
    fun onlyOurOwnWordsReachEveryApp() {
        assertEquals("ok", ExternalCommands.resultForAll(Result.success("ok")))
        assertEquals("erreur : profil inconnu", ExternalCommands.resultForAll(Result.failure(ExternalCommands.Refused("profil inconnu"))))
        // the message of any other error may name a file, a link or a path
        val inside = java.io.FileNotFoundException("/storage/emulated/0/Download/Vacances.mkv")
        assertEquals("erreur : FileNotFoundException", ExternalCommands.resultForAll(Result.failure(inside)))
    }

    @Test
    fun aTextThatIsNoCommandIsNotRepeated() {
        assertEquals("lien", ExternalCommands.commandForAll("lien"))
        assertEquals("inconnue", ExternalCommands.commandForAll("magnet:?xt=urn:btih:essai"))
    }
}
