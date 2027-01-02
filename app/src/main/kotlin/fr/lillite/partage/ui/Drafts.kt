package fr.lillite.partage.ui

import androidx.compose.runtime.staticCompositionLocalOf

/** The numbers typed and not saved yet: each is saved whole, before anything else the user does on the page. */
internal class Drafts {
    private val waiting = LinkedHashMap<Any, () -> Unit>()

    fun put(field: Any, save: () -> Unit) { waiting[field] = save }

    fun drop(field: Any) { waiting.remove(field) }

    fun save(field: Any) { waiting.remove(field)?.invoke() }

    fun saveAll() { waiting.keys.toList().forEach(::save) }
}

/** One for the app: a field takes its own out when it leaves the screen. */
internal val LocalDrafts = staticCompositionLocalOf { Drafts() }

internal const val NUMBER_DIGITS = 6

/** The number [text] stands for; null while it is not one of [range]. */
internal fun typedNumber(text: String, range: IntRange): Int? = text.toIntOrNull()?.takeIf { it in range }

/** The text of the field: [typing] (« saved value:text ») when typed over the value saved now, else that value. */
internal fun typedOver(typing: String, value: Int): String =
    if (typing.substringBefore(':') == value.toString()) typing.substringAfter(':') else value.toString()
