package fr.lillite.partage.ui

import fr.lillite.partage.ed2k.SafetyVerdict
import fr.lillite.partage.ed2k.ServerEntry
import fr.lillite.partage.ed2k.ServerOrigin
import fr.lillite.partage.ed2k.ServerSafety
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cahier SV, lot D : tableau des serveurs (colonnes, tri, filtres, totaux). */
class ServerTableModelTest {
    private fun row(name: String, host: String, users: Long = 0, files: Long = 0, level: ServerSafety = ServerSafety.SAFE, use: String? = null, ping: Long = 0) =
        ServerRow(ServerEntry(name, host, 4661, users = users, files = files, pingMs = ping), SafetyVerdict(level, if (level == ServerSafety.SAFE) null else "raison"), use)

    private val rows = listOf(
        row("Gros", "1.1.1.1", users = 50_000, files = 20_000_000, ping = 80),
        row("Petit", "2.2.2.2", users = 100, files = 90_000, ping = 20),
        row("Inconnu", "3.3.3.3"),
        row("Douteux", "4.4.4.4", users = 3_000, files = 9_000, level = ServerSafety.RISKY),
        row("Nouveau", "5.5.5.5", users = 10, files = 1_000, level = ServerSafety.CHECKING),
    )

    @Test fun everyColumnHasACellAndAWidth() {
        // SV-19: the twenty columns, in order, and the login choice (SV-30)
        assertEquals(21, ServerColumn.entries.size)
        assertEquals(ServerColumn.TRUST, ServerColumn.entries.first())
        for (r in rows) {
            for (c in ServerColumn.entries) {
                assertTrue("${c.name} ${r.entry.name}", ServerTableModel.cell(c, r).isNotEmpty())
                assertTrue(c.width >= 70)
            }
        }
        assertEquals("Moins sûr", ServerTableModel.cell(ServerColumn.TRUST, rows[3]))
        assertEquals("—", ServerTableModel.cell(ServerColumn.USERS, rows[2]))
        assertEquals("jamais", ServerTableModel.cell(ServerColumn.LAST_SEEN, rows[2]))
        assertEquals("1.1.1.1:4661", ServerTableModel.cell(ServerColumn.ADDRESS, rows[0]))
        assertEquals("🇫🇷Gros", ServerTableModel.cell(ServerColumn.NAME, rows[0], flag = "🇫🇷"))
    }

    @Test fun filesPerUser() {
        assertEquals(400L, ServerTableModel.filesPerUser(rows[0].entry))
        assertEquals(null, ServerTableModel.filesPerUser(rows[2].entry))
    }

    @Test fun sortByUsersBothWaysKeepsUnknownLast() {
        val desc = ServerTableModel.arrange(rows, ServerTableModel.Query("", TrustFilter.ALL, true, ServerColumn.USERS, true)).map { it.entry.name }
        assertEquals(listOf("Gros", "Douteux", "Petit", "Nouveau", "Inconnu"), desc)
        val asc = ServerTableModel.arrange(rows, ServerTableModel.Query("", TrustFilter.ALL, true, ServerColumn.USERS, false)).map { it.entry.name }
        assertEquals(listOf("Nouveau", "Petit", "Douteux", "Gros", "Inconnu"), asc)
    }

    @Test fun sortByPingAndByTrust() {
        assertEquals(listOf("Petit", "Gros"), ServerTableModel.arrange(rows, ServerTableModel.Query("", TrustFilter.ALL, true, ServerColumn.PING, false)).map { it.entry.name }.take(2))
        val trust = ServerTableModel.arrange(rows, ServerTableModel.Query("", TrustFilter.ALL, true, ServerColumn.TRUST, false)).map { it.safety.level }
        assertEquals(listOf(ServerSafety.SAFE, ServerSafety.SAFE, ServerSafety.SAFE, ServerSafety.CHECKING, ServerSafety.RISKY), trust)
        // numbers start from the biggest, words and ping from the smallest
        assertTrue(ServerTableModel.defaultDescending(ServerColumn.FILES))
        assertFalse(ServerTableModel.defaultDescending(ServerColumn.PING))
        assertFalse(ServerTableModel.defaultDescending(ServerColumn.NAME))
    }

    @Test fun filters() {
        // SV-23
        assertEquals(listOf("Douteux"), ServerTableModel.arrange(rows, ServerTableModel.Query("", TrustFilter.RISKY, true, ServerColumn.NAME, false)).map { it.entry.name })
        assertEquals(listOf("Nouveau"), ServerTableModel.arrange(rows, ServerTableModel.Query("", TrustFilter.CHECKING, true, ServerColumn.NAME, false)).map { it.entry.name })
        // SV-24: hidden on request, unless in use
        assertTrue(ServerTableModel.arrange(rows, ServerTableModel.Query("", TrustFilter.ALL, false, ServerColumn.NAME, false)).none { it.entry.name == "Douteux" })
        val inUse = rows.map { if (it.entry.name == "Douteux") it.copy(use = "principal") else it }
        assertTrue(ServerTableModel.arrange(inUse, ServerTableModel.Query("", TrustFilter.ALL, false, ServerColumn.NAME, false)).any { it.entry.name == "Douteux" })
        // text filter on name and address
        assertEquals(listOf("Petit"), ServerTableModel.arrange(rows, ServerTableModel.Query("2.2.2", TrustFilter.ALL, true, ServerColumn.NAME, false)).map { it.entry.name })
    }

    @Test fun totals() {
        // SV-22
        val t = ServerTableModel.totals(rows)
        assertEquals(ServerTotals(5, 53_110, 20_100_000, 3, 1, 1), t)
        val text = ServerTableModel.totalsText(t)
        assertTrue(text.startsWith("5 serveurs"))
        assertTrue(text.contains("1 moins sûrs"))
    }

    @Test fun originAndUseCells() {
        val r = ServerRow(ServerEntry("C", "6.6.6.6", 1, origin = ServerOrigin.RISKY, forced = true), SafetyVerdict(ServerSafety.RISKY, "x"))
        assertEquals("catalogue des serveurs moins sûrs", ServerTableModel.cell(ServerColumn.ORIGIN, r))
        assertEquals("forcé", ServerTableModel.cell(ServerColumn.USE, r))
        assertEquals("principal", ServerTableModel.cell(ServerColumn.USE, r.copy(use = "principal")))
    }

    @Test fun warningTextsSayItPlainly() {
        assertTrue(ServerTableModel.WARNING.contains("à tes risques et périls"))
        assertTrue(ServerTableModel.RISKS.contains("adresse IP"))
    }
}
