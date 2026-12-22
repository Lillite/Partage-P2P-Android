# Copyright 2026 The Partage P2P authors
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

"""Runs qBittorrent search plugins for Partage P2P (LD-39).

This extension has no Internet permission: a plugin's requests through urllib (which is what
qBittorrent's helpers use) are handed to the Kotlin side, which asks the app, which makes them with
its own protections. A plugin that opens a socket itself gets a refusal from Android.

Each search or download runs on its own thread with a « task » (a Kotlin object): where results,
requests, the printed output and the errors of that thread go. Threads a plugin starts inherit the
task of the thread that started them.
"""

import concurrent.futures
import email.message
import hashlib
import io
import json
import os
import sys
import tempfile
import threading
import types
import urllib.error
import urllib.parse
import urllib.request
import urllib.response

CATEGORIES = ("all", "anime", "books", "games", "movies", "music", "pictures", "software", "tv")
MAX_LOG = 4000

_local = threading.local()
_modules = {}
_modules_lock = threading.Lock()
_base = None


class Cancelled(Exception):
    """The app stopped this search (cancelled, or out of time)."""


def current_task():
    task = getattr(_local, "task", None)
    if task is None:
        raise RuntimeError("Partage P2P : aucune recherche en cours sur ce fil")
    return task


def check_cancelled():
    if current_task().cancelled():
        raise Cancelled()


# ---- threads started by a plugin keep the task of their parent ----
#
# The task is taken when the thread starts and set in _bootstrap_inner, which runs before run():
# a Thread subclass with its own run() keeps it too. A pool (concurrent.futures) reuses its threads
# from one search to the next: each job carries the task of the thread that submitted it.

_thread_start = threading.Thread.start
_thread_bootstrap = threading.Thread._bootstrap_inner


def _start(self, *args, **kwargs):
    self._partage_task = getattr(_local, "task", None)
    self._partage_out = getattr(_local, "out", None)
    return _thread_start(self, *args, **kwargs)


def _bootstrap_inner(self):
    task = getattr(self, "_partage_task", None)
    if task is not None:
        _local.task = task
        _local.out = getattr(self, "_partage_out", None)
    return _thread_bootstrap(self)


threading.Thread.start = _start
threading.Thread._bootstrap_inner = _bootstrap_inner


def _with_task(fn, task, out):
    def run(*args, **kwargs):
        before = (getattr(_local, "task", None), getattr(_local, "out", None))
        _local.task, _local.out = task, out
        try:
            return fn(*args, **kwargs)
        finally:
            _local.task, _local.out = before
    return run


_pool_submit = concurrent.futures.ThreadPoolExecutor.submit


def _submit(self, fn, /, *args, **kwargs):
    task = getattr(_local, "task", None)
    if task is not None:
        fn = _with_task(fn, task, getattr(_local, "out", None))
    return _pool_submit(self, fn, *args, **kwargs)


concurrent.futures.ThreadPoolExecutor.submit = _submit


# ---- printed output: per task (download_torrent prints its answer), errors to the app's log ----

class _Output(io.TextIOBase):
    def __init__(self, original, error):
        self._original = original
        self._error = error

    def writable(self):
        return True

    def write(self, text):
        task = getattr(_local, "task", None)
        if task is None:
            # Outside a plugin: the extension's own output (Android's log)
            return self._original.write(text) if self._original is not None else len(text)
        if self._error:
            task.log(str(text)[-MAX_LOG:])
        else:
            out = getattr(_local, "out", None)
            if out is not None:
                out.write(text)
        return len(text)

    def flush(self):
        if self._original is not None and getattr(_local, "task", None) is None:
            self._original.flush()


sys.stdout = _Output(sys.stdout, False)
sys.stderr = _Output(sys.stderr, True)


# ---- urllib: every request goes to the app ----

class _Response(urllib.response.addinfourl):
    def __init__(self, body, headers, url, code, reason):
        super().__init__(io.BytesIO(body), headers, url, code)
        self.reason = reason

    def getheader(self, name, default=None):
        return self.headers.get(name, default)

    def getheaders(self):
        return list(self.headers.items())


def _headers_of(flat):
    msg = email.message.Message()
    flat = list(flat or [])
    for i in range(0, len(flat) - 1, 2):
        msg[str(flat[i])] = str(flat[i + 1])
    return msg


def _body_of(data):
    if data is None:
        return None
    if isinstance(data, str):
        return data.encode("utf-8")
    if isinstance(data, (bytes, bytearray, memoryview)):
        return bytes(data)
    if hasattr(data, "read"):
        return data.read()
    return b"".join(bytes(part) for part in data)


