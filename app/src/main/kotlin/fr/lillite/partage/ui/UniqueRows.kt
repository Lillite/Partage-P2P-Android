package fr.lillite.partage.ui

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import fr.lillite.partage.core.uniqueKeys

/**
 * `items` for rows named by something we do not choose: a nickname, an address, an identifier sent
 * by a client, a site or a restored file. Two equal ones are two rows, not a crash (PN-32).
 */
internal fun <T> LazyListScope.itemsByKey(list: List<T>, key: (T) -> String, row: @Composable LazyItemScope.(T) -> Unit) {
    val keys = uniqueKeys(list, key)
    items(list.size, { keys[it] }) { row(list[it]) }
}
