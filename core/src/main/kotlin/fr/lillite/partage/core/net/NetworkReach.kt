package fr.lillite.partage.core.net

import fr.lillite.partage.core.i18n.Msg

/** BD-8: can the others connect to this network of the app? */
enum class ReachVerdict {
    /** They can. */
    REACHABLE,

    /** Part of it only: UDP but not TCP (or the reverse), or IPv6 but not IPv4. */
    PARTLY,

    /** They cannot. */
    BLOCKED,

    /** Nothing says it yet. */
    UNKNOWN,
}

/** BD-8: the likely cause of a closed port, and what to do about it. */
enum class ReachCause {
    VPN,

    /** The operator shares its address between several customers: no setting of the box helps. */
    CGNAT,

    /** A second router in front of the one that answers. */
    DOUBLE_NAT,

    /** Mobile data: operators let nobody in. */
    MOBILE,

    /** The automatic opening is switched off. */
    NOT_ASKED,

    /** The box refused to open the port, or never answered (UPnP, NAT-PMP, PCP). */
    BOX_REFUSED,

    /** The box says yes and nothing comes in: its firewall, or a rule it did not make. */
    BOX_FILTERS,

    /** Closed, and nothing says why. */
    UNKNOWN,
}

/** One network's line: « eMule : pas joignable », the cause, the remedy, what is lost, and [figures] when there are some. */
data class NetworkReach(val owner: String, val verdict: ReachVerdict, val cause: ReachCause?, val ipv6Firewall: Boolean, val figures: Msg? = null) {
    val title: Msg get() = Msg("reach.title", owner, Msg("reach.verdict.${verdict.name.lowercase()}").text())

    /** From the most useful: cause and remedy, IPv6's firewall, the loss, what was done without a port. */
    val lines: List<Msg>
        get() = buildList {
            cause?.let {
                add(Msg("reach.cause.${it.name.lowercase()}"))
                add(Msg("reach.remedy.${it.name.lowercase()}"))
            }
            if (ipv6Firewall) add(Msg("reach.ipv6Firewall"))
            if (cause != null) add(Msg(if (owner in LOSSES) "reach.loss.${owner.lowercase()}" else "reach.loss.other"))
            figures?.let { add(it) }
        }

    companion object {
        /** VT-R1: the networks whose loss without an open port is said in their own words. */
        val LOSSES = setOf("BitTorrent", "eMule")
    }
}

/**
 * BD-8, VT-R1: each network's reachability at any time, without the outside test: what came in by
 * itself, what the network knows (server ID, Kad's checks, I2P's peer test), completed by the last
 * « Tester mes ports » when there was one. Pure, tested on the JVM.
 */
object NetworkReaches {
    private const val TESTED_OWNER = "eMule"
    private val ADDRESS_CAUSES = setOf(ReachCause.CGNAT, ReachCause.DOUBLE_NAT)

    data class Context(
        val vpn: Boolean,
        val mobile: Boolean,
        /** The address the box says it has on the Internet, null when it did not tell. */
        val boxAddress: String?,
        /** The automatic opening of the ports, per network. */
        val opens: (owner: String) -> Boolean = { true },
        /** The box's IPv6 firewall let us open a hole (or there is no IPv6 to speak of). */
        val ipv6Opened: Boolean = true,
        /** The box refused this network's ports, which it asks for itself (eMule): their declaration has no note. */
        val refused: (owner: String) -> Boolean = { false },
        /** The cause the last port test found for eMule's port, if any. */
        val tested: ReachCause? = null,
    )

    /** [live] and [last] speak of the same declared ports; [last] is the last test, on this network. */
    fun of(live: List<PortCheck>, last: List<PortCheck>, c: Context, figures: (owner: String) -> Msg? = { null }): List<NetworkReach> {
        val before = last.associateBy { it.state.decl.let { d -> Triple(d.owner, d.protocol, d.port) } }
        return live.groupBy { it.state.decl.owner }.map { (owner, checks) ->
            val all = checks.map { k ->
                val b = before[k.state.decl.let { d -> Triple(d.owner, d.protocol, d.port) }]
                // what the network says now replaces what it said then; the test service's answer stays
                if (b == null) k else k.copy(
                    proofs = k.proofs + b.proofs.filter { it == Proof.TEST_SERVICE }, refusals = k.refusals + b.refusals.filter { it == Refusal.TEST_SERVICE },
                    ipv6Proofs = k.ipv6Proofs + b.ipv6Proofs,
                )
            }
            one(owner, all, c, figures(owner))
        }
    }

    private fun one(owner: String, checks: List<PortCheck>, c: Context, figures: Msg?): NetworkReach {
        val tcp = checks.filter { it.state.decl.protocol == MapProtocol.TCP }
        // a network without TCP (or whose TCP says nothing) is judged by its UDP
        val main = tcp.ifEmpty { checks }
        val v6 = checks.any { it.ipv6Proofs.isNotEmpty() }
        val sharedAddress = !c.vpn && address(c.boxAddress) != null
        val verdict = verdict(main, checks, v6, sharedAddress)
        // UDP open and nothing said of TCP yet: no cause to look for, nothing is known to be closed
        val closed = when (verdict) {
            ReachVerdict.BLOCKED -> true
            ReachVerdict.PARTLY -> sharedAddress || main.any { it.verdict == PortVerdict.CLOSED }
            else -> false
        }
        return NetworkReach(owner, verdict, if (closed) cause(owner, main, c) else null, closed && !v6 && !c.ipv6Opened && checks.any { it.state.decl.ipv6 }, figures)
    }

    private fun verdict(main: List<PortCheck>, checks: List<PortCheck>, v6: Boolean, sharedAddress: Boolean) = when {
        main.any { it.verdict == PortVerdict.OPEN } -> ReachVerdict.REACHABLE
        v6 || checks.any { it.verdict == PortVerdict.OPEN } -> ReachVerdict.PARTLY
        checks.any { it.verdict == PortVerdict.CLOSED } || sharedAddress -> ReachVerdict.BLOCKED
        else -> ReachVerdict.UNKNOWN
    }

    /** The surest first: what the test compared, the box's own address, then what the box answered. */
    // an address problem is everybody's; « the box filters » was only seen on eMule's port
    private fun cause(owner: String, main: List<PortCheck>, c: Context): ReachCause = when {
        c.vpn -> ReachCause.VPN
        c.tested in ADDRESS_CAUSES || (owner == TESTED_OWNER && c.tested != null && c.tested != ReachCause.UNKNOWN) -> c.tested!!
        address(c.boxAddress) != null -> address(c.boxAddress)!!
        c.mobile -> ReachCause.MOBILE
        !c.opens(owner) || main.none { it.state.decl.ipv4 } -> ReachCause.NOT_ASKED
        main.any { it.state.publicPort != null } -> ReachCause.BOX_FILTERS
        c.refused(owner) || main.any { it.state.note != null } -> ReachCause.BOX_REFUSED
        else -> ReachCause.UNKNOWN
    }

    /** An address that is not the box's own on the Internet: the operator's shared one, or a home network's. */
    private fun address(ip: String?): ReachCause? {
        val p = ip?.split('.')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 4 } ?: return null
        return when {
            p[0] == 100 && p[1] in 64..127 -> ReachCause.CGNAT
            p[0] == 10 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31) -> ReachCause.DOUBLE_NAT
            else -> null
        }
    }
}