def _open(self, fullurl, data=None, timeout=None):
    check_cancelled()
    request = fullurl if isinstance(fullurl, urllib.request.Request) else urllib.request.Request(fullurl)
    if data is not None:
        request.data = data
    flat = []
    for name, value in request.header_items():
        flat += [str(name), str(value)]
    answer = current_task().http(request.full_url, request.get_method(), flat, _body_of(request.data))
    check_cancelled()
    if answer.getError() is not None:
        raise urllib.error.URLError(str(answer.getError()))
    headers = _headers_of(answer.getHeaders())
    body = bytes(answer.getBody() or b"")
    status = int(answer.getStatus())
    url = str(answer.getUrl())
    reason = str(answer.getReason() or "")
    if status >= 400:
        raise urllib.error.HTTPError(url, status, reason, headers, io.BytesIO(body))
    return _Response(body, headers, url, status, reason)


urllib.request.OpenerDirector.open = _open


# ---- what the Kotlin side calls ----

def init(base, temp):
    """Where plugins live (their own files, such as a config next to them) and the temporary files."""
    global _base
    _base = str(base)
    os.makedirs(_base, exist_ok=True)
    os.makedirs(str(temp), exist_ok=True)
    os.environ["TMPDIR"] = str(temp)
    tempfile.tempdir = str(temp)


def _load(file, code):
    file = str(file)
    code = str(code)
    digest = hashlib.sha256(code.encode("utf-8")).hexdigest()
    key = (file, digest)
    with _modules_lock:
        module = _modules.get(key)
    if module is not None:
        return module
    stem = file[:-3]
    # Registered under a private name of its own (dataclasses, pickle and typing look a class's module
    # up in sys.modules), never under the plugin's name: it cannot stand in for a real module.
    module = types.ModuleType("_partage_extension_%s_%s" % (stem, digest[:12]))
    folder = os.path.join(_base or tempfile.gettempdir(), stem)
    os.makedirs(folder, exist_ok=True)
    module.__file__ = os.path.join(folder, file)
    sys.modules[module.__name__] = module
    try:
        exec(compile(code, file, "exec"), module.__dict__)
    except BaseException:
        sys.modules.pop(module.__name__, None)
        raise
    with _modules_lock:
        _modules[key] = module
    return module


def _plugin_class(file, code):
    stem = str(file)[:-3]
    cls = getattr(_load(file, code), stem, None)
    if not isinstance(cls, type):
        raise ValueError("l'extension n'a pas de classe « %s »" % stem)
    return cls


def _run(task, body):
    """Runs body() as task: its results, requests, output and errors go to that task."""
    _local.task = task
    _local.out = io.StringIO()
    try:
        return body(_local.out)
    finally:
        _local.task = None
        _local.out = None


def check(task, file, code):
    """Loads a plugin and says what it is, as JSON: name, site, categories, own downloads.

    Loading runs the plugin's top level: it does so as a task, with a deadline, like a search."""
    def body(_out):
        cls = _plugin_class(file, code)
        stem = str(file)[:-3]
        supported = getattr(cls, "supported_categories", None)
        return json.dumps({
            "name": str(getattr(cls, "name", "") or stem),
            "url": str(getattr(cls, "url", "") or ""),
            # none at all: nova2 then calls search(what) alone, whatever the category
            "categories": [c for c in CATEGORIES if c in supported] if supported else [],
            "downloads": callable(getattr(cls, "download_torrent", None)),
        })
    return _run(task, body)


def _printed_hits(task, text):
    """Result lines a plugin printed itself (nova2 reads its output): link|name|size|seeds|leech|engine_url[|desc|date]."""
    for line in text.splitlines():
        if line.count("|") >= 5 and (line.startswith("magnet:") or line.startswith("http")):
            task.hit(line.rstrip("\r\n"))


def search(task, file, code, words, category):
    """The plugin's search, as qBittorrent's nova2 calls it: the words URL-quoted, one category.

    As in nova2: a plugin without supported_categories gets search(what) alone; a plugin that does
    not list the category is not asked at all."""
    def body(out):
        cls = _plugin_class(file, code)
        supported = getattr(cls, "supported_categories", None)
        what = urllib.parse.quote(str(words))
        if not supported:
            cls().search(what)
        elif str(category) in supported:
            cls().search(what, str(category))
        _printed_hits(task, out.getvalue())
    _run(task, body)


def download(task, file, code, url):
    """The plugin's download_torrent: it prints « path url » (a file it wrote) or a magnet."""
    def body(out):
        cls = _plugin_class(file, code)
        cls().download_torrent(str(url))
        line = next((l.strip() for l in out.getvalue().splitlines() if l.strip()), "")
        if not line:
            raise ValueError("l'extension n'a rien téléchargé")
        first = line.split(" ", 1)[0]
        if first.lower().startswith("magnet:"):
            task.magnet(first)
            return
        try:
            with open(first, "rb") as f:
                data = f.read(8 * 1024 * 1024 + 1)
        finally:
            if os.path.dirname(os.path.abspath(first)) == os.path.abspath(tempfile.gettempdir()):
                try:
                    os.remove(first)
                except OSError:
                    pass
        task.torrent(data)
    _run(task, body)
