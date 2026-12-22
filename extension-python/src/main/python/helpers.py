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

"""The helpers qBittorrent gives its search plugins (nova3/helpers.py), same names and same
behaviour, written again for Partage P2P (LD-39). Requests go through urllib, which this extension
hands to the app (partage_runner): there is no proxy to set here, the app applies its own (VPN kill
switch, I2P router)."""

import datetime
import gzip
import html
import io
import logging
import os
import tempfile
import urllib.error
import urllib.request

_logger = logging.getLogger(__name__)


def _getBrowserUserAgent():
    """A current Firefox, as qBittorrent does, so that sites answer as to a browser."""
    base_date = datetime.date(2026, 10, 13)
    base_version = 158
    now = datetime.datetime.now(datetime.timezone.utc).date()
    version = base_version + ((now - base_date).days // 15)
    return f"Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:{version}.0) Gecko/20100101 Firefox/{version}.0"


_headers = {"User-Agent": _getBrowserUserAgent()}
# Older plugins read it under this name.
headers = _headers


def enable_socks_proxy(enable):
    """Kept for plugins that call it: the app chooses the route of every request."""


# Kept for older plugins, as in qBittorrent.
htmlentitydecode = html.unescape


def _gunzip(data):
    if data[:2] == b"\x1f\x8b":
        with io.BytesIO(data) as stream, gzip.GzipFile(fileobj=stream) as unzipped:
            return unzipped.read()
    return data


def retrieve_url(url, custom_headers={}, request_data=None, ssl_context=None, unescape_html_entities=True):
    """The page at url as text (empty when it cannot be read, as in qBittorrent)."""
    request = urllib.request.Request(url, request_data, {**_headers, **custom_headers})
    try:
        with urllib.request.build_opener().open(request) as response:
            content_type = response.getheader("Content-Type", "") or ""
            data = response.read()
    except urllib.error.URLError as error:
        _logger.warning(f"Retrieve URL error. Reason: '{error.reason}'. URL: '{url}'.")
        return ""
    data = _gunzip(data)
    charset = "utf-8"
    if "charset=" in content_type:
        charset = content_type.split("charset=", 1)[1].split(";", 1)[0].strip() or "utf-8"
    try:
        text = data.decode(charset, "replace")
    except LookupError:
        text = data.decode("utf-8", "replace")
    if unescape_html_entities:
        text = html.unescape(text)
    return text


def download_file(url, referer=None, ssl_context=None):
    """Downloads url into a temporary file; returns « path url », what download_torrent prints."""
    request = urllib.request.Request(url, headers=dict(_headers))
    if referer is not None:
        request.add_header("referer", referer)
    with urllib.request.build_opener().open(request) as response:
        data = response.read()
    data = _gunzip(data)
    handle, path = tempfile.mkstemp()
    with os.fdopen(handle, "wb") as file:
        file.write(data)
    return f"{path} {url}"
