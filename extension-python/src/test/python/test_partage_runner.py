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

"""LD-39: the extension's Python side, run on a PC with a fake of the Kotlin task.

python3 -m unittest discover -s extension-python/src/test/python
"""

import gzip
import json
import os
import sys
import tempfile
import threading
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "..", "main", "python"))

import partage_runner  # noqa: E402

PLUGIN = '''
#VERSION: 1.2
# AUTHORS: Exemple
import threading
from helpers import retrieve_url, download_file
from novaprinter import prettyPrinter

class exemple(object):
    url = "https://exemple.test"
    name = "Exemple"
    supported_categories = {"all": "0", "movies": "1", "music": "2"}

    def search(self, what, cat="all"):
        page = retrieve_url(self.url + "/q?w=" + what + "&c=" + self.supported_categories[cat])
        found = []
        def worker(line):
            n, s = line.split(";")
            prettyPrinter({"link": "https://exemple.test/" + n + ".torrent", "name": n + " é|x", "size": s,
                           "seeds": 3, "leech": 1, "engine_url": self.url, "desc_link": "https://exemple.test/d/" + n})
        threads = [threading.Thread(target=worker, args=(l,)) for l in page.splitlines() if l]
        for t in threads: t.start()
        for t in threads: t.join()

    def download_torrent(self, info):
        print(download_file(info, referer=self.url))
'''


class Answer:
    def __init__(self, status=200, body=b"", headers=(), url="", error=None, reason="OK"):
        self.status, self.body, self.headers, self.url, self.error, self.reason = status, body, list(headers), url, error, reason

    def getStatus(self): return self.status
    def getBody(self): return self.body
    def getHeaders(self): return self.headers
    def getUrl(self): return self.url
    def getError(self): return self.error
    def getReason(self): return self.reason


class Task:
    def __init__(self, pages):
        self.pages = pages
        self.requests = []
        self.lines = []
        self.logs = []
        self.stop = False
        self.got = None
        self.lock = threading.Lock()

    def http(self, url, method, headers, body):
        with self.lock:
            self.requests.append((url, method, dict(zip(headers[::2], headers[1::2])), body))
        return self.pages(url)

    def hit(self, line):
        with self.lock:
            self.lines.append(line)

    def cancelled(self): return self.stop
    def log(self, text): self.logs.append(text)
    def magnet(self, uri): self.got = ("magnet", uri)
    def torrent(self, data): self.got = ("torrent", bytes(data))


class RunnerTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.dir = tempfile.mkdtemp()
        partage_runner.init(os.path.join(cls.dir, "extensions"), os.path.join(cls.dir, "tmp"))

    def test_check_says_what_the_plugin_is(self):
        info = json.loads(partage_runner.check(Task(None), "exemple.py", PLUGIN))
        self.assertEqual({"name": "Exemple", "url": "https://exemple.test", "categories": ["all", "movies", "music"], "downloads": True}, info)

    def test_check_refuses_a_file_without_its_class(self):
        with self.assertRaises(ValueError):
            partage_runner.check(Task(None), "autre.py", PLUGIN)

    def test_search_goes_through_the_task_from_every_thread(self):
        task = Task(lambda url: Answer(body="un;1.5 GB\ndeux;700 KB\n".encode(), headers=["Content-Type", "text/plain; charset=utf-8"], url=url))
        partage_runner.search(task, "exemple.py", PLUGIN, "le film", "movies")
        self.assertEqual(1, len(task.requests))
        url, method, headers, body = task.requests[0]
        self.assertEqual("https://exemple.test/q?w=le%20film&c=1", url)
        self.assertEqual("GET", method)
        self.assertIn("Firefox", headers["User-agent"])
        self.assertIsNone(body)
        self.assertEqual(sorted([
            "https://exemple.test/deux.torrent|deux%20%C3%A9%7Cx|716800|3|1|https://exemple.test|https://exemple.test/d/deux|-1",
            "https://exemple.test/un.torrent|un%20%C3%A9%7Cx|1610612736|3|1|https://exemple.test|https://exemple.test/d/un|-1",
        ]), sorted(task.lines))

    def test_gzip_and_errors_as_qbittorrent(self):
        task = Task(lambda url: Answer(body=gzip.compress(b"trois;1 MB\n"), url=url))
        partage_runner.search(task, "exemple.py", PLUGIN, "x", "all")
        self.assertEqual(["https://exemple.test/trois.torrent|trois%20%C3%A9%7Cx|1048576|3|1|https://exemple.test|https://exemple.test/d/trois|-1"], task.lines)
        # retrieve_url gives an empty page on an error, as in qBittorrent: no result, no exception
        refused = Task(lambda url: Answer(error="adresse du réseau local refusée"))
        partage_runner.search(refused, "exemple.py", PLUGIN, "x", "all")
        self.assertEqual([], refused.lines)
        missing = Task(lambda url: Answer(status=404, reason="Not Found", url=url))
        partage_runner.search(missing, "exemple.py", PLUGIN, "x", "all")
        self.assertEqual([], missing.lines)

    def test_a_cancelled_search_stops(self):
        task = Task(lambda url: Answer(body=b"un;1\n", url=url))
        task.stop = True
        with self.assertRaises(partage_runner.Cancelled):
            partage_runner.search(task, "exemple.py", PLUGIN, "x", "all")
        self.assertEqual([], task.requests)

    def test_download_torrent_gives_the_file_and_removes_it(self):
        task = Task(lambda url: Answer(body=b"d8:announce0:e", url=url))
        partage_runner.download(task, "exemple.py", PLUGIN, "https://exemple.test/un.torrent")
        self.assertEqual(("torrent", b"d8:announce0:e"), task.got)
        self.assertEqual("https://exemple.test", task.requests[0][2]["Referer"])
        self.assertEqual([], os.listdir(os.path.join(self.dir, "tmp")))

    def test_download_torrent_can_give_a_magnet(self):
        code = PLUGIN.replace("print(download_file(info, referer=self.url))", "print('magnet:?xt=urn:btih:' + 'a' * 40 + ' ' + info)")
        task = Task(lambda url: Answer())
        partage_runner.download(task, "exemple.py", code, "https://exemple.test/un")
        self.assertEqual(("magnet", "magnet:?xt=urn:btih:" + "a" * 40), task.got)

    def test_post_and_headers_reach_the_app(self):
        code = PLUGIN.replace('page = retrieve_url(self.url + "/q?w=" + what + "&c=" + self.supported_categories[cat])',
                              'page = retrieve_url(self.url + "/api", {"X-Cle": "1"}, ("q=" + what).encode())')
        task = Task(lambda url: Answer(body=b"", url=url))
        partage_runner.search(task, "exemple.py", code, "a b", "all")
        url, method, headers, body = task.requests[0]
        self.assertEqual(("POST", b"q=a%20b", "1"), (method, body, headers["X-cle"]))

    def test_delimiter_in_a_link_is_refused_and_logged(self):
        code = PLUGIN.replace('"link": "https://exemple.test/" + n + ".torrent"', '"link": "https://exemple.test/|" + n')
        task = Task(lambda url: Answer(body=b"un;1\n", url=url))
        partage_runner.search(task, "exemple.py", code, "x", "all")
        self.assertEqual([], task.lines)
        self.assertTrue(any("unexpected delimiter" in l for l in task.logs))

    def test_output_outside_a_task_goes_to_the_console(self):
        print("rien")  # no task on this thread: the extension's own log


