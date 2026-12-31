package fr.lillite.partage.core.sql

/** What a failure of SQLite means, read in its message: its class is not the same on Android and elsewhere. */
internal object SqliteErrors {
    private const val NO_TABLE = 1
    private const val CORRUPT = 11
    private const val IO_ERROR = 10
    private const val NOT_A_BASE = 26
    private val CODE = Regex("""Error code: (\d+)""")

    /** SQLite says the file itself is damaged, or is not a base (the low byte of an extended code is the code). */
    fun isDamage(e: Throwable): Boolean = codeOf(e) == CORRUPT || codeOf(e) == NOT_A_BASE

    /** The storage did not give a part of the file: lost for good, or only for now. */
    fun isUnread(e: Throwable): Boolean = codeOf(e) == IO_ERROR

    /** Its description of the tables is lost: « no such table », in a base known to be damaged. */
    fun isWithoutTable(e: Throwable): Boolean = codeOf(e) == NO_TABLE

    private fun codeOf(e: Throwable): Int? = CODE.find(e.message.orEmpty())?.groupValues?.get(1)?.toIntOrNull()?.and(0xff)
}
