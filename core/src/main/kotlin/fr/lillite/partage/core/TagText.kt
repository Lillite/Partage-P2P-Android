package fr.lillite.partage.core

/**
 * [Regex.replace] for an expression whose every match ends with [end] (a tag and its « > »): what
 * follows the last [end] of [text] holds no match and is kept as it is.
 */
fun Regex.replaceClosed(text: String, end: Char, by: String): String {
    val last = text.lastIndexOf(end) + 1
    return if (last == 0) text else replace(text.substring(0, last), by) + text.substring(last)
}
