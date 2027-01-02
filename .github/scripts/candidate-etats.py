"""État de l'appli relevé sur l'émulateur, comparé à celui d'avant : rien de vidé, d'abîmé ni d'oublié.
Usage : candidate-etats.py <relevé> <référence> <md4 du fichier fini> <empreinte du torrent témoin>"""
import html, json, os, re, sqlite3, sys
d, ref, md4, marque = sys.argv[1:]
mal = []
def tous(r): return {os.path.relpath(os.path.join(a, f), r): os.path.join(a, f) for a, _, fs in os.walk(r) for f in fs}
# un téléchargement de liste en cours quand l'appli est tuée : fichier provisoire, refait au lancement suivant
PROVISOIRE = re.compile(r"\.download$")
T = {k: p for k, p in tous(d).items() if not PROVISOIRE.search(k)}
R = {k: p for k, p in tous(ref).items() if not PROVISOIRE.search(k)} if os.path.isdir(ref) else {}
n = 0
for k, p in T.items():
    if not os.path.isfile(p): continue
    if open(p, "rb").read(16).startswith(b"SQLite format 3"):
        n += 1
        try:
            r = sqlite3.connect(p).execute("pragma integrity_check").fetchone()[0]
            if r != "ok": mal.append(f"base {k} : {r}")
        except sqlite3.Error as e: mal.append(f"base {k} : {e}")
    if k.endswith(".json") and "journal" not in k and open(p, "rb").read(1) in (b"{", b"["):  # les autres sont scellés
        try: json.load(open(p))
        except ValueError as e: mal.append(f"json {k} : {e}")
    if not os.path.getsize(p) and k in R and os.path.getsize(R[k]) and "i2pd/" not in k: mal.append(f"vidé : {k}")
for k in R:
    if k not in T and k + ".bak" not in T and re.search(r"(shared_prefs/reglages|databases/[^-]*$|files/ed2k/|files/bittorrent/)", k): mal.append(f"disparu : {k}")
r = d + "/shared_prefs/reglages.xml"  # Android reprend le .bak quand il existe
x = html.unescape(open(r + ".bak" if os.path.exists(r + ".bak") else r).read())
for v in ('"finishedFolder":"content', '"onboardingDone":true'):
    if v not in x: mal.append("réglage perdu : " + v)
q = d + f"/files/ed2k/downloads/{md4}.properties"
if not os.path.exists(q) or "finishedAt=1700000000000" not in open(q).read(): mal.append("téléchargement eMule oublié")
bt = [k for k in T if k.startswith("files/bittorrent")]
if not any(marque.encode() in open(T[k], "rb").read().lower() or marque in k.lower() for k in bt): mal.append("torrent oublié")
print(f"{len(T)} fichiers, {n} bases contrôlées ; mis de côté : {[k for k in T if re.search('abim|corrupt|illisible', k, re.I)]}")
print("\n".join(mal))
sys.exit(bool(mal))
