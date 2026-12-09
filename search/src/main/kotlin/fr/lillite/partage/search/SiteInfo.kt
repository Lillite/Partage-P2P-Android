package fr.lillite.partage.search

/** What the app shows and asks about a search site, whether described by a file or coded in the app. */
interface SiteInfo {
    val id: String
    val name: String
    val description: String
    /** public, semi-private or private. */
    val type: String
    val language: String
    val links: List<String>
    /** Settings shown to the user (name, type, label, default, options…). */
    val userSettings: List<Map<String, Any?>>
    /** Keys only the user has (API key, passkey…), asked before any search. */
    val requiredFields: List<String>
    /** A signed-in session on the site is needed. */
    val needsSession: Boolean
    fun defaultConfig(): Map<String, Any?>
}
