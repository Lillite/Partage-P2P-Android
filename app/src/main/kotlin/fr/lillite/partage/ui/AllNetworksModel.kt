package fr.lillite.partage.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import fr.lillite.partage.UserSettings
import fr.lillite.partage.core.Journal
import fr.lillite.partage.networks.CheckResult
import fr.lillite.partage.networks.EnginesProbe
import fr.lillite.partage.networks.Family
import fr.lillite.partage.networks.NetItem
import fr.lillite.partage.networks.NetworkChecker
import kotlinx.coroutines.launch

/**
 * What the page holds: the context snapshot, the last results of « Vérifier » (by item id) and
 * the checker with its 30 s gap. A ViewModel, so a rotation keeps them and a check under way
 * goes on (RX-17: the gap cannot be skipped by turning the phone).
 */
class AllNetworksModel(val probe: EnginesProbe) : ViewModel() {
    val checker = NetworkChecker(probe)
    var context by mutableStateOf(probe.quick())
    var results by mutableStateOf<Map<String, CheckResult>>(emptyMap())
    var running by mutableStateOf<Set<String>>(emptySet())
    var allWait by mutableLongStateOf(0L)

    fun check(items: List<NetItem>, key: String, s: () -> UserSettings) {
        Journal.action("tous les réseaux : vérifier $key")
        running = running + key
        viewModelScope.launch {
            try {
                val c = probe.context(s()).also { context = it }
                val got = when (key) {
                    ALL -> checker.all(s(), c)
                    in Family.entries.map { it.name } -> checker.group(items, s(), c)
                    else -> checker.run(items, s(), c)
                }
                got?.let { list -> results = results + list.associateBy { it.item } }
            } finally {
                running = running - key
                allWait = checker.waitBeforeAll()
            }
        }
    }
}
