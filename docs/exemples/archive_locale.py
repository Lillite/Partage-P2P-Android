"""Plugin compatible Nova. Importe ce fichier dans Recherche → Ajouter une source."""
import json
from urllib.parse import unquote, urlencode, quote
from helpers import retrieve_url
from novaprinter import prettyPrinter


class archive_locale:
    url = "https://archive.org"
    name = "Internet Archive en Python"
    supported_categories = {"all": "all"}

    def search(self, what, cat="all"):
        params = [("q", unquote(what)), ("output", "json"), ("rows", "50"), ("fl[]", "identifier"), ("fl[]", "title")]
        response = json.loads(retrieve_url(self.url + "/advancedsearch.php?" + urlencode(params), unescape_html_entities=False))
        for entry in response["response"]["docs"]:
            item = quote(entry["identifier"], safe="")
            prettyPrinter({"name": entry.get("title", item), "link": f"{self.url}/download/{item}/{item}_archive.torrent",
                           "size": -1, "seeds": -1, "leech": -1, "engine_url": self.url, "desc_link": ""})
