package fr.lillite.partage.core.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OrganizerTest {
    @Test fun movies() {
        assertEquals("Films/The Big Lebowski (1998)", Organizer.folderFor("The.Big.Lebowski.1998.1080p.BluRay.x264-GRP.mkv"))
    }

    @Test fun series() {
        assertEquals("Séries/Breaking Bad/Saison 2", Organizer.folderFor("Breaking.Bad.S02E05.720p.WEB-DL.mkv"))
    }

    @Test fun musicFromTagsThenName() {
        assertEquals("Musique/Daft Punk/Discovery (2001)", Organizer.folderFor("01 One More Time.mp3", tags = Organizer.Tags("Daft Punk", "Discovery", 2001)))
        assertEquals("Musique/Daft Punk/Discovery", Organizer.folderFor("Daft Punk - Discovery - 01 - One More Time.mp3"))
    }

    @Test fun otherKinds() {
        assertEquals("Livres", Organizer.folderFor("Un livre.epub"))
        assertEquals("Logiciels", Organizer.folderFor("setup-tool.exe"))
    }

    @Test fun unknownStays() {
        assertNull(Organizer.folderFor("notes.xyz"))
    }

    @Test fun safeNames() {
        assertEquals("AC DC Back in Black", Organizer.safe("AC/DC: Back in Black."))
    }
}
