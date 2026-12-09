package fr.lillite.partage.core.files

/**
 * Files to think twice about before opening (CF-52): programs and scripts, and the tricks that
 * disguise them (« film.avi.exe », spaces before the real extension, the right-to-left mark that
 * turns « gpj.exe » into « exe.jpg »). Only names are read: nothing leaves the phone.
 */
object Danger {
    enum class Level { NONE, CAUTION, DANGER }

    data class Verdict(val level: Level, val reason: String?)

    /** Run directly on Android, Windows, macOS or Linux, or as Office macros. */
    private val EXECUTABLE = setOf(
        "apk", "xapk", "apks", "aab", "dex", "exe", "msi", "com", "scr", "pif", "bat", "cmd", "vbs", "vbe", "js", "jse", "wsf", "wsh",
        "ps1", "psm1", "hta", "cpl", "lnk", "reg", "jar", "sh", "run", "bin", "appimage", "deb", "rpm", "dmg", "pkg", "app", "command",
        "docm", "xlsm", "pptm", "dotm", "xlam", "iso", "img", "vhd", "vhdx", "chm", "msc", "gadget", "inf", "url", "scf",
    )

    /** Extensions people trust; a dangerous one hidden behind them is the classic trap. */
    private val HARMLESS = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "mp3", "flac", "ogg", "opus", "m4a", "wav", "mp4", "mkv", "avi", "mov", "wmv", "webm",
        "pdf", "txt", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "epub", "zip", "rar", "7z", "srt", "nfo",
    )

    private val BIDI = Regex("[\\u202A-\\u202E\\u2066-\\u2069\\u200E\\u200F]")

    fun check(name: String): Verdict {
        if (BIDI.containsMatchIn(name)) return Verdict(Level.DANGER, "le nom contient un caractère invisible qui retourne le texte : la vraie extension est cachée")
        val parts = name.lowercase().split('.')
        val ext = parts.lastOrNull()?.trim().orEmpty()
        if (parts.size < 2 || ext !in EXECUTABLE) return Verdict(Level.NONE, null)
        val before = parts.getOrNull(parts.size - 2)?.trim().orEmpty()
        if (before in HARMLESS) return Verdict(Level.DANGER, "double extension : « .$before » cache un programme « .$ext »")
        if (Regex("\\s{3,}\\.[^.]+$").containsMatchIn(name)) return Verdict(Level.DANGER, "des espaces cachent la vraie extension « .$ext »")
        val what = when (ext) {
            "apk", "xapk", "apks", "aab", "dex" -> "une appli Android"
            "docm", "xlsm", "pptm", "dotm", "xlam" -> "un document Office avec macros"
            "iso", "img", "vhd", "vhdx" -> "une image disque qui peut contenir des programmes"
            else -> "un programme ou un script"
        }
        return Verdict(Level.CAUTION, "c'est $what : ne l'ouvre que si tu sais d'où il vient")
    }
}
