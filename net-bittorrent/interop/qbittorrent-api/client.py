"""Drives the app's qBittorrent-compatible API with the real qbittorrent-api library (LE-26).

Run by QbtApiInteropTest: python client.py PORT PASSWORD TORRENT APIKEY. Each step prints
« OK name » or « ÉCHEC name : cause »; the exit code is the number of failed steps.
"""

import sys
import time

import qbittorrentapi

port, password, torrent, api_key = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4]
failed = 0


def step(name, check):
    global failed
    try:
        check()
        print(f"OK {name}", flush=True)
    except Exception as e:  # every failure is reported, the next steps still run
        failed += 1
        print(f"ÉCHEC {name} : {type(e).__name__}: {e}", flush=True)


def until(what, cond, seconds=30):
    end = time.time() + seconds
    while time.time() < end:
        if cond():
            return
        time.sleep(0.5)
    raise AssertionError(f"délai dépassé : {what}")


c = qbittorrentapi.Client(host="127.0.0.1", port=int(port), username="admin", password=password,
                          RAISE_NOTIMPLEMENTEDERROR_FOR_UNIMPLEMENTED_API_ENDPOINTS=True)
state = {}


def login():
    c.auth_log_in()
    assert c.is_logged_in


def bad_login():
    other = qbittorrentapi.Client(host="127.0.0.1", port=int(port), username="admin", password="faux")
    try:
        other.auth_log_in()
    except qbittorrentapi.LoginFailed:
        return
    raise AssertionError("mot de passe faux accepté")


def versions():
    assert c.app.version == "v5.3.1", c.app.version
    assert c.app.web_api_version == "2.16.2", c.app.web_api_version
    assert "qt" in c.app.build_info


def preferences():
    prefs = c.app.preferences
    assert "listen_port" in prefs
    c.app.set_preferences({"dht": True, "dl_limit": 8192})
    assert c.app.preferences["dl_limit"] == 8192


def add():
    c.torrents_create_category(name="films")
    assert "films" in c.torrents_categories()
    r = c.torrents_add(torrent_files=torrent, category="films", tags=["x", "y"], is_stopped=True, rename="Nom API")
    # Web API 2.14.0+: counts and ids instead of « Ok. »
    assert r["success_count"] == 1 and r["failure_count"] == 0, r
    assert len(r["added_torrent_ids"]) == 1, r
    until("torrent ajouté", lambda: len(c.torrents_info()) == 1)
    state["hash"] = c.torrents_info()[0].hash


def read():
    t = c.torrents_info(torrent_hashes=state["hash"])[0]
    assert t.name == "Nom API", t.name
    assert t.category == "films"
    assert set(t.tags.split(", ")) == {"x", "y"}
    assert c.torrents_properties(torrent_hash=state["hash"]).infohash_v1 == state["hash"]
    assert len(c.torrents_files(torrent_hash=state["hash"])) == 2
    assert c.torrents_trackers(torrent_hash=state["hash"])[0].url == "** [DHT] **"
    assert len(c.torrents_piece_hashes(torrent_hash=state["hash"])) > 0
    assert c.torrents_export(torrent_hash=state["hash"])[:1] == b"d"


def actions():
    h = state["hash"]
    c.torrents_start(torrent_hashes=h)
    until("en partage", lambda: c.torrents_info(torrent_hashes=h)[0].state in ("uploading", "stalledUP"), 60)
    c.torrents_stop(torrent_hashes=h)
    until("arrêté", lambda: c.torrents_info(torrent_hashes=h)[0].state == "stoppedUP")
    c.torrents_add_tags(tags="z", torrent_hashes=h)
    until("étiquette", lambda: "z" in c.torrents_info(torrent_hashes=h)[0].tags)
    c.torrents_set_download_limit(limit=1000, torrent_hashes=h)
    until("limite", lambda: c.torrents_download_limit(torrent_hashes=h)[h] == 1000)
    c.torrents_file_priority(torrent_hash=h, file_ids=0, priority=0)
    until("priorité", lambda: c.torrents_files(torrent_hash=h)[0].priority == 0)
    c.torrents_rename(torrent_hash=h, new_torrent_name="Renommé")
    until("renommé", lambda: c.torrents_info(torrent_hashes=h)[0].name == "Renommé")


def sync():
    first = c.sync_maindata()
    assert first.full_update
    nxt = c.sync_maindata(rid=first.rid)
    assert not nxt.get("full_update", False)
    assert "connection_status" in c.transfer_info()
    assert c.sync_torrent_peers(torrent_hash=state["hash"]).full_update


def log():
    assert len(c.log_main()) > 0


def api_key():
    k = qbittorrentapi.Client(host="127.0.0.1", port=int(port), api_key=api_key)
    k.auth_log_in()
    assert k.app.version == "v5.3.1"


def delete():
    c.torrents_delete(delete_files=False, torrent_hashes=state["hash"])
    until("supprimé", lambda: len(c.torrents_info()) == 0)
    c.torrents_remove_categories(categories="films")
    assert "films" not in c.torrents_categories()
    c.auth_log_out()


for name, check in [
    ("connexion", login), ("mot de passe faux refusé", bad_login), ("versions", versions),
    ("préférences", preferences), ("ajout d'un .torrent", add), ("lectures", read), ("actions", actions),
    ("synchronisation", sync), ("journal", log), ("clé d'API", api_key), ("suppression", delete),
]:
    step(name, check)
sys.exit(failed)
