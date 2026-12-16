package fr.lillite.partage.ed2k

import org.dkf.jed2k.DownloadingPiece
import org.dkf.jed2k.Peer
import org.dkf.jed2k.PeerConnection.PeerSpeed
import org.dkf.jed2k.PiecePicker
import org.dkf.jed2k.Transfer
import org.dkf.jed2k.data.PieceBlock
import org.dkf.jed2k.protocol.BitField
import org.dkf.jed2k.protocol.Endpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket #152 : réparation AICH avec aMule bloquée.
 *
 * 1. En fin de téléchargement, un bloc est demandé à deux sources. L'une l'écrit ; quand la
 *    connexion de l'autre tombe, l'annulation de sa demande remettait le bloc à « libre » : la
 *    partie déjà vérifiée (et en attente des données AICH) était retéléchargée en partie, puis la
 *    réparation réécrivait les mêmes blocs et la partie n'était plus jamais vérifiée.
 * 2. Une source complète (OP_FILESTATUS sans liste de parties) n'était jamais gardée pour
 *    l'AICH : coupée aussitôt, la réparation attendait jusqu'à 90 s.
 * 3. Une demande faite avant la remise à neuf d'une partie (réparation AICH) ne doit pas annuler
 *    les demandes faites ensuite sur la nouvelle partie.
 */
class BlocDejaEcritTest {
    private val a = Peer(Endpoint(0x0100007F, 4662))
    private val b = Peer(Endpoint(0x0200007F, 4662))

    @Test fun aBlockWrittenByOneSourceStaysWrittenWhenTheOtherGoesAway() {
        val piece = DownloadingPiece(0, 3)
        piece.requestBlock(1, a, PeerSpeed.SLOW)
        piece.requestBlock(1, b, PeerSpeed.SLOW) // end game
        assertTrue(piece.writeBlock(1))
        piece.abortDownloading(1, b) // b's connection closes: its request is dropped
        assertTrue("bloc en cours d'écriture remis à libre", piece.blocks[1].isWriting)
        piece.finishBlock(1)
        assertTrue(piece.blocks[1].isFinished)
    }

    @Test fun aFinishedBlockStaysFinishedWhenTheOtherSourceGoesAway() {
        val piece = DownloadingPiece(0, 3)
        piece.requestBlock(1, a, PeerSpeed.SLOW)
        piece.requestBlock(1, b, PeerSpeed.SLOW) // end game
        assertTrue(piece.writeBlock(1))
        piece.finishBlock(1)
        piece.abortDownloading(1, b) // b's request outlived a's write
        assertTrue("bloc écrit remis à libre", piece.blocks[1].isFinished)
    }

    @Test fun aRequestedBlockIsFreedWhenItsSourceGoesAway() {
        val piece = DownloadingPiece(0, 3)
        piece.requestBlock(2, a, PeerSpeed.SLOW)
        piece.abortDownloading(2, a)
        assertTrue(piece.blocks[2].isFree)
    }

    @Test fun aFailedDiskWriteFreesTheBlock() {
        val piece = DownloadingPiece(0, 3)
        piece.requestBlock(0, a, PeerSpeed.SLOW)
        assertTrue(piece.writeBlock(0))
        piece.abortDownloading(0, null) // Transfer.onBlockWriteCompleted with an error
        assertTrue(piece.blocks[0].isFree)
    }

    @Test fun aCompleteSourceHasEveryPartWaitingForAich() {
        val complete = BitField() // OP_FILESTATUS with 0 parts
        assertTrue("source complète", Transfer.hasAnyOf(listOf(1), complete))
        val some = BitField(3).apply { setBit(0) }
        assertTrue(Transfer.hasAnyOf(listOf(0), some))
        assertFalse(Transfer.hasAnyOf(listOf(1, 2), some))
        assertFalse(Transfer.hasAnyOf(emptyList(), complete))
        assertFalse(Transfer.hasAnyOf(listOf(1), null))
    }

    @Test fun aRequestMadeBeforeARepairDoesNotTouchTheRepairedPart() {
        val picker = PiecePicker(1, 3)
        val old = mutableListOf<PieceBlock>()
        picker.pickPieces(old, 3, a, PeerSpeed.SLOW)
        val oldPiece = picker.getDownloadingPiece(0)
        picker.restorePiece(0) // hash failed: the part starts again for the repair
        val now = mutableListOf<PieceBlock>()
        picker.pickPieces(now, 3, b, PeerSpeed.SLOW)
        assertEquals(old.first().pieceBlock, now.first().pieceBlock)
        picker.abortDownload(old.first(), a, oldPiece) // a's old connection closes
        assertTrue("demande de la nouvelle partie annulée", picker.getDownloadingPiece(0).blocks[now.first().pieceBlock].isRequested)
    }
}
