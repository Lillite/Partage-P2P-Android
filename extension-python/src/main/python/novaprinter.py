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

"""qBittorrent's result printer (nova3/novaprinter.py), same line format, written again for
Partage P2P (LD-39): the line goes to the app instead of the standard output."""

import re
import urllib.parse

import partage_runner

_DELIMITER = "|"
_UNESCAPED = ("link", "size", "seeds", "leech", "engine_url", "desc_link", "pub_date")
_SIZE = re.compile(r"^(?P<size>\d*\.?\d+) *(?P<unit>[a-z]+)?", re.IGNORECASE)


def prettyPrinter(dictionary):
    # A « | » in a value would shift the columns: refused, as in qBittorrent
    for key in _UNESCAPED:
        value = str(dictionary.get(key, ""))
        if _DELIMITER in value:
            raise ValueError(f'found unexpected delimiter character ({_DELIMITER}) in value. Key: "{key}". Value: "{value}".')
    line = _DELIMITER.join((
        str(dictionary["link"]),
        urllib.parse.quote(str(dictionary["name"])),
        str(anySizeToBytes(dictionary["size"])),
        str(dictionary["seeds"]),
        str(dictionary["leech"]),
        str(dictionary["engine_url"]),
        str(dictionary.get("desc_link", "")),
        str(dictionary.get("pub_date", -1)),
    ))
    partage_runner.check_cancelled()
    partage_runner.current_task().hit(line)


def anySizeToBytes(size_string):
    """« 1.5 GB » as bytes (binary units, as in qBittorrent); -1 when it is not a size."""
    if isinstance(size_string, bool):
        return int(size_string)
    if isinstance(size_string, int):
        return size_string
    if isinstance(size_string, float):
        return round(size_string)
    match = _SIZE.match(str(size_string).strip())
    if match is None:
        return -1
    size = float(match.group("size"))
    unit = match.group("unit")
    if unit is not None:
        size *= 2 ** {"T": 40, "G": 30, "M": 20, "K": 10}.get(unit[0].upper(), 0)
    return round(size)
