package fr.lillite.partage.webui

/** Why the web interface is closed, for the page to say it in the phone's language (LE-13). */
enum class WebUiProblem {
    /** The one-time code is on but its key cannot be read. */
    TOTP_KEY,

    /** The sealed passwords and keys do not open (PN-7). */
    SECRETS,

    /** HTTPS asked but its certificate cannot serve. */
    CERT,

    /** Another app holds the port. */
    PORT_TAKEN,

    /** Anything else: the detail is in the log. */
    OTHER,
}
