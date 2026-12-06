"""Adapter for the qBittorrent search engine interface inside a disposable Web Worker."""
import base64
import contextlib
import html
import io
import json
import re
import sys
import tempfile
import types
import urllib.error
import urllib.parse
import urllib.request
from email.message import Message
from urllib.response import addinfourl
from pathlib import Path
from js import partageRequest

sys.path.insert(0, "/vendor")


def request(url, data=None, headers=None, method=None):
    if data is not None and not isinstance(data, bytes):
        data = str(data).encode()
    payload = {"url": url, "headers": dict(headers or {}), "method": method or ("POST" if data is not None else "GET"),
               "body": base64.b64encode(data).decode() if data is not None else None}
    return json.loads(str(partageRequest(json.dumps(payload))))


def handle(handler, req):
    answer = request(req.full_url, req.data, req.header_items(), req.get_method())
    headers = Message()
    for key, values in answer.get("headers", {}).items():
        for value in values:
            headers.add_header(key, value)
    response = addinfourl(io.BytesIO(base64.b64decode(answer["body"])), headers, answer["url"], answer["status"])
    response.msg = answer.get("message", "")
    return response


urllib.request.HTTPSHandler.https_open = handle
urllib.request.HTTPHandler.http_open = handle
urllib.request.install_opener(urllib.request.build_opener(urllib.request.ProxyHandler({})))
import requests
from requests.structures import CaseInsensitiveDict


def requests_send(adapter, req, **kwargs):
    answer = request(req.url, req.body, req.headers.items(), req.method)
    response = requests.Response()
    response.status_code = answer["status"]
    response.url = answer["url"]
    response.headers = CaseInsensitiveDict({k: ", ".join(v) for k, v in answer.get("headers", {}).items()})
    response._content = base64.b64decode(answer["body"])
    response._content_consumed = True
    response.raw = io.BytesIO(response._content)
    response.encoding = requests.utils.get_encoding_from_headers(response.headers)
    response.reason = answer.get("message", "")
    response.request = req
    return response


requests.adapters.HTTPAdapter.send = requests_send
helpers = types.ModuleType("helpers")


def retrieve_url(url, custom_headers=None, request_data=None, ssl_context=None, unescape_html_entities=True):
    req = urllib.request.Request(url, request_data, custom_headers or {})
    with urllib.request.urlopen(req) as res:
        value = res.read().decode(res.headers.get_content_charset() or "utf-8", "replace")
    return html.unescape(value) if unescape_html_entities else value


def download_file(url, referer=None, ssl_context=None):
    req = urllib.request.Request(url, headers={"Referer": referer} if referer else {})
    with urllib.request.urlopen(req) as res, tempfile.NamedTemporaryFile(delete=False) as out:
        out.write(res.read())
        return out.name + " " + res.geturl()


helpers.retrieve_url, helpers.download_file = retrieve_url, download_file
helpers.htmlentitydecode = html.unescape
helpers.HEADERS = helpers._headers = {"User-Agent": "Mozilla/5.0 (Android) Partage-P2P/0.2"}
sys.modules["helpers"] = helpers
import novaprinter
rows = []


def emit(record):
    if len(rows) >= 500 or not isinstance(record, dict):
        return
    title, link = str(record.get("name", "")), str(record.get("link", ""))
    if title and link and len(link) <= 16384:
        try:
            size = novaprinter.anySizeToBytes(record.get("size", -1))
        except (ValueError, TypeError):
            size = -1
        seeds = str(record.get("seeds", -1))
        rows.append({"name": title[:500], "url": link, "bytes": size, "seeds": int(seeds) if seeds.isdigit() else -1})


novaprinter.prettyPrinter = novaprinter.prettyPrint = emit


def execute(job):
    name = job["module"]
    module = types.ModuleType(name)
    module.__file__ = "/engines/" + name + ".py"
    module.__package__ = "engines"
    engines = types.ModuleType("engines")
    engines.__path__ = ["/engines"]
    sys.modules["engines"] = engines
    sys.modules["engines." + name] = sys.modules[name] = module
    exec(compile(job["code"], module.__file__, "exec"), module.__dict__)
    engine = getattr(module, name)()
    if job["action"] == "search":
        engine.search(urllib.parse.quote(job["query"]), "all")
        return {"rows": rows}
    link = job["url"]
    if not hasattr(engine, "download_torrent") or link.lower().startswith("magnet:"):
        return {"url": link}
    output = io.StringIO()
    with contextlib.redirect_stdout(output):
        ret = engine.download_torrent(link)
    lines = (str(ret or "") + "\n" + output.getvalue()).splitlines()
    for line in reversed(lines):
        value = line.strip().split(" ", 1)[0]
        if value.startswith(("https://", "magnet:?")):
            return {"url": value}
        if value.startswith("/") and Path(value).is_file() and Path(value).stat().st_size <= 8 * 1024 * 1024:
            return {"torrent": base64.b64encode(Path(value).read_bytes()).decode()}
    raise ValueError("Le script n’a renvoyé ni magnet ni fichier torrent")


json.dumps(execute(json.loads(_job_json)))
