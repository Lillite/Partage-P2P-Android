# Public dashboards

*Version française : [TABLEAUX.md](TABLEAUX.md).*

Three dashboards, updated by the CI and kept with their whole history, show what Partage P2P really does. The pages are online at <https://lillite.github.io/Partage-P2P-Android/>; the raw data (JSON, JSONL, CSV) is in the [`tableaux`](https://github.com/Lillite/Partage-P2P-Android/tree/tableaux) branch, readable even without the pages.

## Interoperability (every night)

Workflow: `.github/workflows/interop.yml`, around 00:41 UTC, on demand (choice of clients) and on every PR that touches these tests (nothing published).

| Network | Real client | What is tested |
|---|---|---|
| BitTorrent | qBittorrent (official image), Transmission, rTorrent, aria2, WebTorrent, BiglyBT | `ClientsExternesInteropTest`: they send / we receive; we send / they receive; magnet link both ways; MSE/PE encryption required; uTP only; hybrid v1+v2 and v2-only torrents; several files with folders, an empty file and accented names; measured throughput |
| eD2k | aMule | the existing tests `AmuleInteropTest`, `AmuleKadTest`, `AmuleQueueTest`, `AmuleSxTest` |
| eD2k | eMuleAI (latest version and reference version 1.6.0) | `EmuleAiInteropTest`: low ID, rendezvous, uTP, complete download |
| I2P | i2psnark | `I2psnarkInteropTest`: I2P DHT, signed messages |
| Vuze DHT | BiglyBT (Java core built from its sources) | `VuzeBiglyBtInteropTest`: ping, both routing tables, a peer value written by us and read by BiglyBT, then written by BiglyBT and read by us |

Everything happens on the CI machine: the clients run in Docker, they find each other through a small local tracker written for the test, and DHT, peer exchange and local discovery are off. A result therefore never depends on the outside network. Every received file is compared byte for byte.

Reading the cells: **Passed**; **Passed on retry** (the test failed then passed: a sign of instability, never hidden); **Failed** (message on hover and in plain text); **Not run** (client missing or not started, reason given); **Not applicable** (the client does not support that feature, for example encryption in WebTorrent). A client that cannot be prepared (image unavailable, build failure) appears as a failed « client preparation » cell, never as a silent gap. A strip shows the last 60 nights of each cell. If a cell that passed the night before fails, an issue is opened automatically. Published messages never contain real IP addresses or passkeys (they are masked).

Run again: Actions tab › Interopérabilité › Run workflow. Locally: `INTEROP_CLIENTS=tous ./gradlew :net-bittorrent:testDebugUnitTest --tests '*ClientsExternesInteropTest*'` after `net-bittorrent/interop/preparer-clients.sh /tmp/v.json` (Docker and the Linux native engine needed).

## Performance (every version)

Workflow: `.github/workflows/performances.yml`, on every merge into `main` (so every pre-release) and every Monday.

- Cold start (first frame and fully drawn, with and without the startup profile), smoothness (frame duration and overrun), memory (Java and total): Macrobenchmark on an Android 16 CI emulator.
- BitTorrent throughput between two engines (TCP with parallel and single-thread reads, uTP, piece checking): `PerformanceTest`.
- BitTorrent speed against fake swarms, the same every time (`BancVitesseTest`, program `net-bittorrent/bancs/essaim.c`): one fast but far seeder, 400 seeders, the same among 1,000 silent peers, slow and fast seeders together, lost packets, seeders on phones, uTP with losses, encrypted connection. Every measurement has its reference and margin in `config/vitesse.txt`: a drop confirmed by a second measurement fails the workflow. Locally: `BANCS_VITESSE=1 ./gradlew :net-bittorrent:testDebugUnitTest --tests '*BancVitesseTest*'` (Linux, `gcc` and the native engine needed, about 5 minutes).
- eMule speed against fake sources, the same every time (`BancVitesseEmuleTest`): one fast but far source, 20 unlimited sources, the same with small buffers, 40 equal sources, 50 slow and fast sources together, compressed blocks. Same references and same refusal of a drop. Locally: `for i in 1 4; do sudo ip addr add 10.77.0.$i/32 dev lo; done`, then `BANCS_VITESSE=1 ./gradlew :net-ed2k:testDebugUnitTest --tests '*BancVitesseEmuleTest*'` (Linux, about 4 minutes).
- On Mondays and by hand, qBittorrent and aMule go through the same benches (`ComparaisonQbittorrentTest`, `ComparaisonAmuleTest`, `BANCS_COMPARAISON=1`), and `ecarts-vitesse.py` writes the table of gaps in the workflow summary. Nothing is refused: where the app is behind, a line is added to the plan.
- Size of every published APK (read from the Releases, full history since the first one) and of the R8-optimised build.

These figures come from an emulator on a shared machine, not from a real phone: only trends matter. A measurement more than 25 % worse is reported (issue on the Monday run). Every chart has its table of values; the whole history can be downloaded as JSONL and CSV.

## Reproducible builds

Workflow: `.github/workflows/reproductibilite.yml`. See [REPRODUCTIBLE.en.md](REPRODUCTIBLE.en.md).

- After every release: the release is rebuilt from its commit, as anyone would do, and compared bit for bit with the published APKs (signature aside).
- Every week and on PRs that touch the build: double build under different conditions, compared file by file.

## Publishing

`publier-tableaux.yml` produces the pages (static HTML, no script or external resource, light and dark mode) and puts them on GitHub Pages. While Pages is not enabled in the repository (Settings › Pages › Source « GitHub Actions »), the workflow says so and the data stays in the `tableaux` branch.
