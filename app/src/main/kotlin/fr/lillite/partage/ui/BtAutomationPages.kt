package fr.lillite.partage.ui

/** Pages of lot 3b: their route, title and the words that find them in the settings search (LD-35). */
object BtAutomationPages {
    const val AUTOMATION = "bt-automation"
    const val RATES = "bt-rates"
    const val SECURITY = "bt-security"

    val titles = mapOf(AUTOMATION to "Automatisation BitTorrent", RATES to "Débits avancés BitTorrent", SECURITY to "Sécurité BitTorrent")

    private val words = mapOf(
        AUTOMATION to listOf("planificateur", "grille", "semaine", "suppression", "retrait", "ratio", "partage intelligent", "bloqué", "revérification", "tracker", "remplacer", "extraction"),
        RATES to listOf("débit", "limite", "priorité", "groupe", "µtp", "utp", "latence", "test de débit", "mobile", "quota", "itinérance", "appel", "chargeur", "wi-fi"),
        SECURITY to listOf("sécurité", "sangsue", "banni", "client", "pays", "liste de blocage", "vpn", "coupure", "nat-pmp", "port", "i2p"),
    )

    /** LD-35: the pages whose words match [query]. */
    fun matches(query: String): List<String> {
        val q = query.trim().lowercase()
        if (q.length < 3) return emptyList()
        return words.filter { (_, w) -> w.any { it.contains(q) || q.contains(it) } }.keys.toList()
    }
}