if __name__ == "__main__":
    unittest.main()


NOVA2 = """
import concurrent.futures, dataclasses, threading
from novaprinter import prettyPrinter

POOL = concurrent.futures.ThreadPoolExecutor(2)

@dataclasses.dataclass
class Item:
    name: str

class Worker(threading.Thread):
    def run(self):
        prettyPrinter({"link": "magnet:?xt=urn:btih:" + "a" * 40, "name": Item("fil").name, "size": 1, "seeds": 1, "leech": 0, "engine_url": "u"})

class nova(object):
    url = "https://nova.test"
    name = "Nova"
    supported_categories = {"music": "2"}

    def search(self, what, cat="all"):
        w = Worker(); w.start(); w.join()
        POOL.submit(prettyPrinter, {"link": "magnet:?xt=urn:btih:" + "b" * 40, "name": "pool", "size": 1, "seeds": 1, "leech": 0, "engine_url": "u"}).result()
        print("magnet:?xt=urn:btih:" + "c" * 40 + "|imprime|1|1|0|u|d|-1")
"""

BARE = """
from novaprinter import prettyPrinter
class nue(object):
    url = "https://nue.test"
    name = "Nue"
    def search(self, what):
        prettyPrinter({"link": "magnet:?xt=urn:btih:" + "d" * 40, "name": what, "size": 1, "seeds": 1, "leech": 0, "engine_url": "u"})
"""


class Nova2Test(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.dir = tempfile.mkdtemp()
        partage_runner.init(os.path.join(cls.dir, "extensions"), os.path.join(cls.dir, "tmp"))

    def test_subclassed_threads_pools_dataclasses_and_printed_lines(self):
        for _ in range(2):  # the pool's threads are reused: the second search keeps its own task
            task = Task(None)
            partage_runner.search(task, "nova.py", NOVA2, "x", "music")
            self.assertEqual(["fil", "imprime", "pool"], sorted(l.split("|")[1] for l in task.lines))

    def test_a_category_the_plugin_does_not_list_is_not_asked(self):
        task = Task(None)
        partage_runner.search(task, "nova.py", NOVA2, "x", "all")
        self.assertEqual([], task.lines)
        self.assertEqual([], json.loads(partage_runner.check(Task(None), "nue.py", BARE))["categories"])

    def test_a_plugin_without_categories_gets_search_what_alone(self):
        task = Task(None)
        partage_runner.search(task, "nue.py", BARE, "mot", "movies")
        self.assertEqual(["mot"], [l.split("|")[1] for l in task.lines])

    def test_plugin_modules_have_private_names(self):
        partage_runner.check(Task(None), "nova.py", NOVA2)
        names = [n for n in sys.modules if n.startswith("_partage_extension_nova_")]
        self.assertEqual(1, len(names))
        self.assertNotIn("nova", sys.modules)

