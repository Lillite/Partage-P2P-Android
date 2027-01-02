# Projets utilisés, adaptés ou étudiés

*English: [reader's guide](PROJETS.en.md).*

Ce document recense **tous** les projets dont Partage P2P dépend ou s'inspire : le code intégré
au dépôt, les moteurs compilés, les bibliothèques, les outils de compilation et de vérification,
les vrais clients qui servent d'adversaires dans les tests, les sources de données et les
logiciels étudiés pour concevoir les fonctions. Pour chaque fonction, l'origine précise est dans
[ORIGINES.md](ORIGINES.md).

Règles :

- **Lien** : page du dépôt de code quand il existe, sinon le site officiel. Les liens sont
  vérifiés chaque semaine par un robot (`.github/workflows/origines.yml`, option `--liens`).
  Quand nous n'avons pas pu vérifier l'adresse officielle, la case le dit au lieu d'en inventer une.
- **Version** : celle que le dépôt utilise réellement (fichier qui la fixe entre parenthèses).
- **Licence** : celle du projet ; « à confirmer » quand elle n'a pas été relue dans les sources.
- **Rôle** :
  - *code intégré* : le code source est copié dans ce dépôt (dossier `third-party/`) ;
  - *compilé* : le code est téléchargé à la compilation, vérifié par empreinte, et lié à l'appli ;
  - *bibliothèque* : dépendance téléchargée par Gradle ;
  - *outil* : sert à compiler, tester ou vérifier, jamais livré dans l'APK ;
  - *adversaire de test* : vrai client lancé en CI pour vérifier l'interopérabilité ;
  - *données* : liste ou fichier téléchargé par l'appli ou par un robot ;
  - *étudié* : logiciel dont le comportement ou la documentation a servi de modèle ; aucun code copié,
    sauf mention contraire.
- La documentation publique ne nomme **aucun tracker privé** ni communauté discrète. L'appli sait
  utiliser les définitions publiques Cardigann de Prowlarr et Jackett, mais leur liste n'est pas
  reproduite ici. Le contrôle `.github/scripts/verifier-confidentialite.py` y veille.

La licence de Partage P2P est la GPL-3.0 (fichier `LICENSE`). Les composants sous licence
incompatible avec la GPL-3.0 ne sont jamais liés à l'appli (voir l'extension RAR plus bas).

## 1. Code intégré au dépôt

