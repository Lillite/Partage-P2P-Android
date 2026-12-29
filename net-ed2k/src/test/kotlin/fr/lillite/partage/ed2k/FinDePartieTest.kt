package fr.lillite.partage.ed2k

import org.dkf.jed2k.DownloadingPiece
import org.dkf.jed2k.Peer
import org.dkf.jed2k.PeerConnection.PeerSpeed
import org.dkf.jed2k.data.PieceBlock
import org.dkf.jed2k.protocol.Endpoint
import org.junit.Assert.assertEquals
import org.junit.Test

/** ED-79 : en fin de partie, une source ne reçoit jamais deux fois la demande d'un bloc qu'elle attend déjà. */
class FinDePartieTest {
    private fun peer(n: Int) = Peer(Endpoint.fromString("10.77.0.$n", 4662))
    private fun DownloadingPiece.pick(p: Peer, speed: PeerSpeed) = ArrayList<PieceBlock>().also { pickBlocks(it, 1, p, speed, true) }.size

    @Test fun aBlockIsNeverAskedTwiceToTheSameSource() {
        val piece = DownloadingPiece(0, 1)
        val a = peer(1)
        val b = peer(2)
        val c = peer(3)
        assertEquals("a demande le bloc", 1, piece.pick(a, PeerSpeed.SLOW))
        assertEquals("b, plus rapide, le redemande", 1, piece.pick(b, PeerSpeed.MEDIUM))
        piece.abortDownloading(0, b)
        assertEquals("a l'attend déjà", 0, piece.pick(a, PeerSpeed.FAST))
        assertEquals("c peut le prendre", 1, piece.pick(c, PeerSpeed.FAST))
        piece.abortDownloading(0, a)
        piece.abortDownloading(0, c)
        assertEquals("a l'a rendu : il peut le reprendre", 1, piece.pick(a, PeerSpeed.SLOW))
    }
}
