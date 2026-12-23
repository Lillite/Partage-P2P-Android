package fr.lillite.partage

import android.os.Build
import android.view.View
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fr.lillite.partage.diag.ViewLocationHolderFix
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.ref.WeakReference

/**
 * PF-E4 : sur Android 9, un groupe trié pour l'accessibilité reste retenu par le réservoir
 * statique des ViewLocationHolder ; après ViewLocationHolderFix.flush, il ne l'est plus.
 * (Le contrôle de bout en bout est NavigationTest.chaquePageEstLibereeApresUneRotation.)
 */
@RunWith(AndroidJUnit4::class)
class ViewLocationHolderFixTest {
    @Suppress("ExplicitGarbageCollectionCall") // voulu : on force le ramasse-miettes pour voir si le groupe est libéré
    @Test
    fun leReservoirDAndroid9NeGardePlusLEcran() {
        assumeTrue("fuite propre à Android 9", Build.VERSION.SDK_INT == Build.VERSION_CODES.P)
        val instr = InstrumentationRegistry.getInstrumentation()
        val ctx = instr.targetContext
        var ref: WeakReference<FrameLayout>? = null
        instr.runOnMainSync {
            val ecran = FrameLayout(ctx)
            // autant d'enfants que de places : chaque place du réservoir prend « ecran » pour racine
            repeat(ViewLocationHolderFix.POOL_SIZE) { ecran.addView(View(ctx)) }
            ecran.addChildrenForAccessibility(ArrayList())
            ref = WeakReference(ecran)
        }
        // le défaut existe bien : sans le remède, le réservoir garde l'écran
        libere(ref, 2_000)
        assertNotNull("prémisse : le réservoir d'Android 9 devrait garder l'écran avant le remède", ref?.get())
        instr.runOnMainSync { ViewLocationHolderFix.flush(ctx) }
        libere(ref, 10_000)
        assertNull("le réservoir d'accessibilité d'Android 9 garde encore l'écran", ref?.get())
    }

    @Suppress("ExplicitGarbageCollectionCall")
    private fun libere(ref: WeakReference<*>?, ms: Long) {
        val limite = System.currentTimeMillis() + ms
        while (ref?.get() != null && System.currentTimeMillis() < limite) {
            Runtime.getRuntime().gc()
            Runtime.getRuntime().runFinalization()
            Thread.sleep(100)
        }
    }
}
