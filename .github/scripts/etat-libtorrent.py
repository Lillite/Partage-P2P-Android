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

# Travail Asio encore en attente sur le contexte de la session (ticket #112, second chemin) :
# le fil réseau ne s'arrête que lorsque plus rien n'est en attente. Pour chaque opération, le
# symbole de sa fonction de fin (func_) donne le type exact de l'opération et de son rappel ;
# pour chaque socket, la cible de /proc/PID/fd dit de quel descripteur il s'agit.
import os


def deref(v):
    try:
        return v.referenced_value() if v.type.code == gdb.TYPE_CODE_REF else v
    except gdb.error:
        return v


def symbole(op):
    try:
        f = int(op["func_"])
        s = gdb.execute("info symbol 0x%x" % f, to_string=True).strip()
        s = s.split(" in section")[0]
        # garder le type de l'opération, sans la liste complète de ses paramètres de modèle
        return court(s, 400)
    except gdb.error as x:
        return "?(%s)" % str(x).splitlines()[0][:60]


def file_ops(q, limite=20):
    """Opérations d'une op_queue (liste chaînée front_ → next_)."""
    ops, o = [], q["front_"]
    while int(o) and len(ops) < limite:
        ops.append(o.dereference())
        o = o.dereference()["next_"]
    return ops


def cible_fd(pid, fd):
    try:
        return os.readlink("/proc/%d/fd/%d" % (pid, fd))
    except OSError:
        return "?"


pid = gdb.selected_inferior().pid
for adr, s in sessions.items():
    print("=== travail Asio de la session_impl 0x%x" % adr)
    try:
        sch = deref(deref(s["m_io_context"])["impl_"])
        print("  outstanding_work = %s, stopped = %s, shutdown = %s" % (
            court(sch["outstanding_work_"], 60), sch["stopped_"], sch["shutdown_"]))
        vues = 0
        for i, op in enumerate(file_ops(sch["op_queue_"])):
            print("  prête[%d] : %s" % (i, symbole(op)))
            vues += 1
        reac = sch["task_"]
        reac = reac.cast(reac.dynamic_type).dereference()
        d = reac["registered_descriptors_"]["live_list_"]
        n = 0
        while int(d) and n < 300:
            ds = d.dereference()
            fd = int(ds["descriptor_"])
            noms = ("lecture", "écriture", "connexion/exception")
            en_attente = []
            for k in range(3):
                for op in file_ops(ds["op_queue_"][k], 5):
                    en_attente.append("%s : %s" % (noms[k], symbole(op)))
            vues += len(en_attente)
            if en_attente:
                print("  fd %d (%s)" % (fd, cible_fd(pid, fd)))
                for e in en_attente:
                    print("    " + e)
            n += 1
            d = ds["next_"]
        print("  descripteurs enregistrés : %d" % n)
        q = reac["timer_queues_"]["first_"]
        nq = 0
        while int(q) and nq < 20:
            qd = q.cast(q.dynamic_type).dereference()
            t, nt = qd["timers_"], 0
            while int(t) and nt < 200:
                for op in file_ops(t.dereference()["op_queue_"], 3):
                    print("  minuteur : %s" % symbole(op))
                    vues += 1
                nt += 1
                t = t.dereference()["next_"]
            print("  file de minuteurs %d : %d minuteur(s) actif(s)" % (nq, nt))
            nq += 1
            q = q.dereference()["next_"]
        # le reste du compte vient de gardes de travail sans opération : fils disque
        # (pread_disk_io::thread_fun), connexions de pairs encore en vie (peer_connection::m_work),
        # garde de la session (m_work, rendue par abort_stage2)
        print("  opérations vues : %d ; travail sans opération (gardes) : %d" % (
            vues, int(sch["outstanding_work_"]["_M_i"]) - vues))
    except Exception as x:
        print("  travail Asio : illisible (%s)" % str(x).splitlines()[0][:160])
