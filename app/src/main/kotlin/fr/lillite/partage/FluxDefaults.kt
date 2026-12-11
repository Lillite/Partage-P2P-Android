package fr.lillite.partage

import fr.lillite.partage.core.Journal
import fr.lillite.partage.search.FluxRecommandes

/**
 * Cahier DG-18 à DG-21 : les flux prêts à l'emploi, pour que le Flux ne soit jamais vide.
 * Tout ce qui lit ou écrit un fichier tourne hors du fil principal (appelants en Dispatchers.IO).
 */
object FluxDefaults {
    /** Le catalogue tel qu'il est sur ce téléphone : sites publics activés dans la Recherche, Internet Archive. */
    fun catalog(e: Engines): List<FluxRecommandes.Entry> = FluxRecommandes.catalog(
        e.sites.sites().map(FluxRecommandes::site),
        e.sites.enabledIds(),
        e.prefs.settings.value.internetArchive,
    )

    /** Les adresses de flux déjà suivies (pour afficher « Ajouté »). */
    fun followed(e: Engines): Set<String> = e.rss.feeds.map { it.url }.toSet()

    /** Ajoute ces flux (ceux déjà suivis sont laissés tels quels). Renvoie combien sont nouveaux. */
    fun add(e: Engines, entries: List<FluxRecommandes.Entry>): Int {
        val known = followed(e)
        val fresh = entries.filter { it.url !in known }
        fresh.forEach { e.rss.addFeed(it.url, it.name) }
        return fresh.size
    }

    /**
     * DG-19 : au premier lancement, une seule fois, les flux de contenu libre si aucun flux n'existe.
     * Renvoie true quand des flux viennent d'être ajoutés (à lire aussitôt).
     */
    fun firstRun(e: Engines): Boolean {
        val book = e.flux.book
        val todo = FluxRecommandes.firstRun(book.settings.recommendedRev, e.rss.feeds.map { it.url }, catalog(e))
        if (book.settings.recommendedRev < FluxRecommandes.REV) book.update { it.copy(recommendedRev = FluxRecommandes.REV) }
        if (todo.isEmpty()) return false
        val n = add(e, todo)
        Journal.i("Flux", "Flux prêts à l'emploi : $n flux de contenu libre ajoutés (${todo.joinToString { it.name }})")
        return n > 0
    }
}
