package fr.lillite.partage

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Un journal ou une conversation de plusieurs Mo se copie et se partage sans fermer l'appli (limite Binder d'environ 1 Mo). */
class TexteLongTest {
    private val instr = InstrumentationRegistry.getInstrumentation()

    /** Garde ce qui serait ouvert, au lieu d'ouvrir le menu de partage. */
    private class Garde(base: Context) : ContextWrapper(base) {
        val ouverts = ArrayList<Intent>()
        override fun startActivity(intent: Intent) { ouverts += intent }
        fun envoi(): Intent = IntentCompat.getParcelableExtra(ouverts.single(), Intent.EXTRA_INTENT, Intent::class.java)!!
    }

    private fun surLEcran(action: (Garde) -> Unit): Garde {
        val ctx = Garde(instr.targetContext)
        instr.runOnMainSync { action(ctx) }
        return ctx
    }

    private fun fichier(ctx: Garde): String {
        val uri = IntentCompat.getParcelableExtra(ctx.envoi(), Intent.EXTRA_STREAM, Uri::class.java)!!
        return ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    @Test fun unTexteTropLongPartEnFichierEntier() {
        val long = "ligne é\n".repeat(400_000)
        // prémisse : tel quel, ce texte fait bien échouer le presse-papiers d'Android
        var refuse = false
        instr.runOnMainSync {
            refuse = runCatching {
                instr.targetContext.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("x", long))
            }.isFailure
        }
        assertTrue("prémisse : Android devrait refuser ce texte", refuse)
        var copie = true
        val c = surLEcran { copie = TextOut.copy(it, "Journal", long) }
        assertFalse(copie)
        assertEquals(long, fichier(c))
        val p = surLEcran { TextOut.share(it, "Conversation", long) }
        assertNull(p.envoi().getStringExtra(Intent.EXTRA_TEXT))
        assertEquals(long, fichier(p))
    }

    @Test fun unTexteCourtResteDuTexte() {
        val ctx = surLEcran { TextOut.share(it, "Lien", "ed2k://|file|a|1|x|/", subject = "Sujet") }
        assertEquals("ed2k://|file|a|1|x|/", ctx.envoi().getStringExtra(Intent.EXTRA_TEXT))
        assertEquals("Sujet", ctx.envoi().getStringExtra(Intent.EXTRA_SUBJECT))
        var copie = false
        surLEcran { copie = TextOut.copy(it, "Lien", "court") }
        assertTrue(copie)
    }
}
