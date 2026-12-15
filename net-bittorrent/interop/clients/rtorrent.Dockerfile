# rTorrent (libtorrent de rakshasa) : paquet de Debian testing, la version la plus récente empaquetée.
FROM debian:testing-slim
RUN apt-get update && apt-get install -y --no-install-recommends rtorrent ca-certificates && rm -rf /var/lib/apt/lists/*
