package fr.lillite.partage

import android.content.ContentValues
import android.os.Build
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fr.lillite.partage.files.openToReplace
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Saving over a bigger file leaves nothing of it: Android 10 and later no longer empty it by themselves. */
@RunWith(AndroidJUnit4::class)
class EcraserFichierTest {
    @Test fun unFichierPlusCourtRemplaceEntierementLAncien() {
        assumeTrue("MediaStore.Downloads date d'Android 10", Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        val values = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, "essai-remplacement-${System.nanoTime()}.bin") }
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        try {
            resolver.openToReplace(uri)!!.use { it.write(ByteArray(5_000) { 1 }) }
            resolver.openToReplace(uri)!!.use { it.write(ByteArray(100) { 2 }) }
            val read = resolver.openInputStream(uri)!!.use { it.readBytes() }
            assertEquals(100, read.size)
            assertEquals(setOf<Byte>(2), read.toSet())
        } finally {
            resolver.delete(uri, null, null)
        }
    }
}
