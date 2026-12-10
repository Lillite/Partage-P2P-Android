# WebTorrent (moteur JavaScript) : dernière version de webtorrent-cli publiée sur npm.
# Outils de compilation présents : sur une version de Node trop récente pour les modules natifs
# précompilés (node-datachannel, utp-native…), npm les recompile au lieu d'échouer.
FROM node:lts-slim
RUN apt-get update && apt-get install -y --no-install-recommends python3 make g++ git ca-certificates && rm -rf /var/lib/apt/lists/*
RUN npm install -g --no-audit --no-fund --foreground-scripts webtorrent-cli@latest && webtorrent --version