| Projet | Lien | Version | Licence | Rôle | Ce que nous en faisons |
|---|---|---|---|---|---|
| jed2k (Andrey Pavlov) | [github.com/a-pavlov/jed2k](https://github.com/a-pavlov/jed2k) | commit bc10ef8a7c966ccde1590a1077b32f01ac94122a (`third-party/jed2k/build.gradle.kts`) | Apache-2.0 (en-tête Apache suivi de clauses BSD-3 reprises d'une bibliothèque incluse ; voir `third-party/jed2k/LICENSE.txt`) | code intégré, modifié | Base du moteur eD2k et Kad (`net-ed2k`). Fortement étendu : obfuscation, AICH, crédits, file d'attente officielle, échange de sources, Kad 2 complet, NAT-T eMuleAI, extensions Partage P2P. |
| Racines Cast et jeux d'essai de Chromium (`components/cast_certificate`) | [github.com/chromium/chromium](https://github.com/chromium/chromium/tree/70.0.3530.0/components/cast_certificate) (miroir officiel) | étiquette 70.0.3530.0 | BSD-3-Clause (`core/src/test/resources/fr/lillite/partage/core/cast/chromium/LICENSE-chromium`) | données intégrées, inchangées | #287 : les deux racines publiques de Google Cast (Cast Root CA, Eureka Root CA, `core/src/main/resources/fr/lillite/partage/core/cast/`, empreintes SHA-256 vérifiées par `CastDeviceAuthTest`) qui ancrent la vérification des Chromecast, et les chaînes et signatures d'appareils réels de `components/test/data/cast_certificate` pour les tests. Règles de vérification reprises d'Open Screen (`cast/common/certificate/cast_cert_validator.cc`, délai de grâce des chaînes de longue durée compris) |
| libtorrent4j (Alden Torres) | [github.com/aldenml/libtorrent4j](https://github.com/aldenml/libtorrent4j) | commit da7d2403f06a0939bc2c51a88e67a6c4a85512ef (`native/versions.properties`) | MIT (`third-party/libtorrent4j/LICENSE.md`) | code intégré, régénéré | Liaisons Java de libtorrent, régénérées par SWIG pour notre libtorrent et nos correctifs (`third-party/libtorrent4j/swig`). |
| Décodeurs FFmpeg et AV1 de Media3 (androidx/media) | [github.com/androidx/media](https://github.com/androidx/media) | 1.11.2, commit c2ad13e8f34b72c4b4bf63bfa0af811e0f129e14 (`native/decodeurs/versions.properties`) | Apache-2.0 (`third-party/media3-decodeurs/LICENSE`) | code intégré, inchangé | Modules `decoder_ffmpeg` et `decoder_av1` (Java et enveloppes JNI), que Google ne publie pas en binaire : copiés tels quels dans `third-party/media3-decodeurs` et `native/decodeurs/`, compilés par `native/build-decodeurs.sh` (LG-18). |

## 2. Moteurs natifs compilés

Téléchargés et compilés par `native/build-native.sh` ; chaque archive est vérifiée par SHA-256
et chaque étiquette git par son commit (`native/versions.properties`).

| Projet | Lien | Version | Licence | Rôle | Ce que nous en faisons |
|---|---|---|---|---|---|
| libtorrent (libtorrent-rasterbar, Arvid Norberg) | [github.com/arvidn/libtorrent](https://github.com/arvidn/libtorrent) | 2.1.3, commit 87b77c039e98200e0e7625ddc5bdc55b44c7f2c1 | BSD-3-Clause | compilé, corrigé | Moteur BitTorrent. Sept correctifs maison dans `native/patches/libtorrent/` (tampon UDP minimal, drapeau WebRTC des pairs, `retry in` du BEP 31, sous-sessions de datagrammes et DHT I2P, pas de perçage de NAT pour les torrents privés, retrait d'un tracker, échange de trackers BEP 28), décrits dans `native/README.md`. |
| libdatachannel (Paul-Louis Ageneau) | [github.com/paullouisageneau/libdatachannel](https://github.com/paullouisageneau/libdatachannel) | sous-module de libtorrent 2.1.3 | MPL-2.0 | compilé | WebRTC pour les pairs WebTorrent. |
| try_signal (Arvid Norberg) | [github.com/arvidn/try_signal](https://github.com/arvidn/try_signal) | sous-module de libtorrent 2.1.3 | BSD-3-Clause ([LICENSE](https://github.com/arvidn/try_signal/blob/master/LICENSE)) | compilé | Gestion des signaux d'accès disque de libtorrent. |
| Boost | [github.com/boostorg/boost](https://github.com/boostorg/boost) | 1.93.0, SHA-256 dans `native/versions.properties` | BSL-1.0 | compilé | Asio, Multiprecision et autres en-têtes requis par libtorrent et i2pd. |
| OpenSSL | [github.com/openssl/openssl](https://github.com/openssl/openssl) | 4.1.1, SHA-256 dans `native/versions.properties` | Apache-2.0 | compilé | TLS des trackers et des seeds HTTPS, chiffrement d'i2pd. |
| i2pd (PurpleI2P) | [github.com/PurpleI2P/i2pd](https://github.com/PurpleI2P/i2pd) | 3.0.0.1, commit 56958857c9f00b1de2cbbe55dd3a853310e608be | BSD-3-Clause | compilé, corrigé ; aussi adversaire de test (image Docker) | Routeur I2P embarqué (SAM). Correctif `native/patches/i2pd/0001-sam-subsession-datagram-version.patch`. |
| ipv8-rust-tunnels (Tribler) | [github.com/Tribler/ipv8-rust-tunnels](https://github.com/Tribler/ipv8-rust-tunnels) | 0.1.84, commit 58fb4f410f7403d659ad72b7f55e40833bfed241 (`native/versions.properties`) | GPL-3.0 | compilé, corrigé (`native/patches/ipv8-rust-tunnels/`, [CORRECTIFS](CORRECTIFS.md)) par `native/build-tunnels.sh` | Moteur des tunnels anonymes de Tribler (LH-13 à LH-18) : circuits, chiffrement en couches, services cachés, DHT anonyme, serveurs SOCKS5 ; façade JNI `native/tunnels` (`libpartagetunnels.so`), sans Python ([PP-11](specs/PP-11-tunnels-tribler.md)). |
| Caisses Rust de la façade des tunnels | [jni](https://github.com/jni-rs/jni-rs), [arc-swap](https://github.com/vorner/arc-swap), [flume](https://github.com/zesterer/flume), [tokio](https://github.com/tokio-rs/tokio), [tracing et tracing-subscriber](https://github.com/tokio-rs/tracing) | 0.22.5, 1.9.5, 0.12.0, 1.55.1, 0.1.45 et 0.3.24 ; ces caisses et celles du moteur (131 en tout) figées par `native/tunnels/Cargo.lock` ; nouvelles versions de ces caisses et de celles de `native/bencode` signalées chaque jour par la veille du moteur natif (`.github/scripts/veille_caisses.py`) | MIT ou Apache-2.0 (jni, arc-swap, flume) ; MIT (tokio, tracing, tracing-subscriber) | compilé | Pont JNI vers Kotlin, réglages du moteur échangés sans verrou, files du moteur, exécution asynchrone, journal (niveau `warn`). |
| bencode (Arjan Topolovec), version à nous | [github.com/arjantop/rust-bencode](https://github.com/arjantop/rust-bencode) | 0.1.16 de crates.io, sans rustc-serialize (`native/bencode`, branché par `[patch.crates-io]` de `native/tunnels/Cargo.toml`) | MIT ou Apache-2.0 | code intégré, corrigé ([CORRECTIFS](CORRECTIFS.md)) | Messages de la DHT du moteur des tunnels. Paquet amont abandonné : sa dépendance rustc-serialize (abandonnée, RUSTSEC-2022-0004) est retirée, son lecteur limite l'imbrication et contrôle longueurs et nombres : un paquet du réseau ne peut plus le faire planter (#390 à #392). |
| SWIG | [github.com/swig/swig](https://github.com/swig/swig) | 4.5.1 | GPL-3.0 pour l'outil (le code généré n'est pas couvert) | outil | Génère les liaisons Java de libtorrent4j. |
| FFmpeg | [github.com/FFmpeg/FFmpeg](https://github.com/FFmpeg/FFmpeg) | 9.1, commit 74e4393595cf2b5857f0da925c4e0dd74ea306e5 (`native/decodeurs/versions.properties`) | LGPL-2.1-or-later (aucune partie GPL ni « nonfree » : `--disable-everything`, sans `--enable-gpl`) | compilé | Décodeurs logiciels du lecteur intégré, après ceux du téléphone (LG-18) : AAC, MP3, AC-3, E-AC-3, TrueHD/MLP, DTS, Vorbis, Opus, AMR, FLAC, ALAC, PCM µ-law et A-law (son seulement : le décodeur vidéo FFmpeg de Media3 1.11 n'accepte encore aucun format). Seuls libavcodec, libavutil et libswresample, liés en statique dans `libffmpegJNI.so` ; les sources, la version exacte et le script de compilation sont dans le dépôt, donc chacun peut reconstruire la bibliothèque ; texte de la licence dans `native/decodeurs/COPYING.LGPLv2.1`, aussi dans l'appli (LGPL). |
| dav1d (VideoLAN) | [code.videolan.org/videolan/dav1d](https://code.videolan.org/videolan/dav1d) | 1.6.0, commit fea5342874fecce9020b0580073962b1e4999b15 | BSD-2-Clause | compilé | Décodeur AV1 logiciel (LG-18), avec ses routines NEON et SSE/AVX2, dans `libdav1dJNI.so`. |
| cpu_features (Google) | [github.com/google/cpu_features](https://github.com/google/cpu_features) | 0.11.0, commit 81d13c49649f0714dd41fb56bb246398b6584085 | Apache-2.0 | compilé | Nombre de cœurs vus par dav1d pour ses fils de décodage (enveloppe JNI de Media3). |
| Android NDK | [developer.android.com/ndk](https://developer.android.com/ndk) | r30, SHA-256 dans `native/versions.properties` | Apache-2.0 et licences des composants | outil | Compilateurs C++ pour les quatre architectures Android. |

## 3. Extension RAR (APK séparé)

| Projet | Lien | Version | Licence | Rôle | Ce que nous en faisons |
|---|---|---|---|---|---|
| UnRAR (RARLAB) | [rarlab.com/rar_add.htm](https://www.rarlab.com/rar_add.htm) | 7.3.3, SHA-256 recoupée (Termux, MSYS2) (`extension-rar/src/main/cpp/unrar-source.cmake`) | licence UnRAR (non libre, incompatible GPL) | compilé dans l'extension seulement | Ouverture des RAR chiffrés. L'extension est un APK à part sous Apache-2.0 pour notre code, jamais liée au code GPL de l'appli ; la source d'UnRAR n'est pas copiée dans le dépôt. |

### Extension Python (APK séparé, LD-39)

| Projet | Lien | Version | Licence | Rôle | Ce que nous en faisons |
|---|---|---|---|---|---|
| Chaquopy | [github.com/chaquo/chaquopy](https://github.com/chaquo/chaquopy) | 17.2.0 (`gradle/libs.versions.toml`) | MIT | greffon Gradle `com.chaquo.python` et environnement d'exécution, dans l'extension seulement | Fait tourner Python dans l'extension et relie Python et Kotlin (`PythonService`, `PluginTask`). Utilisé : version de Python choisie, ABI 64 bits, notre code Python gardé en `.py` (`pyc { src = false }` : aucun Python de compilation nécessaire sur la machine), bibliothèque standard précompilée fournie par Chaquopy, aucune dépendance pip. |
| CPython | [github.com/python/cpython](https://github.com/python/cpython) | 3.15 (runtime Chaquopy `3.15.0-0`, Maven Central) | PSF-2.0 | interpréteur et bibliothèque standard, dans l'extension seulement | Exécute les extensions de recherche de qBittorrent (`extension-python/src/main/python`). |
| qBittorrent (nova3) | [github.com/qbittorrent/qBittorrent](https://github.com/qbittorrent/qBittorrent) | interface `nova3` actuelle | GPL-2.0 ou ultérieure | étudié, rien de copié | `novaprinter.py`, `helpers.py` et `socks.py` reprennent les noms et le comportement de ceux de qBittorrent, écrits de zéro, pour que les extensions s'y chargent comme dans qBittorrent. |

## 4. Bibliothèques (Gradle)

Versions fixées dans `gradle/libs.versions.toml`.

| Bibliothèque | Coordonnées | Lien | Version | Licence | Utilisée par |
|---|---|---|---|---|---|
| Bibliothèque standard Kotlin | org.jetbrains.kotlin:kotlin-stdlib (ajoutée par le compilateur Kotlin) | [github.com/JetBrains/kotlin](https://github.com/JetBrains/kotlin) | 2.5.0 | Apache-2.0 | tous les modules, présente dans l'appli |
| Kotlin coroutines | org.jetbrains.kotlinx:kotlinx-coroutines-core, kotlinx-coroutines-android, kotlinx-coroutines-test, kotlinx-coroutines-guava | [github.com/Kotlin/kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines) | 1.11.0 | Apache-2.0 | tous les modules ; `-test` pour les tests ; `-guava` pour attendre l'inspecteur Media3 (LG-8, LG-9) |
| Kotlin serialization | org.jetbrains.kotlinx:kotlinx-serialization-json | [github.com/Kotlin/kotlinx.serialization](https://github.com/Kotlin/kotlinx.serialization) | 1.13.0 | Apache-2.0 | core, search, net-tribler, app |
| Bouncy Castle (fournisseur) | org.bouncycastle:bcprov-jdk18on | [github.com/bcgit/bc-java](https://github.com/bcgit/bc-java) | 1.87 | MIT (licence Bouncy Castle) | core : AES-GCM par morceaux des sauvegardes (PN-15) ; net-bittorrent : chiffrement AES-CBC et clés ECDSA du chat compatible BiglyBT (LF-18) ; net-tribler : signatures Ed25519 et clés X25519 des identités IPv8 (API légère, sur toutes les versions d'Android) |
| Jetpack Compose (BOM) | androidx.compose:compose-bom, androidx.compose.ui:ui, ui-tooling-preview, androidx.compose.material3:material3, androidx.compose.material:material-icons-extended | [github.com/androidx/androidx](https://github.com/androidx/androidx) | BOM 2026.12.00 | Apache-2.0 | interface de l'appli |
| AndroidX Activity | androidx.activity:activity-compose | [github.com/androidx/androidx](https://github.com/androidx/androidx) | 1.13.0 | Apache-2.0 | app |
| AndroidX WindowManager | androidx.window:window | [github.com/androidx/androidx](https://github.com/androidx/androidx) | 1.5.1 | Apache-2.0 | app (GE-3 : charnière des pliables). Inventaire 1.5.1 : `FoldingFeature` (position, orientation, posture livre ou table, `isSeparating`, occultation), `WindowMetricsCalculator`, classes de taille, activités côte à côte (embedding), écran arrière (`WindowAreaController`). Exploité : `FoldingFeature`, pour la liste et le détail de part et d'autre de la charnière. Non repris : les classes de taille (déjà mesurées par `WidthClass` sur la fenêtre), l'embedding (l'appli n'a qu'une activité Compose) et l'écran arrière (sans usage pour un client P2P). |
| AndroidX WindowManager (tests) | androidx.window:window-testing | [github.com/androidx/androidx](https://github.com/androidx/androidx) | 1.5.1 | Apache-2.0 | tests Android seulement, jamais dans l'APK (lot L9 : charnière simulée sur l'émulateur de la CI). Inventaire 1.5.1 : `WindowLayoutInfoPublisherRule` (publie une disposition choisie à la place de celle de l'appareil), `TestWindowLayoutInfo`, fabrique `FoldingFeature` (position, taille, posture, orientation), `WindowMetricsCalculatorRule` et `StubWindowMetricsCalculatorRule` (taille de fenêtre simulée), fausses activités côte à côte. Exploité : la règle de publication, `TestWindowLayoutInfo` et `FoldingFeature`. Non repris : la taille de fenêtre simulée (le test du tiroir dessine la vraie racine de l'appli à une densité plus faible, ce qui donne la même largeur sans rien changer au téléphone) et l'embedding (une seule activité). |
| AndroidX Lifecycle | androidx.lifecycle:lifecycle-runtime-compose, lifecycle-viewmodel-compose, lifecycle-service | [github.com/androidx/androidx](https://github.com/androidx/androidx) | 2.11.1 | Apache-2.0 | app (service de fond) |
| AndroidX Navigation | androidx.navigation:navigation-compose | [github.com/androidx/androidx](https://github.com/androidx/androidx) | 2.10.2 | Apache-2.0 | déclarée dans le catalogue de versions seulement, non utilisée aujourd'hui (absente de l'appli) |
| AndroidX Media3 | androidx.media3:media3-exoplayer, media3-ui, media3-session, media3-inspector, media3-inspector-frame | [github.com/androidx/media](https://github.com/androidx/media) | 1.11.2 | Apache-2.0 | app : lecteur intégré (LG-1 à LG-11) : lecture MKV, MP4, WebM, TS et audio, sous-titres et leurs styles, session média (notification, casque, écran verrouillé), infos des pistes et chapitres, planche de captures. Inventaire des modules et de leurs fonctions : [cahier LG](https://claude.ai/artifact/D49GPCmvg9E9Qmtpk7e1f3) ; HLS, DASH, RTSP et le transformateur ne sont pas inclus (LG-23) |
| Media3 decoder | androidx.media3:media3-decoder | [github.com/androidx/media](https://github.com/androidx/media) | 1.11.2 | Apache-2.0 | third-party/media3-decodeurs : socle des décodeurs logiciels FFmpeg et dav1d (LG-18) |
| Media3 effect | androidx.media3:media3-effect | [github.com/androidx/media](https://github.com/androidx/media) | 1.11.2 | Apache-2.0 | app : nommée pour rester sur notre version de Media3 (ass-media la demande en 1.11.1) |
| ass-media (peerless2012/libass-android) | io.github.peerless2012:ass-media | [github.com/peerless2012/libass-android](https://github.com/peerless2012/libass-android) | 0.6.0-rc01 (version candidate, la plus récente ; à passer à la 0.6.0 finale dès sa sortie) | MIT | app : sous-titres ASS et SSA complets par libass (LG-17), dessinés en surimpression OpenGL ; apporte ass-kt (même version) avec `libasskt.so`, qui contient libass 0.17.5 (ISC) et ses dépendances compilées par [libass-cmake](https://github.com/peerless2012/libass-cmake) (commit bb90da1a1b13ed455d13a3d9d72c7ea9c177b34d) : FreeType (FTL), HarfBuzz (MIT), FriBidi (LGPL-2.1, sources publiques et reconstructibles), fontconfig (HPND), Expat (MIT), libunibreak (zlib) |
| Checker Framework qualifiers | org.checkerframework:checker-qual | [github.com/typetools/checker-framework](https://github.com/typetools/checker-framework) | 4.5.0 | MIT | third-party/media3-decodeurs, à la compilation seulement (annotations du code de Media3) |
| AndroidX Annotation | androidx.annotation:annotation | [developer.android.com/jetpack/androidx/releases/annotation](https://developer.android.com/jetpack/androidx/releases/annotation) | 1.9.1 | Apache 2.0 | third-party/media3-decodeurs (@Nullable, @GuardedBy du code de Media3, comme dans sa propre compilation) |
| AndroidX WebKit | androidx.webkit:webkit | [github.com/androidx/androidx](https://github.com/androidx/androidx) | 1.18.0 | Apache-2.0 | app (AF-31 : pages web sombres). Inventaire 1.18.0 : assombrissement des pages (utilisé) ; scripts au début du document, messages entre page et appli, WebAuthn, PaymentRequest, profils séparés, préchargement, démarrage asynchrone, Safe Browsing, identité du navigateur, effacement des données d'un site, cookies partitionnés, proxy (ProxyController, utilisé par DG-72 pour un site bloqué par le réseau) : les autres non utilisés aujourd'hui, à revoir pour le futur navigateur intégré (profils, effacement des données) |
| AndroidX Biometric | androidx.biometric:biometric | [github.com/androidx/androidx](https://github.com/androidx/androidx) | 1.4.0 | Apache-2.0 | app (verrou par empreinte, visage ou code, CF-78) |
| AndroidX Core | androidx.core:core-ktx | [github.com/androidx/androidx](https://github.com/androidx/androidx) | 1.20.0 | Apache-2.0 | app |
| AndroidX DataStore | androidx.datastore:datastore-preferences | [github.com/androidx/androidx](https://github.com/androidx/androidx) | 1.3.0 | Apache-2.0 | déclarée dans le catalogue de versions seulement, non utilisée aujourd'hui (absente de l'appli) |
| OkHttp | com.squareup.okhttp3:okhttp, okhttp-brotli, mockwebserver3 | [github.com/square/okhttp](https://github.com/square/okhttp) | 5.5.1 | Apache-2.0 | search, core (HTTP) ; okhttp-brotli : réponses Brotli (PF-F4), avec le décodeur Brotli de Google org.brotli:dec 0.1.2 (MIT) ; mockwebserver3 pour les tests |
| jsoup | org.jsoup:jsoup | [github.com/jhy/jsoup](https://github.com/jhy/jsoup) | 1.24.1 | MIT | search (pages HTML, sélecteurs Cardigann) |
| Apache Commons Compress | org.apache.commons:commons-compress | [github.com/apache/commons-compress](https://github.com/apache/commons-compress) | 1.28.0 | Apache-2.0 | core/files (extraction : zip, 7z, tar…) |
| XZ for Java | org.tukaani:xz | [github.com/tukaani-project/xz-java](https://github.com/tukaani-project/xz-java) | 1.12 | 0BSD | core/files (xz, 7z LZMA) |
| zstd-jni | com.github.luben:zstd-jni | [github.com/luben/zstd-jni](https://github.com/luben/zstd-jni) | 1.6.0-3 | BSD-2-Clause (libzstd : BSD-3-Clause ou GPL-2.0, au choix) | core/index (listes en zstd, RS-98, par ZstdInputStream : trames enchaînées, fichier coupé signalé) ; l'appli prend l'archive Android (bibliothèques arm64-v8a 495 Ko, armeabi-v7a 377 Ko, x86_64 565 Ko, non compressées), core ne fait que compiler contre elle. Choisie face à aircompressor, dont la seule version maintenue (v3) exige Java 22 et l'API de mémoire étrangère, absentes d'Android. Décodage mesuré sur la JVM : environ 1,5 Go/s. Non utilisés pour l'instant : compression, dictionnaires, fenêtre longue (setLongMax), utiles plus tard pour l'export d'index |
| AndroidX SQLite (bundled) | androidx.sqlite:sqlite-bundled | [github.com/androidx/androidx](https://github.com/androidx/androidx) | 2.7.1 | Apache-2.0 (SQLite : domaine public) | core/index (index local des torrents : FTS5, trigrammes, RS-64) |
| SnakeYAML | org.yaml:snakeyaml | [bitbucket.org/snakeyaml/snakeyaml](https://bitbucket.org/snakeyaml/snakeyaml) | 2.7 | Apache-2.0 | search (définitions Cardigann en YAML) |
| Gson | com.google.code.gson:gson | [github.com/google/gson](https://github.com/google/gson) | 2.15.0 | Apache-2.0 | jed2k, libtorrent4j |
| SLF4J | org.slf4j:slf4j-api, slf4j-nop | [github.com/qos-ch/slf4j](https://github.com/qos-ch/slf4j) | 2.0.20 | MIT | jed2k (journal), nop dans l'appli |
| MaterialKolor material-color-utilities | com.materialkolor:material-color-utilities | [github.com/jordond/MaterialKolor](https://github.com/jordond/MaterialKolor) | 6.1.0 | MIT (portage) et Apache-2.0 (code d'origine de Google) | Réglages › Apparence (cahier AF) : couleur d'accent, styles de palette, contraste, noir AMOLED, couleur tirée d'une image (portage Kotlin de material-color-utilities de Google) |
| ZXing | com.google.zxing:core | [github.com/zxing/zxing](https://github.com/zxing/zxing) | 3.5.4 | Apache-2.0 | QR codes (ajout d'amis, liens) |
| I2P (Java) | net.i2p:i2p | [github.com/i2p/i2p.i2p](https://github.com/i2p/i2p.i2p) | 2.14.1 | licences multiples (domaine public, BSD, GPL ; voir `LICENSE.txt` du dépôt) | tests seulement : interopérabilité de la DHT I2P avec i2psnark |
| JUnit 4 | junit:junit | [github.com/junit-team/junit4](https://github.com/junit-team/junit4) | 4.13.2 | EPL-1.0 | tests |
| JUnit 6 (Jupiter, Platform) | org.junit:junit-bom, org.junit.jupiter:junit-jupiter, org.junit.platform:junit-platform-launcher | [github.com/junit-team/junit-framework](https://github.com/junit-team/junit-framework) | 6.1.3 | EPL-2.0 | tests de fuzzing |
| Jazzer | com.code-intelligence:jazzer-junit | [github.com/CodeIntelligenceTesting/jazzer](https://github.com/CodeIntelligenceTesting/jazzer) | 0.30.0 | Apache-2.0 | module `fuzz` (analyseurs de protocoles) |
| AndroidX ProfileInstaller | androidx.profileinstaller:profileinstaller | [github.com/androidx/androidx](https://github.com/androidx/androidx) | 1.4.1 | Apache-2.0 | app (installe le profil de référence au premier lancement) |
| AndroidX Benchmark (Macrobenchmark) | androidx.benchmark:benchmark-macro-junit4 | [github.com/androidx/androidx](https://github.com/androidx/androidx) | 1.5.0 | Apache-2.0 | module `baselineprofile` : mesures de démarrage et de fluidité, génération du profil |
| AndroidX Test (runner, rules, ext.junit, orchestrator, services) | androidx.test:runner, androidx.test:rules, androidx.test.ext:junit, androidx.test:orchestrator, androidx.test.services:test-services, androidx.test.services:storage | [github.com/android/android-test](https://github.com/android/android-test) | 1.7.0 (runner, rules), 1.3.0 (ext.junit), 1.6.1 (orchestrator), 1.6.0 (services) | Apache-2.0 | tests sur émulateur (`app/src/androidTest`), appli neuve pour chaque test, captures d'écran rapatriées (TestStorage, AF-30) |
| UI Automator | androidx.test.uiautomator:uiautomator | [github.com/androidx/androidx](https://github.com/androidx/androidx) | 2.4.1 | Apache-2.0 | parcours du profil de référence et des mesures |
| Compose UI Test | androidx.compose.ui:ui-test-junit4 | [github.com/androidx/androidx](https://github.com/androidx/androidx) | version du BOM Compose | Apache-2.0 | tests d'interface sur émulateur |
| Compose UI Test Accessibility | androidx.compose.ui:ui-test-junit4-accessibility | [github.com/androidx/androidx](https://github.com/androidx/androidx) | version du BOM Compose | Apache-2.0 | contrôles d'accessibilité (Accessibility Test Framework) des tests sur émulateur (AC-5) |
| Règles ktlint pour Detekt | dev.detekt:detekt-rules-ktlint-wrapper | [github.com/detekt/detekt](https://github.com/detekt/detekt) | 2.0.0-alpha.8 | Apache-2.0 | mise en forme du code vérifiée par Detekt (outil, jamais dans l'APK) |

### Versions minimales forcées

Dépendances indirectes (outils Gradle, greffons) relevées par Dependabot ou par l'audit : leur
version minimale est imposée dans les fichiers `.gradle.kts`, jamais abaissée. Ce tableau est
comparé au `build.gradle.kts` racine par `verifier-versions-forcees.py` (robot des origines).

| Bibliothèque | Coordonnées | Lien | Version minimale | Licence |
|---|---|---|---|---|
| Bouncy Castle | org.bouncycastle:bcprov-jdk18on, bcpkix-jdk18on, bcutil-jdk18on | [github.com/bcgit/bc-java](https://github.com/bcgit/bc-java) | 1.87 | MIT (licence Bouncy Castle) |
| Guava | com.google.guava:guava | [github.com/google/guava](https://github.com/google/guava) | 33.8.0-jre | Apache-2.0 |
| jose4j | org.bitbucket.b_c:jose4j | [bitbucket.org/b_c/jose4j](https://bitbucket.org/b_c/jose4j) | 0.9.7 | Apache-2.0 |
| JDOM | org.jdom:jdom2 | [github.com/hunterhacker/jdom](https://github.com/hunterhacker/jdom) | 2.0.6.1 | licence JDOM (type Apache) |
| Apache Commons Lang | org.apache.commons:commons-lang3 | [github.com/apache/commons-lang](https://github.com/apache/commons-lang) | 3.22.0 | Apache-2.0 |
| Apache HttpClient | org.apache.httpcomponents:httpclient | [github.com/apache/httpcomponents-client](https://github.com/apache/httpcomponents-client) | 4.5.14 | Apache-2.0 |
| Apache FreeMarker | org.freemarker:freemarker | [github.com/apache/freemarker](https://github.com/apache/freemarker) | 2.3.35 | Apache-2.0 |
| Wire | com.squareup.wire:wire-runtime, wire-runtime-jvm | [github.com/square/wire](https://github.com/square/wire) | 7.2.2 | Apache-2.0 |
| JSON-java | org.json:json | [github.com/stleary/JSON-java](https://github.com/stleary/JSON-java) | 20261213 | domaine public |
| OpenTelemetry Java | io.opentelemetry:opentelemetry-api, opentelemetry-context | [github.com/open-telemetry/opentelemetry-java](https://github.com/open-telemetry/opentelemetry-java) | 1.67.0 | Apache-2.0 |

LZ4 Java (`org.lz4:lz4-java`, tirée par Detekt) n'est plus maintenue et n'a pas de correctif : elle
est remplacée partout par sa suite officielle `at.yawk.lz4:lz4-java` 1.17.1
([github.com/yawkat/lz4-java](https://github.com/yawkat/lz4-java), Apache-2.0), mêmes paquets.
Aucune de ces bibliothèques n'entre dans l'APK.

## 5. Outils de compilation

| Outil | Identifiant | Lien | Version | Licence | Rôle |
|---|---|---|---|---|---|
| Gradle | wrapper | [github.com/gradle/gradle](https://github.com/gradle/gradle) | 9.9.4 (`gradle/wrapper/gradle-wrapper.properties`) | Apache-2.0 | compilation |
| Android Gradle Plugin | com.android.application, com.android.library | [developer.android.com/build](https://developer.android.com/build) | 9.5.3 | Apache-2.0 | compilation Android |
| Kotlin | org.jetbrains.kotlin.jvm, org.jetbrains.kotlin.plugin.compose, org.jetbrains.kotlin.plugin.serialization | [github.com/JetBrains/kotlin](https://github.com/JetBrains/kotlin) | 2.5.0 | Apache-2.0 | compilateur et greffons |
| Rust (rustup, rustc, cargo) | rust-toolchain.toml | [github.com/rust-lang/rust](https://github.com/rust-lang/rust) ; [github.com/rust-lang/rustup](https://github.com/rust-lang/rustup) | 1.101.0 (`native/tunnels/rust-toolchain.toml`), rustup-init 1.29.4 vérifié par sha256 dans l'environnement figé | MIT ou Apache-2.0 | compilation du moteur des tunnels pour Android (arm64, arm, x86_64, avec l'éditeur de liens du NDK) et pour les tests JVM (Linux x86_64) |
| Wrangler (Cloudflare) | npx wrangler | [github.com/cloudflare/workers-sdk](https://github.com/cloudflare/workers-sdk) | 4.172.1 (`.github/workflows/relais.yml`) | MIT ou Apache-2.0 | déploiement du relais de rapports de bug (`relais/`) |
| Android Gradle Plugin (module de test) | com.android.test | [developer.android.com/build](https://developer.android.com/build) | 9.5.3 | Apache-2.0 | module `baselineprofile` (mesures sur émulateur) |
| Baseline Profile Gradle Plugin | androidx.baselineprofile | [github.com/androidx/androidx](https://github.com/androidx/androidx) | 1.5.0 | Apache-2.0 | génère le profil de référence (démarrage plus rapide) |
| Detekt | dev.detekt | [github.com/detekt/detekt](https://github.com/detekt/detekt) | 2.0.0-alpha.8 | Apache-2.0 | analyse statique du Kotlin (`config/detekt/`, référence `baseline.xml`) ; `detekt-cli` (même version, Maven Central, empreinte vérifiée) pour le correctif de forme proposé sur les PR (`.github/workflows/forme.yml`) |
| Kover | org.jetbrains.kotlinx.kover | [github.com/Kotlin/kotlinx-kover](https://github.com/Kotlin/kotlinx-kover) | 0.9.11 | Apache-2.0 | couverture des tests (`-Pcouverture`, `.github/workflows/qualite.yml`) |
| Test Retry Gradle Plugin | org.gradle.test-retry | [github.com/gradle/test-retry-gradle-plugin](https://github.com/gradle/test-retry-gradle-plugin) | 1.6.6 | Apache-2.0 | relance d'un test d'interopérabilité tombé pour une raison de temps ; un test qui échoue à chaque essai fait toujours échouer |
| Chaquopy (greffon Gradle) | com.chaquo.python | [github.com/chaquo/chaquopy](https://github.com/chaquo/chaquopy) | 17.2.0 | MIT | compilation de l'extension Python (`extension-python`) |
| CycloneDX Gradle Plugin | org.cyclonedx.bom | [github.com/CycloneDX/cyclonedx-gradle-plugin](https://github.com/CycloneDX/cyclonedx-gradle-plugin) | 3.6.1 (`.github/workflows/build.yml`) | Apache-2.0 | nomenclature logicielle (SBOM) des versions publiées |

## 6. Adversaires de test (vrais clients en CI)

| Client | Lien | Version | Licence | Ce qui est vérifié |
|---|---|---|---|---|
| aMule (amuled, amulecmd) | [github.com/amule-project/amule](https://github.com/amule-project/amule) | 2.3.3 (paquets Ubuntu `amule-daemon`, `amule-utils`, `.github/workflows/build.yml`) | GPL-2.0 | eD2k et Kad dans les deux sens : téléchargement, envoi, obfuscation, file d'attente, échange de sources, import de .part, réparation AICH, rappel des ID basses |
| eMuleAI | [image Docker emuleai/emuleai](https://hub.docker.com/r/emuleai/emuleai) | 1.6.0 (`.github/workflows/interop-emuleai.yml`), lancé sous Wine | GPL-2.0 (dérivé d'eMule) | traversée NAT eMuleAI (ID basse vers ID basse), uTP, Kad |
| i2psnark (projet I2P) | [github.com/i2p/i2p.i2p](https://github.com/i2p/i2p.i2p) | même version qu'I2P Java (2.14.1, `net-bittorrent/interop/i2psnark.sh`) | GPL-2.0 | DHT I2P de nos correctifs libtorrent contre le code d'i2psnark |
| BiglyBT, cœur Java (DHT Vuze) | [github.com/BiglySoftware/BiglyBT](https://github.com/BiglySoftware/BiglyBT) | 4.2.0.0 (`biglybt` dans `libs.versions.toml`), compilé depuis les sources par `net-bittorrent/interop/biglybt-dht.sh`, piloté par `interop/biglybt-dht/BbtNode.java` | GPL-2.0 ou ultérieure | notre DHT Vuze (LD-40) contre un vrai nœud DHT de BiglyBT, dans les deux sens ; jamais dans l'APK |
| BiglyBT, extension I2P (azneti2phelper : DHT I2P et chat anonyme) | [github.com/BiglySoftware/biglybt-plugin-azneti2phelper](https://github.com/BiglySoftware/biglybt-plugin-azneti2phelper) | commit 32374a1a (`azneti2phelper` dans `libs.versions.toml`), compilé depuis les sources par `net-bittorrent/interop/biglybt-dht.sh` avec cinq remplaçants de son routeur (`interop/biglybt-i2p/stubs`), sur I2P Java 2.14.1 (i2p, router, streaming, mstreaming), piloté par `interop/biglybt-i2p/BbtI2pChat.java` | GPL-2.0 ou ultérieure | notre chat anonyme (LF-19) contre sa vraie DHT I2P (DHTI2P et sa DHT AZ) et le vrai azmsgsync, dans les deux sens, par notre propre client SAM ; seule la livraison du routeur I2P est simulée ; jamais dans l'APK |
| qbittorrent-api (client Python de l'API web de qBittorrent) | [github.com/rmartin16/qbittorrent-api](https://github.com/rmartin16/qbittorrent-api) | 2026.11.0 (`qbittorrentApi` dans `libs.versions.toml`), installé dans un environnement Python à part par `net-bittorrent/interop/qbittorrent-api.sh`, piloté par `interop/qbittorrent-api/client.py` | MIT | notre API compatible qBittorrent (LE-14 à LE-26) pilotée par le client Python de référence de cette API, celui des scripts et outils d'automatisation ; jamais dans l'APK |
| Tribler (communauté Content Discovery) | [github.com/Tribler/tribler](https://github.com/Tribler/tribler) | 8.4.3 puis main, commit 2e24bdf6 du 15 déc. 2026 (`tribler`, `triblerCommit` dans `libs.versions.toml`), sources récupérées par `net-tribler/interop/tribler.sh`, lancée par `interop/tribler-pair.py` | GPL-3.0 | notre recherche Tribler (LH-1 à LH-6) contre le vrai code de Tribler : découverte, recherche dans les deux sens, signatures, LZ4, santé ; jamais dans l'APK |
| py-ipv8 (et pony, lz4 pour Python) | [github.com/Tribler/py-ipv8](https://github.com/Tribler/py-ipv8) ; [github.com/ponyorm/pony](https://github.com/ponyorm/pony) ; [github.com/python-lz4/python-lz4](https://github.com/python-lz4/python-lz4) | 3.2.1 ; 0.7.20 ; 4.4.5 (`net-tribler/interop/requirements.txt`) | LGPL-3.0 ; Apache-2.0 ; BSD-3-Clause | socle IPv8 de Tribler pour l'essai ci-dessus et pour les vecteurs de `TriblerWireTest` (`interop/vecteurs.py`) ; jamais dans l'APK |
| ipv8-rust-tunnels (paquet Python de Tribler) et py-ipv8 en sources | [pypi.org/project/ipv8-rust-tunnels](https://pypi.org/project/ipv8-rust-tunnels/) ; [github.com/Tribler/py-ipv8](https://github.com/Tribler/py-ipv8) | 0.1.84 ; commit 5b165e80 (`pyipv8Commit` dans `libs.versions.toml`), installés par `net-tribler/interop/tunnels.sh` (`requirements-tunnels.txt`, versions figées) | GPL-3.0 ; LGPL-3.0 | trois vrais nœuds de tunnels (relais et sorties, `interop/tunnels-pair.py`) : circuits, téléchargement anonyme et recherche par un circuit (`interop.yml`, job « Tunnels anonymes contre Tribler ») |
| Playwright et Chromium (page web de l'appli) | [github.com/microsoft/playwright](https://github.com/microsoft/playwright) | 1.66.1 (`net-bittorrent/webui-tests/package-lock.json`), installé par `net-bittorrent/interop/webui-browser.sh` | Apache-2.0 | la page web du téléphone (LE-28 à LE-34) dans un vrai navigateur contre le vrai serveur : connexion, ajout, détail, réglage relu, langue, déconnexion, aucune violation de CSP, captures claires et sombres en trois tailles (`WebUiBrowserTest`, job « page-web » d'`interop.yml`) ; jamais dans l'APK |
| axe-core | [github.com/dequelabs/axe-core](https://github.com/dequelabs/axe-core) | 4.14.1 (même fichier) | MPL-2.0 | accessibilité de chaque onglet de la page web (WCAG 2.0 à 2.2, niveaux A et AA) dans le même test ; jamais dans l'APK |
| i2pd (image Docker) | [hub.docker.com/r/purplei2p/i2pd](https://hub.docker.com/r/purplei2p/i2pd) | `latest` | BSD-3-Clause | routeur SAM pour les tests I2P |
| qBittorrent (qbittorrent-nox, libtorrent-rasterbar) | [image Docker qbittorrentofficial/qbittorrent-nox](https://hub.docker.com/r/qbittorrentofficial/qbittorrent-nox) ; [github.com/qbittorrent/qBittorrent](https://github.com/qbittorrent/qBittorrent) | dernière publiée, relevée chaque nuit (`.github/workflows/interop.yml`) | GPL-2.0 ou ultérieure | tableau d'interopérabilité BitTorrent : .torrent v1, v2, hybride, magnet, MSE/PE obligatoire, uTP seul, plusieurs fichiers, dans les deux sens (`ClientsExternesInteropTest`) ; pilotage à distance de l'appli (LE-38 à LE-41 : liste, ajout, actions, limites, tortue, détail, `RemoteQbtInteropTest`, job « clients-distants », `search/interop/clients-distants.sh`) |
| Transmission (libtransmission) | [image Docker linuxserver/transmission](https://hub.docker.com/r/linuxserver/transmission) ; [github.com/transmission/transmission](https://github.com/transmission/transmission) | dernière publiée, relevée chaque nuit | GPL-2.0 ou GPL-3.0 | mêmes scénarios, piloté par son RPC ; pilotage à distance en JSON-RPC 2.0 (LE-42, dernière image, `RemoteTransmissionInteropTest`) |
| Transmission 4.0 (transmission-daemon) | [github.com/transmission/transmission](https://github.com/transmission/transmission) | paquet Ubuntu 24.04 `transmission-daemon` (4.0), lancé par `search/interop/clients-distants.sh` | GPL-2.0 ou GPL-3.0 | pilotage à distance par l'ancien protocole RPC, avant JSON-RPC 2.0 (LE-42, `RemoteTransmission40InteropTest`) ; jamais dans l'APK |
| rTorrent (libtorrent de rakshasa) | [github.com/rakshasa/rtorrent](https://github.com/rakshasa/rtorrent) | paquet de Debian testing (`net-bittorrent/interop/clients/rtorrent.Dockerfile`) | GPL-2.0 ou ultérieure | mêmes scénarios (TCP), dossier surveillé |
| aria2 | [github.com/aria2/aria2](https://github.com/aria2/aria2) | paquet de Debian testing (`net-bittorrent/interop/clients/aria2.Dockerfile`) | GPL-2.0 ou ultérieure | mêmes scénarios (TCP), chiffrement exigé |
| WebTorrent (webtorrent-cli) | [github.com/webtorrent/webtorrent-cli](https://github.com/webtorrent/webtorrent-cli) | dernière publiée sur npm, image node:lts-slim (`net-bittorrent/interop/clients/webtorrent.Dockerfile`) | MIT | moteur JavaScript : .torrent et magnet |
| BiglyBT | [github.com/BiglySoftware/BiglyBT](https://github.com/BiglySoftware/BiglyBT) | dernier installateur officiel, image eclipse-temurin:21-jre (`net-bittorrent/interop/clients/biglybt.Dockerfile`) | GPL-2.0 ou ultérieure | moteur Java (Vuze), console sans fenêtre, à l'essai |
| BiglyBT uTP Support (azutp) | [plugins.biglybt.com](https://plugins.biglybt.com/) | dernière version publiée (0.7.8 par défaut), posée dans l'image BiglyBT (`net-bittorrent/interop/clients/biglybt.Dockerfile`) | GPL (paquet officiel du projet BiglyBT) | uTP de BiglyBT pour la case « uTP seul » (S5) |

## 7. Robots et vérifications

### Actions GitHub

| Action | Lien | Version | Licence | Rôle |
|---|---|---|---|---|
| actions/checkout | [github.com/actions/checkout](https://github.com/actions/checkout) | v7 (v7.0.1 épinglée par SHA dans `origines.yml`) | MIT | récupérer le dépôt |
| actions/setup-java | [github.com/actions/setup-java](https://github.com/actions/setup-java) | v6 | MIT | JDK |
| actions/cache | [github.com/actions/cache](https://github.com/actions/cache) | v6.1.0, épinglée par SHA | MIT | caches (moteur natif, mesures) |
| actions/upload-artifact, actions/download-artifact | [github.com/actions/upload-artifact](https://github.com/actions/upload-artifact), [github.com/actions/download-artifact](https://github.com/actions/download-artifact) | v7, v8 | MIT | APK, rapports, bibliothèques natives |
| actions/dependency-review-action | [github.com/actions/dependency-review-action](https://github.com/actions/dependency-review-action) | v4 | MIT | dépendances ajoutées par une PR |
| gradle/actions (setup-gradle, dependency-submission) | [github.com/gradle/actions](https://github.com/gradle/actions) | v6.5.0, épinglée par SHA | MIT | Gradle en CI, graphe de dépendances pour Dependabot |
| github/codeql-action (init, analyze, upload-sarif) | [github.com/github/codeql-action](https://github.com/github/codeql-action) | v4 | MIT | analyse CodeQL, envoi des rapports SARIF |
| ossf/scorecard-action | [github.com/ossf/scorecard-action](https://github.com/ossf/scorecard-action) | v2.4.4, épinglée par SHA | Apache-2.0 | note OpenSSF Scorecard |
| dependabot/fetch-metadata | [github.com/dependabot/fetch-metadata](https://github.com/dependabot/fetch-metadata) | v2.5.0, épinglée par SHA | MIT | tri des PR Dependabot |
| actions/upload-pages-artifact, actions/deploy-pages | [github.com/actions/upload-pages-artifact](https://github.com/actions/upload-pages-artifact), [github.com/actions/deploy-pages](https://github.com/actions/deploy-pages) | v5, v5 (épinglées par SHA) | MIT | publication des tableaux publics sur GitHub Pages (`.github/workflows/publier-tableaux.yml`) |
| ReactiveCircus/android-emulator-runner | [github.com/ReactiveCircus/android-emulator-runner](https://github.com/ReactiveCircus/android-emulator-runner) | v2.38.0, épinglée par SHA | Apache-2.0 | émulateurs Android 9 et 17 (`tests-android.yml`), mesures (`performances.yml`) |
| zizmorcore/zizmor-action | [github.com/zizmorcore/zizmor-action](https://github.com/zizmorcore/zizmor-action) | v0.9.2, épinglée par SHA | MIT | audit de sécurité des workflows (`securite-ci.yml`) |
| actions/labeler | [github.com/actions/labeler](https://github.com/actions/labeler) | v7.0.0, épinglée par SHA | MIT | étiquettes des PR, qui classent les notes de version (`.github/release.yml`) |
| actions/attest-build-provenance, actions/attest-sbom | [github.com/actions/attest-build-provenance](https://github.com/actions/attest-build-provenance), [github.com/actions/attest-sbom](https://github.com/actions/attest-sbom) | v4.2.2, v4.1.0, épinglées par SHA | MIT | attestations d'origine des APK et de leur SBOM |
| Action locale `.github/actions/ndk` | ce dépôt | — | GPL-3.0 | NDK r30 (30.0.16248370, préinstallé sur les machines de la CI), trois essais si absent |

### Autres outils de vérification

| Outil | Lien | Licence | Rôle |
|---|---|---|---|
| CodeQL | [github.com/github/codeql](https://github.com/github/codeql) | MIT (requêtes) | analyse de sécurité du code |
| OpenSSF Scorecard | [github.com/ossf/scorecard](https://github.com/ossf/scorecard) | Apache-2.0 | bonnes pratiques du dépôt |
| Dependabot | [github.com/dependabot/dependabot-core](https://github.com/dependabot/dependabot-core) | MIT (fichier `LICENSE` du dépôt) | mises à jour des dépendances |
| Environnement de compilation figé | image Docker eclipse-temurin (Temurin version 25.0.5.1+2, Ubuntu 24.04, épinglée par empreinte) ; [snapshot.ubuntu.com](https://snapshot.ubuntu.com) | GPL-2.0 avec exception Classpath (JDK) | compilations reproductibles de l'APK et du natif (`reproductible/Dockerfile`, `docs/REPRODUCTIBLE.md`) |
| apksigcopier | [github.com/obfusk/apksigcopier](https://github.com/obfusk/apksigcopier) | GPL-3.0 ou ultérieure | APK recompilé comparé au publié, signature mise à part (`scripts/verifier-reproductible.sh`) |
| diffoscope | [diffoscope.org](https://diffoscope.org) | GPL-3.0 ou ultérieure | rapport détaillé si deux compilations diffèrent (`.github/workflows/reproductibilite.yml`) |
| MobSF (image Docker) | [github.com/MobSF/Mobile-Security-Framework-MobSF](https://github.com/MobSF/Mobile-Security-Framework-MobSF) ; image opensecurity/mobile-security-framework-mobsf | GPL-3.0 | audit statique de l'APK (`.github/workflows/audit-apk.yml`) |

Outils de qualité ajoutés par la PR 24 (en plus des greffons Gradle de la section 5) :

| Outil | Lien | Licence | Rôle |
|---|---|---|---|
| ktlint (règles) | [github.com/pinterest/ktlint](https://github.com/pinterest/ktlint) | MIT | mise en forme du Kotlin, par Detekt |
| actionlint (image Docker rhysd/actionlint 1.7.12) | [github.com/rhysd/actionlint](https://github.com/rhysd/actionlint) | MIT | erreurs dans les workflows (`securite-ci.yml`) |
| ShellCheck | [github.com/koalaman/shellcheck](https://github.com/koalaman/shellcheck) | GPL-3.0 | scripts shell des workflows, par actionlint |
| zizmor | [github.com/zizmorcore/zizmor](https://github.com/zizmorcore/zizmor) | MIT | sécurité des workflows (`.github/zizmor.yml`) |
| Gitleaks (image Docker 8.30.1) | [github.com/gitleaks/gitleaks](https://github.com/gitleaks/gitleaks) | MIT | secrets publiés par erreur (`securite-ci.yml`) |
| Émulateur Android et images système | [developer.android.com/studio/run/emulator](https://developer.android.com/studio/run/emulator) | Apache-2.0 et licences des composants | tests sur Android 9 (API 28) et Android 17 (API 37), singe (`monkey`) |

Site du projet (cahier SI, `site.yml`, `publier-tableaux.yml`, `vitrine.yml`, [SITE.md](SITE.md)) :

| Outil ou service | Lien | Licence | Rôle |
|---|---|---|---|
| Playwright (Chromium) | [github.com/microsoft/playwright](https://github.com/microsoft/playwright) | Apache-2.0 | captures clair et sombre des pages du site sur chaque PR (`site.yml`), jamais sur le site publié |
| Giscus | [github.com/giscus/giscus](https://github.com/giscus/giscus) | MIT | commentaires du site dans GitHub Discussions, chargés seulement après un clic (SI-38) |
| Discord (widget et invitation) | [discord.com](https://discord.com) | service propriétaire | serveur de discussion du développement, widget chargé seulement après un clic (SI-40) |
| FFmpeg (paquet Ubuntu des machines GitHub) | [ffmpeg.org](https://ffmpeg.org) | LGPL-2.1 et GPL-2.0 selon les modules (libx264 : GPL-2.0) | vitrine du site (`vitrine.yml`, `vitrine.py`) : captures réduites, vidéo compressée en H.264, image d'attente, contrôle par ffprobe ; jamais dans l'appli |
| screenrecord (Android) | [developer.android.com/studio/command-line/adb](https://developer.android.com/studio/command-line/adb#screenrecord) | Apache-2.0 | film du parcours de la vitrine sur l'émulateur (`VitrineTest`) |

Présentation du dépôt et communauté (cahier DOC, lot 5 : [README](../README.md), [COMMUNAUTE.md](COMMUNAUTE.md), [TRADUIRE.md](TRADUIRE.md), [OPENSSF.md](OPENSSF.md)) :

| Outil ou service | Lien | Licence | Rôle |
|---|---|---|---|
| Shields.io | [github.com/badges/shields](https://github.com/badges/shields) | MIT ou Apache-2.0 (au choix, README du projet) | badges du README (version, licence, tableaux publics) |
| API de Scorecard | [scorecard.dev](https://scorecard.dev) ; [github.com/ossf/scorecard](https://github.com/ossf/scorecard) | Apache-2.0 | badge de la note Scorecard publiée par `scorecard.yml` |
| OpenSSF Best Practices | [bestpractices.dev](https://www.bestpractices.dev/) ; [github.com/coreinfrastructure/best-practices-badge](https://github.com/coreinfrastructure/best-practices-badge) | MIT | auto-évaluation préparée dans [OPENSSF.md](OPENSSF.md) (badge une fois le projet créé par le mainteneur) |
| GitHub Discussions et formulaires | [docs.github.com/discussions](https://docs.github.com/en/discussions) | service de GitHub | questions, idées, échanges ; formulaires `.github/DISCUSSION_TEMPLATE/` et `.github/ISSUE_TEMPLATE/` |
| Weblate (Hosted Weblate, offre Libre) | [weblate.org](https://weblate.org) ; [github.com/WeblateOrg/weblate](https://github.com/WeblateOrg/weblate) | GPL-3.0-or-later | traduction dans le navigateur, propositions par pull request ([TRADUIRE.md](TRADUIRE.md)), une fois ouvert par le mainteneur |
| Plateformes de soutien (format FUNDING.yml) | [docs.github.com : bouton Sponsor](https://docs.github.com/en/repositories/managing-your-repositorys-settings-and-features/customizing-your-repository/displaying-a-sponsor-button-in-your-repository) | services | bouton « Sponsor » et page Communauté du site, aucune plateforme active tant que le mainteneur n'en a pas choisi |

## 8. Sources de données

Fichiers et listes téléchargés par l'appli ou par les robots de veille. Aucune donnée n'est
envoyée à ces sites.

| Source | Lien | Licence ou conditions | Données | Utilisée par |
|---|---|---|---|---|
| ngosang/trackerslist | [github.com/ngosang/trackerslist](https://github.com/ngosang/trackerslist) | GPL-2.0 (à confirmer) | trackers publics | catalogue de trackers publics (core/trackers, robot `catalogue-trackers.yml`) |
| XIU2/TrackersListCollection | [github.com/XIU2/TrackersListCollection](https://github.com/XIU2/TrackersListCollection) | à confirmer | trackers publics (et miroirs jsDelivr) | idem |
| DeSireFire/animeTrackerList | [github.com/DeSireFire/animeTrackerList](https://github.com/DeSireFire/animeTrackerList) | à confirmer | trackers publics (anime) | idem |
| Tunglies/TrackersList | [github.com/Tunglies/TrackersList](https://github.com/Tunglies/TrackersList) | à confirmer | trackers publics | idem |
| lighting9999/tracker-project | [github.com/lighting9999/tracker-project](https://github.com/lighting9999/tracker-project) | à confirmer | trackers publics (vérifiés et tous) | idem |
| adysec/tracker | [github.com/adysec/tracker](https://github.com/adysec/tracker) | à confirmer | trackers publics | idem |
| hezhijie0327/Trackerslist | [github.com/hezhijie0327/Trackerslist](https://github.com/hezhijie0327/Trackerslist) | à confirmer | trackers publics | idem |
| 1265578519/OpenTracker | [github.com/1265578519/OpenTracker](https://github.com/1265578519/OpenTracker) | à confirmer | trackers publics | idem |
| newTrackon | [newtrackon.com](https://newtrackon.com/) | service public | disponibilité mesurée des trackers publics | idem |
| Autres listes publiques de trackers | tracker.evilbit.de, torrenttracker.org, torrenttrackerlist.com, tinytorrent.net, tracker.adysec.com | conditions des sites | trackers publics | idem |
| Prowlarr/Indexers | [github.com/Prowlarr/Indexers](https://github.com/Prowlarr/Indexers) | GPL-3.0 (à confirmer) | définitions Cardigann publiques (téléchargées, jamais embarquées sauf six sites publics dans `search/src/main/resources/cardigann`) | moteur de recherche Cardigann ; robot `veille-trackers-prives.yml` |
| Jackett (définitions) | [github.com/Jackett/Jackett](https://github.com/Jackett/Jackett) | GPL-2.0 | définitions Cardigann de secours | moteur Cardigann |
| eMule Security | [upd.emule-security.org](https://upd.emule-security.org/server.met) | conditions du site | server.met, nodes.dat, ipfilter | sources eD2k/Kad, filtre IP |
| Annuaires de serveurs eD2k | shortypower.org, gruk.org, emuling.gitlab.io, ed2k.sharing-devils.to, [telemacore.github.io/ed2k-server-list](https://telemacore.github.io/ed2k-server-list/servers.json) | conditions des sites | server.met, liste de serveurs | sources eD2k (`docs/serveurs-emule.md`, robot `veille-sources-emule.yml`) |
| Listes nodes.dat | emulemods.altervista.org, nodes-dat.com, [chenjia404/emule_helper](https://github.com/chenjia404/emule_helper) | conditions des sites | contacts Kad d'amorçage | Kad |
| DavidMoore/ipfilter | [github.com/DavidMoore/ipfilter](https://github.com/DavidMoore/ipfilter) | à confirmer | liste de filtrage IP | filtre IP |
| DB-IP Lite | [db-ip.com/db/lite.php](https://db-ip.com/db/lite.php) | CC BY 4.0 | pays par adresse IP | drapeaux des pairs et des sources |
| IMDb Non-Commercial Datasets | [developer.imdb.com/non-commercial-datasets](https://developer.imdb.com/non-commercial-datasets/) | usage personnel et non commercial | `title.basics` (titres) et `title.akas` (tous les titres par pays et langue), option coupée par défaut, Wi-Fi seulement | recherche par œuvre (RE, OE-25) |
| anime-offline-database | [github.com/manami-project/anime-offline-database](https://github.com/manami-project/anime-offline-database) | ODbL 1.0 (attribution, base dérivée partagée) | fiches et synonymes d'anime de plusieurs bases, option coupée par défaut, Wi-Fi seulement | recherche par œuvre (OE-36) |
| qbittorrent/search-plugins | [github.com/qbittorrent/search-plugins](https://github.com/qbittorrent/search-plugins) | GPL-2.0 ou ultérieure (selon chaque extension) | liste officielle (`nova3/engines/versions.txt`) et extensions officielles ; page communautaire du wiki (« Unofficial search plugins ») ; téléchargées à la demande de l'utilisateur, jamais embarquées | extensions de recherche qBittorrent (LD-39, `search/.../qbt/QbtCatalog.kt`) |
| I2P : tracker Postman | tracker2.postman.i2p (réseau I2P) | service du réseau I2P | tracker I2P public | torrents I2P |

### Sites publics interrogés par la recherche

L'appli interroge des sites publics (méta-moteurs, index DHT publics, sites de sorties libres,
bases de médias). Ils sont listés avec leur fonction dans les familles RE et SE de
[ORIGINES.md](ORIGINES.md). Les bases de médias à clé (TMDB, TheTVDB, Trakt, OMDb, MyAnimeList,
Discogs, Last.fm, IGDB, RAWG, Comic Vine, Simkl, VirusTotal) ne sont appelées qu'avec la clé personnelle
de l'utilisateur, et chaque écran de saisie explique comment l'obtenir.

### Inventaire des bases ajoutées pour la recherche par œuvre (OE-44)

Chaque API a été inventoriée une fois (documentation officielle) ; ce qui est exploité et ce qui
ne l'est pas est noté ici. Les API non officielles d'IMDb sont écartées (conditions d'IMDb) :
IMDb est couvert par ses fichiers officiels ci-dessus.

| Base | Documentation | Exploité | Non exploité (raison) |
|---|---|---|---|
| Wikidata | [wikidata.org/wiki/Wikidata:Data_access](https://www.wikidata.org/wiki/Wikidata:Data_access) | `wbsearchentities` en plusieurs langues, recherche plein texte, `wbgetentities` (libellés et alias de toutes les langues, identifiants externes : IMDb, TMDB, TVDB, MAL, AniList, Steam, IGDB, Open Library), livres et jeux | SPARQL (trop lourd sur téléphone) |
| TVmaze | [tvmaze.com/api](https://www.tvmaze.com/api) | recherche, `/lookup/shows`, `/shows/{id}/akas` | horaires, distribution (hors sujet) |
| TMDB | [developer.themoviedb.org/docs](https://developer.themoviedb.org/docs) | `/find`, `alternative_titles`, `translations` | listes, comptes (hors sujet) |
| Jikan (MyAnimeList) | [docs.api.jikan.moe](https://docs.api.jikan.moe/) | `/anime/{id}` : titres de chaque type et langue | critiques, forums |
| Trakt | [trakt.docs.apiary.io](https://trakt.docs.apiary.io/) | `/aliases` des films et séries | historique, listes de l'utilisateur |
| TheTVDB v4 | [thetvdb.github.io/v4-api](https://thetvdb.github.io/v4-api/) | `/series/{id}/extended` : alias et traductions | artworks, épisodes détaillés |
| iTunes Search | [performance-partners.apple.com/search-api](https://performance-partners.apple.com/search-api) | films, séries, albums, livres, livres audio, pays de l'appareil | aperçus audio (inutiles ici) |
| MangaDex | [api.mangadex.org/docs](https://api.mangadex.org/docs/) | `/manga` : titres et titres alternatifs de toutes les langues, couverture, liens AniList/MAL/Kitsu | chapitres (lecture, hors sujet) |
| AniList (manga) | [docs.anilist.co](https://docs.anilist.co/) | GraphQL `Media(type: MANGA)` : titres romaji/anglais/natif, synonymes | comptes utilisateur |
| Shikimori | [shikimori.io/api/doc/graphql](https://shikimori.io/api/doc/graphql) | GraphQL `animes` : titres russe, anglais, japonais, synonymes | comptes, forums |
| Deezer | [developers.deezer.com/api](https://developers.deezer.com/api) | `/search/album` | lecture (extraits seulement, inutile) |
| Gutendex (Projet Gutenberg) | [gutendex.com](https://gutendex.com/) | `/books?search=` : livres libres, auteurs | téléchargement direct des livres (déjà possible par le lien) |
| Simkl | [simkl.docs.apiary.io](https://simkl.docs.apiary.io/) | `/search/all` (clé client), tous les titres, identifiants croisés | synchronisation de listes (compte) |

### Sous-titres en ligne (LG-16)

| Service | Documentation | Exploité | Non exploité (raison) |
|---|---|---|---|
| OpenSubtitles.com REST API v1 | [opensubtitles.stoplight.io/docs/opensubtitles-api](https://opensubtitles.stoplight.io/docs/opensubtitles-api) | `POST /login` (jeton, hôte attribué, téléchargements du jour), `GET /subtitles` (empreinte OpenSubtitles + taille, puis nom, langues triées en minuscules), `POST /download` (lien, quota restant, remise à zéro), drapeaux des résultats (empreinte exacte, traduction automatique ou par IA, malentendants, nombre de téléchargements) ; clé et compte de l'utilisateur, page des clés : [opensubtitles.com/consumers](https://www.opensubtitles.com/consumers) | envoi de sous-titres, `/features` et `/discover` (catalogue, hors sujet), conversion côté serveur (faite dans l'appli : `SubtitleVtt`) |

## 9. Logiciels étudiés (modèles de fonctions)

Aucun code n'en est copié, sauf mention. Les fonctions qui en viennent sont rattachées à chacun
dans [ORIGINES.md](ORIGINES.md).

### Réseau eD2k et Kad

| Logiciel | Lien | Licence | Ce qui a été étudié |
|---|---|---|---|
| eMule (officiel) et eMule Community 0.70b | [github.com/irwir/eMule](https://github.com/irwir/eMule) | GPL-2.0 | référence du protocole et des fonctions (familles ED et MOD) |
| eMuleAI | [github.com/eMuleAI/eMuleAI](https://github.com/eMuleAI/eMuleAI) | GPL-2.0 | NAT-T (format exact reproduit, P-7), QUIC/uTP, panneau de protection, VPN Guard, notes privées |
| aMule | [github.com/amule-project/amule](https://github.com/amule-project/amule) | GPL-2.0 | recherche paginée (Indexed.cpp), liaison à une interface, comportements réels sous test |
| MLDonkey | [github.com/ygrek/mldonkey](https://github.com/ygrek/mldonkey) | GPL-2.0 | connexions serveur multiples |
| openMule | [github.com/muttlabs/openmule](https://github.com/muttlabs/openmule) | GPL-3.0 | port public trouvé par STUN sur TCP depuis le port d'écoute (TM-11) |
| Mods eMule (MorphXT, MorphCA, Xtreme, ScarAngel, StulleMule, NeoMule, iONiX, Mephisto, eMule Plus, Sivka, ZZUL, eMule BB, TK4, Magic Angel, Spike2, X-Ray, SharkX, Beba, NetF, Tombstone, DreaMule, Peace, S.W.A.T., Fine CS) | pas de dépôt officiel unique vérifié ; sources historiques diffusées avec chaque mod | GPL-2.0 (dérivés d'eMule) | voir le tableau « Mods et clients eMule recensés » d'ORIGINES.md |

### Réseau BitTorrent

| Logiciel | Lien | Licence | Ce qui a été étudié |
|---|---|---|---|
| qBittorrent | [github.com/qbittorrent/qBittorrent](https://github.com/qbittorrent/qBittorrent) | GPL-2.0 ou ultérieure | réglages exposés, créateur de torrents, RSS, ajout automatique de trackers ; format BT_backup (`bencoderesumedatastorage.cpp` : champs `qBt-*`, fichier `queue`) lu et écrit par l'import et l'export du lot 5a (LF-1, LF-5), motifs d'exclusion (LF-7) |
| Transmission | [github.com/transmission/transmission](https://github.com/transmission/transmission) | GPL-2.0 ou GPL-3.0 | mémoire, uTP, test de port, liste de blocage ; format des fichiers `.resume` (`resume.cc`) lu par l'import du lot 5a (LF-2) |
| BiglyBT (suite d'Azureus et Vuze) | [github.com/BiglySoftware/BiglyBT](https://github.com/BiglySoftware/BiglyBT) | GPL-2.0 | fusion d'essaims, AutoSpeed, rang de partage, modification de .torrent |
| Deluge | [github.com/deluge-torrent/deluge](https://github.com/deluge-torrent/deluge) | GPL-3.0 | greffons, suivi de remplacement de torrents |
| rTorrent | [github.com/rakshasa/rtorrent](https://github.com/rakshasa/rtorrent) | GPL-2.0 | interface XML-RPC |
| ruTorrent | [github.com/Novik/ruTorrent](https://github.com/Novik/ruTorrent) | GPL-3.0 | greffons (cookies, flux, contrôle de remplacement) |
| µTorrent (format resume.dat) | [bittorrent.org, BEP 3](https://www.bittorrent.org/beps/bep_0003.html) (bencodage) ; logiciel propriétaire, aucun code lu | propriétaire | format `resume.dat` (clés `path`, `caption`, `label`, `prio`, `started`, `added_on`, `completed_on`, `trackers`) tel que le lisent les outils de migration publics, pour l'import du lot 5a (LF-3) |
| Flood | [github.com/jesec/flood](https://github.com/jesec/flood) | GPL-3.0 | interface web |
| Tribler | [github.com/Tribler/tribler](https://github.com/Tribler/tribler) | GPL-3.0 | tunnels anonymes, recherche distribuée (protocole relu et reparlé par net-tribler, lot 7 : [PP-10](specs/PP-10-tribler.md)) |
| WebTorrent | [github.com/webtorrent/webtorrent](https://github.com/webtorrent/webtorrent) | MIT | pairs WebRTC, lecture en continu |
| anacrolix/torrent | [github.com/anacrolix/torrent](https://github.com/anacrolix/torrent) | MPL-2.0 | lecture à la demande, stockages |
| rqbit | [github.com/ikatson/rqbit](https://github.com/ikatson/rqbit) | Apache-2.0 | faible mémoire, délai de connexion, reprise rapide |
| aria2 | [github.com/aria2/aria2](https://github.com/aria2/aria2) | GPL-2.0 | sources HTTP et BitTorrent mêlées |
| LibreTorrent | [github.com/proninyaroslav/libretorrent](https://github.com/proninyaroslav/libretorrent) | GPL-3.0 | client Android sur libtorrent |
| KTorrent | [invent.kde.org/network/ktorrent](https://invent.kde.org/network/ktorrent) | GPL-2.0 | fonctions de bureau |
| Porla | [github.com/porla/porla](https://github.com/porla/porla) | MIT | automatisation sur libtorrent |
| libutp | [github.com/bittorrent/libutp](https://github.com/bittorrent/libutp) | MIT | uTP (LEDBAT) |
| µTorrent, BitTorrent, BitComet, BitLord, Tixati, Flud, Free Download Manager, Popcorn Time | logiciels fermés ou sans dépôt officiel vérifié | propriétaires ou à confirmer | comportements observés seulement |

### Recherche, flux et automatisation

| Logiciel | Lien | Licence | Ce qui a été étudié |
|---|---|---|---|
| Prowlarr | [github.com/Prowlarr/Prowlarr](https://github.com/Prowlarr/Prowlarr) | GPL-3.0 | moteur Cardigann, indexeurs C# réécrits en Kotlin (RE-11 : réécriture d'après un code GPL-3.0, compatible) |
| Jackett | [github.com/Jackett/Jackett](https://github.com/Jackett/Jackett) | GPL-2.0 | Cardigann, Torznab |
| FlareSolverr | [github.com/FlareSolverr/FlareSolverr](https://github.com/FlareSolverr/FlareSolverr) | MIT | page de vérification (Cloudflare) |
| Mihon | [github.com/mihonapp/mihon](https://github.com/mihonapp/mihon) | Apache-2.0 | vérification dans une vue web intégrée |
| Sonarr, Radarr | [github.com/Sonarr/Sonarr](https://github.com/Sonarr/Sonarr), [github.com/Radarr/Radarr](https://github.com/Radarr/Radarr) | GPL-3.0 | classement des sorties (qualité, saison, codec) |
| autobrr | [github.com/autobrr/autobrr](https://github.com/autobrr/autobrr) | GPL-2.0 | annonces IRC (prévu) |
| FlexGet | [github.com/Flexget/Flexget](https://github.com/Flexget/Flexget) | MIT | règles de flux |
| bitmagnet | [github.com/bitmagnet-io/bitmagnet](https://github.com/bitmagnet-io/bitmagnet) | MIT | index DHT, source personnelle |
| magnetico | [github.com/boramalper/magnetico](https://github.com/boramalper/magnetico) | AGPL-3.0 | index DHT local |
| PeerTube | [github.com/Chocobozzz/PeerTube](https://github.com/Chocobozzz/PeerTube) | AGPL-3.0 | recherche de vidéos (Sepia Search) ; dernières vidéos de Framatube dans le Flux sans serveur ajouté (DG-32) |
| Jellyfin, Kodi, Plex | [github.com/jellyfin/jellyfin](https://github.com/jellyfin/jellyfin), [github.com/xbmc/xbmc](https://github.com/xbmc/xbmc), Plex (fermé) | GPL-2.0, GPL-2.0, propriétaire | rangement des médias, envoi vers un lecteur |
| SABnzbd, NZBGet | [github.com/sabnzbd/sabnzbd](https://github.com/sabnzbd/sabnzbd), [github.com/nzbgetcom/nzbget](https://github.com/nzbgetcom/nzbget) | GPL-2.0 | Usenet (prévu plus tard) |
| Inoreader, Feedly, Synology Download Station, Telegram | services fermés | propriétaires | ergonomie des flux, téléchargement à distance, notifications |

## 10. Spécifications suivies

| Spécification | Lien | Ce qui est implémenté |
|---|---|---|
| BEP (BitTorrent Enhancement Proposals) | [bittorrent.org/beps/bep_0000.html](https://www.bittorrent.org/beps/bep_0000.html) | voir la famille BEP d'ORIGINES.md |
| Protocole eD2k et Kad | pas de norme publique ; référence = code d'eMule et d'aMule | familles ED, MOD, P |
| Propositions I2P (SAM 3.3, datagrammes) | [geti2p.net/spec/proposals](https://geti2p.net/spec/proposals) | DHT I2P, sous-sessions |
| API UDP d'AniDB | [wiki.anidb.net/UDP_API_Definition](https://wiki.anidb.net/UDP_API_Definition) | identification des épisodes en mode prudent |
| Protocole Cast v2 (CASTV2) | pas de norme publique ; référence = [cast_channel.proto de Chromium](https://source.chromium.org/chromium/chromium/src/+/main:third_party/openscreen/src/cast/common/channel/proto/cast_channel.proto) et le récepteur multimédia par défaut de Google | LG-13 : trames, espaces de noms connexion, pouls, récepteur, média ; sans le SDK Google. #287 : authentification de l'appareil (`deviceauth`, défi, `AuthResponse`, chaîne jusqu'aux racines Cast, signature sur le certificat TLS), comme Open Screen |
| UPnP AV (MediaRenderer 1, AVTransport 1, RenderingControl 1) et SSDP | [openconnectivity.org (UPnP AV)](https://openconnectivity.org/developer/specifications/upnp-resources/upnp/) | LG-12 : M-SEARCH, description, SOAP, DIDL-Lite ; sous-titres par `sec:CaptionInfoEx` (usage des télés Samsung) |
| API des bots Telegram | [core.telegram.org/bots/api](https://core.telegram.org/bots/api) | `getMe`, `sendMessage`, `getUpdates` en appel long (LE-47, LE-48), par OkHttp ; aucune bibliothèque Telegram ajoutée |
| SMTP et extensions | RFC [5321](https://www.rfc-editor.org/rfc/rfc5321), [3207](https://www.rfc-editor.org/rfc/rfc3207) (STARTTLS), [8314](https://www.rfc-editor.org/rfc/rfc8314) (TLS implicite), [4954](https://www.rfc-editor.org/rfc/rfc4954) et [4616](https://www.rfc-editor.org/rfc/rfc4616) (AUTH PLAIN, LOGIN), [2047](https://www.rfc-editor.org/rfc/rfc2047) (sujet), [3834](https://www.rfc-editor.org/rfc/rfc3834) (`Auto-Submitted`) | client SMTP maison de `search/.../notify/Smtp.kt` (LE-49), sans bibliothèque de courrier |

## Tenir ce document à jour

Toute PR qui ajoute, retire ou change la version d'une dépendance, d'une action, d'une image
Docker ou d'un composant natif met à jour ce fichier. Le contrôle
`python3 .github/scripts/verifier-origines.py` échoue sinon. Un projet manquant peut être
signalé avec le formulaire « Fonction, mod ou client manquant ».
