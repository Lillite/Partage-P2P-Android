# État interne des sessions libtorrent d'un processus figé (ticket #112), lu par gdb en lecture
# seule (aucune fonction du processus n'est appelée) :
#   gdb -p PID -batch -ex 'source etat-libtorrent.py'
import gdb


def court(v, n=300):
    s = str(v).replace("\n", " ")
    return s if len(s) <= n else s[:n] + "…"


def champ(v, chemin):
    try:
        for c in chemin.split("."):
            v = v[c]
        return v
    except (gdb.error, KeyError) as e:
        return "?(%s)" % str(e).splitlines()[0][:80]


def elements(v):
    """Éléments d'un conteneur de la bibliothèque standard, par son afficheur (pretty printer)."""
    vis = gdb.default_visualizer(v) if isinstance(v, gdb.Value) else None
    if vis is None or not hasattr(vis, "children"):
        return None
    try:
        return [e for _, e in vis.children()]
    except Exception:  # afficheur qui ne sait pas lire ce type : on n'abandonne pas le reste
        return None


def noeuds_rb(v):
    """Adresses des valeurs d'un std::set / std::map / std::multimap (arbre rouge-noir), lues
    directement : les afficheurs de libstdc++ ne savent pas toujours les parcourir ici."""
    impl = v["_M_t"]["_M_impl"]
    tete = impl["_M_header"]
    n = int(impl["_M_node_count"])
    base = tete.type.sizeof  # la valeur suit l'en-tête du nœud
    vus, x = [], tete["_M_left"]
    fin = int(tete.address)
    while int(x) != fin and len(vus) < n:
        vus.append(int(x) + base)
        if int(x["_M_right"]):
            x = x["_M_right"]
            while int(x["_M_left"]):
                x = x["_M_left"]
        else:
            y = x["_M_parent"]
            while int(x) == int(y["_M_right"]):
                x, y = y, y["_M_parent"]
            x = y if int(x["_M_right"]) != int(y) else x
    return n, vus


def vecteur(v):
    """Éléments d'un std::vector (ou d'une classe qui en hérite), lus directement."""
    w = v
    for _ in range(4):  # aux::vector, torrent_list… héritent de std::vector
        try:
            impl = w["_M_impl"]
            debut, fin = impl["_M_start"], impl["_M_finish"]
            n = (int(fin) - int(debut)) // max(1, debut.dereference().type.sizeof)
            return [(debut + i).dereference() for i in range(min(n, 1000))]
        except gdb.error:
            champs = w.type.strip_typedefs().fields()
            if not champs or not champs[0].is_base_class:
                return None
            w = w[champs[0]]
    return None


