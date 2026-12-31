package fr.lillite.partage.core.files

/**
 * CM-3: which files of a folder about to be shared look personal, from their name and their folder
 * only (nothing is opened). Wide on purpose: the user is asked, and one answer is enough for a folder.
 */
object PersonalFiles {
    enum class Kind { SECRET, PAPER, DOCUMENT, MAIL, PHOTO, BACKUP }

    /** What a folder holds: how many files look personal, their kinds, and a few names to show. */
    data class Found(val count: Int = 0, val kinds: Set<Kind> = emptySet(), val examples: List<String> = emptyList()) {
        fun plus(name: String, kind: Kind) = Found(
            count + 1, kinds + kind,
            // the most telling names first: a password file is shown before the thousandth photo
            if (examples.size < EXAMPLES) examples + name
            else if (kind < Kind.DOCUMENT && examples.none { kindOf(it) == kind }) examples.dropLast(1) + name
            else examples,
        )
    }

    private const val EXAMPLES = 4

    private val SECRETS = setOf("kdbx", "kdb", "key", "pem", "p12", "pfx", "ppk", "ovpn", "jks", "keystore", "gpg", "1pif", "1pux", "agilekeychain")
    private val SECRET_NAMES = setOf("wallet.dat", "id_rsa", "id_dsa", "id_ecdsa", "id_ed25519", "logins.json", "key4.db")
    private val DOCUMENTS = setOf(
        "pdf", "doc", "docx", "docm", "dot", "dotx", "rtf", "odt", "ott", "pages", "wps", "wpd",
        "xls", "xlsx", "xlsm", "xlsb", "ods", "numbers", "csv", "ppt", "pptx", "pptm", "pps", "ppsx", "odp",
        "one", "onepkg", "accdb", "mdb", "qif", "ofx", "gnucash", "gdoc", "gsheet", "gslides",
    )
    private val MAILS = setOf("eml", "emlx", "msg", "pst", "ost", "mbox", "vcf", "ics")
    private val BACKUPS = setOf("ab", "crypt", "crypt12", "crypt14", "crypt15")
    private val IMAGES = setOf("jpg", "jpeg", "png", "heic", "heif", "webp", "tif", "tiff", "bmp", "dng")
    private val MOVIES = setOf("mp4", "3gp", "mov", "mkv", "webm")
    private val NOTES = setOf("txt", "md", "json", "xml", "html", "zip", "7z", "rar")

    /** Words that name a private paper, in French and in English, without accents. */
    private val PAPER_WORDS = setOf(
        "passeport", "passport", "cni", "identite", "permis", "rib", "iban", "impot", "impots", "fiscal", "paie", "paye", "payslip",
        "salaire", "ordonnance", "bancaire", "quittance", "facture", "invoice", "ameli", "urssaf", "caf",
    )
    private val SECRET_WORDS = setOf("password", "passwords", "mdp", "seedphrase", "motdepasse", "motsdepasse")

    /** Folders where a phone keeps what its owner took or received. */
    private val PHOTO_FOLDERS = setOf("dcim", "camera", "screenshots", "captures", "whatsapp", "signal", "telegram", "pictures", "snapchat")
    private val PHOTO_NAMES = Regex("""^(img|vid|pxl|dsc|dscn|mvimg|pano|screenshot|signal|photo)[-_]?\d{4}.*""")
    private val WORDS = Regex("[^a-z0-9]+")
    private val ACCENTS = Regex("""\p{Mn}+""")

    private fun plain(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(ACCENTS, "").lowercase()

    /** What [name], in [folder] (its path, any separator), looks like; null: nothing personal. */
    fun kindOf(name: String, folder: String = ""): Kind? {
        val file = plain(name)
        val ext = file.substringAfterLast('.', "")
        val words = file.substringBeforeLast('.').split(WORDS).toSet()
        val readable = ext in IMAGES || ext in DOCUMENTS || ext in NOTES
        return when {
            file in SECRET_NAMES || ext in SECRETS -> Kind.SECRET
            readable && isSecret(words) -> Kind.SECRET
            readable && words.any { it in PAPER_WORDS } -> Kind.PAPER
            else -> byExtension(ext) ?: Kind.PHOTO.takeIf { isMedia(ext) && (PHOTO_NAMES.matches(file) || inPhotoFolder(folder)) }
        }
    }

    private fun byExtension(ext: String): Kind? = when (ext) {
        in DOCUMENTS -> Kind.DOCUMENT
        in MAILS -> Kind.MAIL
        in BACKUPS -> Kind.BACKUP
        else -> null
    }

    private fun isMedia(ext: String) = ext in IMAGES || ext in MOVIES

    private fun isSecret(words: Set<String>) =
        words.any { it in SECRET_WORDS } || ("passe" in words && ("mot" in words || "mots" in words))

    private fun inPhotoFolder(folder: String) = folder.isNotEmpty() && plain(folder).split(WORDS).any { it in PHOTO_FOLDERS }

    /** What the files ([name] to folder) hold of personal. */
    fun find(files: Sequence<Pair<String, String>>): Found =
        files.fold(Found()) { found, (name, folder) -> kindOf(name, folder)?.let { found.plus(name, it) } ?: found }
}
