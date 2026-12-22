package fr.lillite.partage

import fr.lillite.partage.bittorrent.VuzeStopReason
import fr.lillite.partage.bittorrent.vuze.VuzeStatus

/** LD-43: why the Vuze DHT stays stopped, as the « Connexion avancée » page of BitTorrent names it. */
enum class VuzeDhtStopKind { BT_STOPPED, KILL_SWITCH, SETTINGS, NO_INTERFACE, PORT_BUSY }

/** A stop of the Vuze DHT: its [kind], the setting behind it ([reason]), the busy [port], and the journal's words ([text]). */
data class VuzeDhtBlock(val kind: VuzeDhtStopKind, val text: String, val reason: VuzeStopReason? = null, val port: Int = 0)

/** What the screen shows: the running DHT's [status], or why it is stopped ([block]); both null while it starts. */
data class VuzeDhtView(val status: VuzeStatus?, val block: VuzeDhtBlock?)
