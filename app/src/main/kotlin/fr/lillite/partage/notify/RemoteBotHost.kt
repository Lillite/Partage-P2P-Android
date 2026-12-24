package fr.lillite.partage.notify

import fr.lillite.partage.PartageApp
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.TransferInfo
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.search.notify.BotHost

/**
 * LE-48: what the Telegram bot may do, over the app's engines. The numbers of /liste are those
 * the next /pause or /reprise uses (the list in the same order).
 */
internal class RemoteBotHost(private val app: PartageApp) : BotHost {
    private fun all(): List<TransferInfo> = app.engines.transfers.value.sortedBy { it.name.lowercase() }

    override fun list(): List<String> = all().take(MAX).mapIndexed { i, t ->
        "${i + 1}. ${t.name.take(NAME)} · ${(t.progress * PERCENT).toInt()} % · ${state(t.state)}"
    }

    override fun speeds(): String {
        val l = app.engines.transfers.value
        return "↓ ${Format.rate(l.sumOf { it.downRate })} · ↑ ${Format.rate(l.sumOf { it.upRate })}"
    }

    private fun act(which: Int?, keep: (TransferInfo) -> Boolean, run: (TransferInfo) -> Unit): Int {
        val list = all()
        val chosen = if (which == null) list.filter(keep) else listOfNotNull(list.getOrNull(which - 1))
        chosen.forEach { t -> runCatching { run(t) } }
        return chosen.size
    }

    override fun pause(which: Int?): Int = act(which, { it.state !in setOf(TransferState.PAUSED, TransferState.FINISHED, TransferState.ERROR) }) {
        app.engines.engineFor(it).pause(it.id)
    }

    override fun resume(which: Int?): Int = act(which, { it.state == TransferState.PAUSED }) { app.engines.engineFor(it).resume(it.id) }

    override fun turtle(): Boolean {
        val on = !(app.prefs.settings.value.bt ?: app.engines.btSettings()).altSpeed
        app.prefs.update { it.copy(bt = (it.bt ?: app.engines.btSettings()).copy(altSpeed = on), emule = it.emule.copy(altRates = on)) }
        app.engines.applySettings()
        return on
    }

    override suspend fun add(magnet: String): String {
        val link = Links.parseMagnet(magnet) ?: error(Texts.get("search.notify.bot.badMagnet"))
        // the same way as a link opened in the app
        val name = app.engines.download(magnet)
        return link.name ?: name
    }

    private fun state(s: TransferState): String = when (s) {
        TransferState.DOWNLOADING, TransferState.METADATA, TransferState.CHECKING -> Texts.get("search.notify.state.running")
        TransferState.STALLED -> Texts.get("search.notify.state.stalled")
        TransferState.SEEDING, TransferState.FINISHED -> Texts.get("search.notify.state.done")
        TransferState.PAUSED -> Texts.get("search.notify.state.paused")
        TransferState.ERROR -> Texts.get("search.notify.state.error")
        TransferState.QUEUED -> Texts.get("search.notify.state.queued")
    }

    private companion object {
        const val MAX = 40
        const val NAME = 60
        const val PERCENT = 100
    }
}
