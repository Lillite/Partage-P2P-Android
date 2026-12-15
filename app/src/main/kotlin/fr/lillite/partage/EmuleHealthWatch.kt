package fr.lillite.partage

import fr.lillite.partage.core.Journal
import fr.lillite.partage.ed2k.EmuleSelfRepair
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/**
 * EM-18: keeps track of when eMule started (the first two minutes are « connecting » on the
 * État d'eMule screen) and runs the gentle self-repair of [EmuleSelfRepair] every 30 s. The
 * decision is plain Kotlin in net-ed2k; this only reads the engine and acts.
 */
object EmuleHealthWatch {
    @Volatile private var startedAt = 0L
    private val repair = EmuleSelfRepair()

    /** Milliseconds since eMule started, 0 when it is stopped. */
    fun sinceStart(): Long = startedAt.let { if (it == 0L) 0L else System.currentTimeMillis() - it }

    fun install(app: PartageApp) {
        app.engines.ed2k.state.map { it.running }.distinctUntilChanged()
            .onEach { running -> startedAt = if (running) System.currentTimeMillis() else 0L }
            .launchIn(app.io)
        app.io.launch {
            while (true) {
                delay(30_000)
                runCatching {
                    val s = app.prefs.settings.value
                    val due = repair.due(System.currentTimeMillis(), app.engines.ed2k.state.value, serversOn = s.ed2k && s.emule.servers, kadOn = s.kad)
                    for (r in due) {
                        when (r) {
                            EmuleSelfRepair.Repair.RELOAD_KAD -> {
                                val n = app.engines.ed2k.kadReloadBundled()
                                Journal.i("eMule", "Réparation automatique : Kad sans contact depuis 2 min, $n contacts de la liste livrée rechargés")
                            }

                            // the server connection already tries the next servers by itself (Ed2kServers.connectNext);
                            // a forced reconnection waits for Ed2kEngine.reconnectServer (connection specification, lot 2)
                            EmuleSelfRepair.Repair.RECONNECT -> Journal.i("eMule", "Aucun serveur depuis 3 min : la connexion automatique continue d'essayer les suivants")
                        }
                    }
                }
            }
        }
    }
}
