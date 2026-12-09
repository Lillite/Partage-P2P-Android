# Moteur natif (libtorrent)

L'appli compile elle-même libtorrent et ses liaisons Java au lieu d'utiliser les paquets
libtorrent4j de Maven Central, restés sur un instantané de libtorrent antérieur à la 2.1.0
(pas de disque pread multi-fils, pas les correctifs de sécurité des 2.1.1 à 2.1.3).

- `versions.properties` : versions épinglées (libtorrent, Boost, OpenSSL, NDK, SWIG). Un robot
  hebdomadaire (`veille-natif.yml`) ouvre un ticket quand une version plus récente sort.
- `build-native.sh <cible>` : compile `libtorrent4j.so` pour `android-arm64`, `android-arm`,
  `android-x86_64` (APK) ou `linux-x86_64` (tests JVM). Sortie : `native/out/<cible>/`.
- `i2pd/` : routeur I2P intégré (i2pd, BSD-3, PurpleI2P) et son pont JNI `jni.cpp`, compilés par
  le même script en `libi2pd4j.so` avec les mêmes Boost et OpenSSL. Côté Kotlin : module `:net-i2p`.
- `../third-party/libtorrent4j` : liaisons Java (MIT, issues de aldenml/libtorrent4j) et
  fichiers SWIG. Après une montée de libtorrent, régénérer avec `swig/run-swig.sh` ;
  le job « Liaisons » de la CI échoue si elles ne correspondent plus.
- `.github/workflows/moteur-natif.yml` compile les quatre cibles (mises en cache selon ces
  fichiers) ; `build.yml` les récupère avant les tests et l'APK.
