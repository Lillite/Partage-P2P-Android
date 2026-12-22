package fr.lillite.partage.core.net

import fr.lillite.partage.core.Format
import fr.lillite.partage.core.i18n.Msg

/** CX-55: how a port stands at a glance (the colour of its line on screen). */
enum class PortRowKind {
    /** Reached at a public port (opened by the network itself or by the registry), or proved open by the last test. */
    OPEN,

    /** Declared, not opened (yet) on the box. */
    NOT_OPEN,

    /** The last test proved it closed. */
    CLOSED,

    /** Two networks declare it (CX-57): only one of them can listen there. */
    CONFLICT,

    /** Listens for the phone or the Wi-Fi only: never opened on the box (CX-51/52). */
    LOCAL_ONLY,
}

/**
 * CX-55: one declared port as the screens show it: its title, then one line per fact (who opened
 * it and at which public port, confirmed or not by the box, lease left, last check of the box, the
 * IPv6 firewall, the cause of a block, the last test of CX-44 with what proved it).
 */
data class PortRow(val state: PortState, val kind: PortRowKind, val title: Msg, val lines: List<Msg>, val check: PortCheck?)

/** CX-55, CX-38: the lines of the port screens, built from the registry's states (pure, tested on the JVM). */
object PortRows {

    /**
     * [ipv6Open] the ports with a hole in the box's IPv6 firewall now, [ipv6Firewall] the setting
     * that lets the app open them, [checks] the last « Tester mes ports » (empty before), [localOnly]
     * why a port is never opened on the box (null for the others), [now] the wall clock.
     */
    fun of(
        states: List<PortState>,
        ipv6Open: Set<Pair<MapProtocol, Int>> = emptySet(),
        ipv6Firewall: Boolean = true,
        checks: List<PortCheck> = emptyList(),
        localOnly: (PortState) -> String? = { null },
        now: Long = System.currentTimeMillis(),
    ): List<PortRow> {
        val conflicts = states.map { it.decl }.conflicts().flatMap { listOf(it.first, it.second) }.toSet()
        return states.map { st ->
            val d = st.decl
            val check = checks.firstOrNull { it.state.decl == d }
            val local = localOnly(st)
            val kind = when {
                local != null -> PortRowKind.LOCAL_ONLY
                d in conflicts -> PortRowKind.CONFLICT
                check?.verdict == PortVerdict.CLOSED -> PortRowKind.CLOSED
                check?.verdict == PortVerdict.OPEN || st.publicPort != null -> PortRowKind.OPEN
                else -> PortRowKind.NOT_OPEN
            }
            PortRow(st, kind, Msg("ports.row.title", d.owner, d.protocol.name, d.port, d.usage), lines(st, local, ipv6Open, ipv6Firewall, check, now), check)
        }
    }

    private fun lines(st: PortState, local: String?, ipv6Open: Set<Pair<MapProtocol, Int>>, ipv6Firewall: Boolean, check: PortCheck?, now: Long): List<Msg> {
        val d = st.decl
        if (local != null) return listOf(Msg("ports.row.localOnly", local))
        return buildList {
            add(opened(st))
            st.leaseEndsAtMillis?.let { end ->
                add(if (end > now) Msg("ports.row.lease", Format.eta((end - now) / 1000)) else Msg("ports.row.leaseRenewing"))
            }
            st.checkedAtMillis?.let { add(Msg("ports.row.checked", Format.eta(((now - it) / 1000).coerceAtLeast(0)))) }
            if (d.ipv6) {
                add(
                    when {
                        d.protocol to d.port in ipv6Open -> Msg("ports.row.ipv6Hole")
                        ipv6Firewall -> Msg("ports.row.ipv6NoHole")
                        else -> Msg("ports.row.ipv6Off")
                    },
                )
            }
            st.note?.let { add(Msg("ports.row.cause", it)) }
            check?.let { add(Msg("ports.row.lastTest", it.line())) }
        }
    }

    private fun opened(st: PortState): Msg {
        val d = st.decl
        val by = st.openedBy
        return when {
            !d.ipv4 -> Msg("ports.row.noOpening")
            by == null || st.publicPort == null -> Msg("ports.row.notOpen")
            by == d.owner -> Msg("ports.row.openedByItself", by, st.publicPort)
            st.confirmed -> Msg("ports.row.openedConfirmed", by, st.publicPort)
            else -> Msg("ports.row.openedUnconfirmed", by, st.publicPort)
        }
    }

    /**
     * CX-38: the manual guide is offered only once every automatic opening failed: on the box's
     * Wi-Fi, at least one port to open, not one of them open (a public port the last test did not
     * prove closed, or proved open), and a proof that the opening failed, not only that it has not
     * answered yet: a test made on this network, or the box's refusal of a port.
     */
    fun guideNeeded(rows: List<PortRow>, onBox: Boolean): Boolean {
        val toOpen = rows.filter { it.kind != PortRowKind.LOCAL_ONLY && it.state.decl.ipv4 }
        if (!onBox || toOpen.isEmpty() || toOpen.any { it.kind == PortRowKind.OPEN }) return false
        return toOpen.any { it.check != null || (it.kind == PortRowKind.NOT_OPEN && it.state.note != null) }
    }

    /** CX-38: the rules to type in the box, one per port and protocol: « TCP 4662 → 192.168.1.20:4662 (eMule, connexions eD2k) ». */
    fun forwardRules(rows: List<PortRow>, phoneAddress: String?): List<Msg> =
        // one rule per port: two networks on one port (CX-57) cannot both get it
        rows.filter { it.kind != PortRowKind.LOCAL_ONLY && it.state.decl.ipv4 }.distinctBy { it.state.decl.protocol to it.state.decl.port }.map { r ->
            val d = r.state.decl
            Msg("ports.guide.rule", d.protocol.name, d.port, phoneAddress ?: "?", d.owner, d.usage)
        }
}
