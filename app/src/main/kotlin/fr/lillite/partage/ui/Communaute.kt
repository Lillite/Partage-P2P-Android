package fr.lillite.partage.ui

import java.util.Locale

/**
 * SI-64 : lien « Communauté » de Réglages › Application vers la page Communauté du site du projet
 * (Discord, commentaires, formulaires de tickets, contribuer). Page anglaise si le téléphone n'est
 * pas réglé en français. Le site est produit par .github/scripts/site.py (docs/SITE.md).
 */
object Communaute {
    const val SITE = "https://lillite.github.io/Partage-P2P-Android/"
    const val TITRE = "Communauté"
    const val RESUME = "Site du projet : Discord, commentaires, signaler un bug, proposer une idée, contribuer"

    const val ECHEC = "Aucun navigateur pour ouvrir la page Communauté"

    /** Mots de la recherche des Réglages qui mènent à cette entrée. */
    private val MOTS = listOf("communaute", "discord", "forum", "discussion", "contribuer", "contribution", "site")

    fun adresse(locale: Locale = Locale.getDefault()): String =
        if (locale.language == "fr") SITE + "communaute.html" else SITE + "en/communaute.html"

    fun correspond(recherche: String): Boolean {
        val q = sansAccents(recherche.trim().lowercase(Locale.ROOT))
        return q.length >= 3 && MOTS.any { it.startsWith(q) || q.startsWith(it) }
    }

    private fun sansAccents(t: String): String =
        java.text.Normalizer.normalize(t, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
}
