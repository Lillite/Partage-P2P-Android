package fr.lillite.partage.ed2k

/** A public eD2k server. [checked] says whether it answered a recent status probe. */
data class Ed2kServer(
    val name: String,
    val host: String,
    val port: Int,
    val checked: Boolean = true,
) {
    val id: String get() = "$host:$port"
}