def taille(v):
    if not isinstance(v, gdb.Value):
        return "?"
    t = v.type.strip_typedefs()
    for chemin in (("_M_t", "_M_impl", "_M_node_count"), ("_M_h", "_M_element_count")):
        try:
            w = v
            for c in chemin:
                w = w[c]
            return int(w)
        except gdb.error:
            pass
    try:  # std::deque
        impl = v["_M_impl"]
        debut, fin = impl["_M_start"], impl["_M_finish"]
        par_bloc = int(debut["_M_last"]) - int(debut["_M_first"])
        if par_bloc > 0 and "_M_node" in [f.name for f in debut.type.strip_typedefs().fields()]:
            taille_el = max(1, debut["_M_cur"].dereference().type.sizeof)
            blocs = (int(fin["_M_node"]) - int(debut["_M_node"])) // 8  # pointeurs de 8 octets (x86_64)
            return (blocs - 1) * (par_bloc // taille_el) + (int(fin["_M_cur"]) - int(fin["_M_first"])) // taille_el \
                + (int(debut["_M_last"]) - int(debut["_M_cur"])) // taille_el
    except gdb.error:
        pass
    el = vecteur(v)
    if el is None:
        el = elements(v)
    return "?" if el is None else len(el)


def pointe(p):
    """Objet pointé par un shared_ptr, unique_ptr ou pointeur nu."""
    for nom in ("_M_ptr",):
        try:
            return p[nom].dereference()
        except gdb.error:
            pass
    try:
        return p.dereference()
    except gdb.error:
        vis = gdb.default_visualizer(p)
        if vis is not None and hasattr(vis, "children"):
            for _, e in vis.children():
                return e.dereference()
        raise


sessions = {}
for inf in gdb.inferiors():
    for th in inf.threads():
        th.switch()
        f = gdb.newest_frame()
        type_session = None  # « libtorrent::session * », lu sur le symbole de ~session
        while f is not None:
            nom = f.name() or ""
            try:
                if "libtorrent::session::~session" in nom and f.function() is not None:
                    params = f.function().type.fields()
                    if params:
                        type_session = params[0].type.strip_typedefs()
                if "session_impl::" in nom:
                    t = f.read_var("this")
                    if int(t) and int(t) not in sessions:
                        sessions[int(t)] = t.dereference()
                elif "delete_1session" in nom and type_session is not None:
                    # Session en cours de destruction : son « this » est optimisé dans ~session,
                    # mais le pointeur passé par Java (jarg1) est lisible ; l'implémentation est
                    # derrière m_impl (shared_ptr).
                    ses = gdb.Value(int(f.read_var("jarg1"))).cast(type_session).dereference()
                    t = ses["m_impl"]["_M_ptr"]
                    if int(t) and int(t) not in sessions:
                        print("(session en cours de destruction : 0x%x, fil %d)" % (int(t), th.num))
                        sessions[int(t)] = t.dereference()
            except (gdb.error, ValueError, RuntimeError) as x:
                print("(fil %d, %s : illisible, %s)" % (th.num, nom[:60], str(x).splitlines()[0][:80]))
            f = f.older()

print("Sessions libtorrent trouvées : %d" % len(sessions))
for adr, s in sessions.items():
    print("=== session_impl 0x%x" % adr)
    for c in ["m_abort", "m_paused"]:
        print("  %s = %s" % (c, court(champ(s, c))))
    for c in ["m_undead_peers", "m_connections", "m_listen_sockets",
              "m_utp_socket_manager.m_utp_sockets", "m_utp_socket_manager.m_stalled_sockets",
              "m_tracker_manager.m_http_conns", "m_tracker_manager.m_udp_conns",
              "m_tracker_manager.m_queued", "m_tracker_manager.m_websocket_conns", "m_torrents"]:
        print("  %s : %s élément(s)" % (c, taille(champ(s, c))))
    try:
        mm = champ(s, "m_utp_socket_manager.m_utp_sockets")
        t_utp = mm.type.strip_typedefs().template_argument(1).template_argument(0).pointer()
        void_pp = gdb.lookup_type("void").pointer().pointer()
        n, vals = noeuds_rb(mm)
        for i, a in enumerate(vals):
            # pair<const uint16_t, unique_ptr<utp_socket_impl>> : le pointeur est au 2e mot.
            ptr = gdb.Value(a + 8).cast(void_pp).dereference()
            u = ptr.cast(t_utp).dereference()
            print("  utp[%d]: " % i + ", ".join("%s=%s" % (c, court(champ(u, c), 60)) for c in
                  ["m_state", "m_stalled", "m_attached", "m_num_timeouts", "m_error",
                   "m_write_buffer_size", "m_bytes_in_flight", "m_timeout"]))
            if i >= 400:
                print("  … (tronqué)")
                break
    except Exception as x:
        print("  utp: illisible (%s)" % x)
    for i, e in enumerate(vecteur(champ(s, "m_undead_peers")) if isinstance(champ(s, "m_undead_peers"), gdb.Value) else []):
        print("  undead[%d] = %s" % (i, court(e, 200)))
        if i > 50:
            break
    ls = champ(s, "m_listen_sockets")
    for i, e in enumerate((vecteur(ls) or []) if isinstance(ls, gdb.Value) else []):
        try:
            l = pointe(e)
            print("  listen[%d] : udp write_blocked=%s" % (i, court(champ(pointe(l["udp_sock"]), "write_blocked"))))
        except gdb.error as x:
            print("  listen[%d] : illisible (%s)" % (i, x))
    # Trackers WebSocket (WebTorrent) : tracker_manager::empty() compte ces connexions, que la
    # fermeture attend (voir aussi le correctif 0008 et le ticket #112).
    ws = champ(s, "m_tracker_manager.m_websocket_conns")
    try:
        h = ws["_M_h"]
        noeud = h["_M_before_begin"]["_M_nxt"]
        t_val = ws.type.strip_typedefs().template_argument(1)  # shared_ptr<websocket_tracker_connection>
        t_cle = ws.type.strip_typedefs().template_argument(0)
        i = 0
        while int(noeud) and i < 50:
            base = int(noeud) + 8  # après _M_nxt (pointeur de 8 octets : x86_64, libstdc++)
            cle = gdb.Value(base).cast(t_cle.pointer()).dereference()
            val = gdb.Value(base + t_cle.sizeof).cast(t_val.pointer()).dereference()
            c = pointe(val)
            ws_ptr = champ(c, "m_websocket")
            ouvert = "non" if isinstance(ws_ptr, gdb.Value) and int(ws_ptr["_M_ptr"]) == 0 else "oui"
            print("  websocket[%d] : %s, socket présente=%s, en attente=%s, rappels=%s" % (
                i, court(cle, 120), ouvert, taille(champ(c, "m_pending")), taille(champ(c, "m_callbacks"))))
            noeud = noeud["_M_nxt"]
            i += 1
    except Exception as x:
        print("  websocket : illisible (%s)" % str(x).splitlines()[0][:120])
