package fr.lillite.partage.core.net

/** PN-23: a network is there, but does it lead anywhere? */
enum class NoInternet {
    /** A hotel or station Wi-Fi that waits for its login page. */
    LOGIN,

    /** Connected, and nothing comes through. */
    SILENT,
}

/**
 * What Android found on the network in use. The login page is said at once. A network Android only
 * could not check is said after [PATIENCE_MS]. Neither is said while data goes through: some phones and
 * networks never pass Android's check and work well.
 */
class InternetCheck {
    private var since = -1L
    private var login = false

    /** What Android says of the network; [vpn]: its own check says nothing of the VPN's. */
    @Synchronized fun changed(validated: Boolean, portal: Boolean, vpn: Boolean, now: Long) {
        login = portal && !vpn
        since = when {
            vpn || (validated && !login) -> -1
            since < 0 -> now
            else -> since
        }
    }

    /** No network at all: another message says so. */
    @Synchronized fun lost() {
        since = -1
        login = false
    }

    @Synchronized fun state(now: Long, receiving: Boolean): NoInternet? = when {
        since < 0 -> null
        receiving -> null
        login -> NoInternet.LOGIN
        now - since < PATIENCE_MS -> null
        else -> NoInternet.SILENT
    }

    companion object {
        const val PATIENCE_MS = 20_000L
    }
}
