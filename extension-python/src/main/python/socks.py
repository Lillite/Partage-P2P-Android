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

"""Stands for SocksiPy, which qBittorrent ships for its proxy (LD-39): plugins that import it keep
working, and nothing changes, since the app chooses the route of every request."""

PROXY_TYPE_SOCKS4 = 1
PROXY_TYPE_SOCKS5 = 2
PROXY_TYPE_HTTP = 3


def setdefaultproxy(*args, **kwargs):
    pass


set_default_proxy = setdefaultproxy
