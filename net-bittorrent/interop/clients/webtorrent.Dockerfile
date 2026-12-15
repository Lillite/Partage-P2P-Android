# WebTorrent (moteur JavaScript) : dernière version de webtorrent-cli publiée sur npm.
# --ignore-scripts : une dépendance (ip-set 3.0.0) refuse de s'installer hors de pnpm (« npx
# only-allow pnpm ») ; les modules natifs sont ensuite recompilés explicitement (outils présents
# pour une version de Node trop récente pour leurs binaires précompilés).
FROM node:lts-slim
RUN apt-get update && apt-get install -y --no-install-recommends python3 make g++ git ca-certificates && rm -rf /var/lib/apt/lists/*
RUN npm install -g --ignore-scripts --no-audit --no-fund webtorrent-cli@latest \
 && cd "$(npm root -g)/webtorrent-cli" \
 && npm rebuild --foreground-scripts node-datachannel utp-native bufferutil utf-8-validate \
 && webtorrent --version
