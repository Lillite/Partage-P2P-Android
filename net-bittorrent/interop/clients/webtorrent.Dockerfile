# WebTorrent (moteur JavaScript) : dernière version de webtorrent-cli publiée sur npm.
FROM node:lts-slim
RUN npm install -g --no-audit --no-fund webtorrent-cli@latest && webtorrent --version
