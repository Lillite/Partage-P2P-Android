# Environnement de compilation figé de Partage P2P (cahier RP-1).
# Tout ce qui entre dans l'APK publié est compilé ici, par la CI comme par n'importe qui
# (scripts/verifier-reproductible.sh) : même JDK, mêmes paquets, mêmes outils Android.
#   - JDK : Temurin 25.0.5.1+2 sur Ubuntu 24.04, image épinglée par son empreinte ;
#   - paquets Ubuntu : figés à la date SNAPSHOT (snapshot.ubuntu.com) ;
#   - outils Android : cmdline-tools vérifiés par sha256 ; les composants (NDK, plateforme,
#     build-tools, CMake) aux versions exactes fixées par le projet, installés par compiler.sh ;
#   - NDK r30 du moteur natif : téléchargé et vérifié par sha256 par native/build-native.sh ;
#   - Gradle : distribution vérifiée par sha256 (gradle-wrapper.properties) ;
#   - Rust (moteur des tunnels de Tribler, LH-13) : rustup-init vérifié par sha256, puis la version
#     exacte de native/tunnels/rust-toolchain.toml et ses cibles Android.
FROM eclipse-temurin:25.0.5.1_2-jdk-noble@sha256:4b8048a40721206a8880e8cd3a6a699fb3d94be4afb5c8ff587bbd8b303149a1

# La date des paquets doit suivre celle de l'image : une image plus récente que SNAPSHOT contient déjà
# des paquets plus neufs (libc6, gcc-14-base…) et apt refuse de les mélanger aux anciens.
# Image Temurin 25.0.5.1_2 publiée le 21 déc. 2026.
ARG SNAPSHOT=20261222T000000Z
ARG CMDLINE_TOOLS=13114758
ARG CMDLINE_TOOLS_SHA256=7ec965280a073311c339e571cd5de778b9975026cfcbe79f2b1cdcb1e15317ee
ENV LANG=C.UTF-8 LC_ALL=C.UTF-8 TZ=UTC DEBIAN_FRONTEND=noninteractive \
    ANDROID_HOME=/sdk ANDROID_SDK_ROOT=/sdk PATH=/opt/cmdline-tools/bin:$PATH

# Paquets figés à la date SNAPSHOT : la même commande donne les mêmes versions dans un an.
# snapshot.ubuntu.com répond parfois 502/503 : chaque fichier est redemandé jusqu'à 10 fois.
RUN printf 'Acquire::Retries "10";\nAcquire::http::Timeout "120";\nAcquire::https::Timeout "120";\n' > /etc/apt/apt.conf.d/80-essais \
 && apt-get update --snapshot "$SNAPSHOT" \
 && apt-get install -y --no-install-recommends --snapshot "$SNAPSHOT" \
      git curl ca-certificates unzip xz-utils zip perl make cmake ninja-build python3 python3-pip \
      build-essential file python3-click meson nasm \
 && rm -rf /var/lib/apt/lists/*

# Outils de comparaison (vérification par empreinte) : apksigcopier 1.1.1 ; sa seule dépendance,
# click, vient des paquets Ubuntu figés ci-dessus (--no-deps : pip n'installe rien d'autre).
RUN printf 'apksigcopier==1.1.1 --hash=sha256:0834bb7d6f3607bb0994cf8cd2e26b8f0c9d481e13b75872e0fa9cec052e519b\n' > /tmp/req.txt \
 && python3 -m pip install --no-cache-dir --break-system-packages --require-hashes --no-deps -r /tmp/req.txt && rm /tmp/req.txt

# cmdline-tools d'Android (sdkmanager) : somme sha256 vérifiée (affichée dans le journal).
RUN curl -fsSL --retry 5 -o /tmp/outils.zip "https://dl.google.com/android/repository/commandlinetools-linux-${CMDLINE_TOOLS}_latest.zip" \
 && somme=$(sha256sum /tmp/outils.zip | cut -d' ' -f1) && echo "cmdline-tools ${CMDLINE_TOOLS} : sha256 $somme" \
 && { [ -z "$CMDLINE_TOOLS_SHA256" ] || [ "$somme" = "$CMDLINE_TOOLS_SHA256" ] || { echo "Somme fausse" >&2; exit 1; }; } \
 && unzip -q /tmp/outils.zip -d /opt && rm /tmp/outils.zip

# Rust : rustup-init 1.29.4 vérifié par sha256, puis la chaîne 1.101.0 (native/tunnels/rust-toolchain.toml)
# et les cibles Android ; installés pour tous les utilisateurs (la compilation tourne sous l'utilisateur courant).
ARG RUSTUP=1.29.4
ARG RUSTUP_SHA256=dd881cd289f588cae10e098b675fe77e2dc66cba7246a2ef2381f33a0f363c13
ARG RUST=1.101.0
ENV RUSTUP_HOME=/opt/rustup CARGO_HOME=/opt/cargo PATH=/opt/cargo/bin:$PATH
RUN curl -fsSL --retry 5 -o /tmp/rustup-init "https://static.rust-lang.org/rustup/archive/${RUSTUP}/x86_64-unknown-linux-gnu/rustup-init" \
 && echo "${RUSTUP_SHA256}  /tmp/rustup-init" | sha256sum -c - \
 && chmod +x /tmp/rustup-init && /tmp/rustup-init -y --no-modify-path --profile minimal --default-toolchain "$RUST" \
      --target aarch64-linux-android,armv7-linux-androideabi,x86_64-linux-android \
 && rm /tmp/rustup-init && chmod -R a+rwX /opt/rustup /opt/cargo

# Liste des dossiers toujours triée par nom (#332) : l'ordre rendu par le système de fichiers
# change d'une machine à l'autre, et les règles R8 d'une même bibliothèque arrivaient alors dans
# un autre ordre. tri-dossiers.c est compilé ici et chargé par LD_PRELOAD dans les programmes de
# l'image (le JDK, Python, Rust, CMake, make, ls ; pas les programmes liés statiquement).
COPY tri-dossiers.c /opt/partage/tri-dossiers.c
RUN gcc -O2 -Wall -Wextra -Werror -shared -fPIC -o /opt/partage/libtri-dossiers.so /opt/partage/tri-dossiers.c -ldl -lpthread \
 && mkdir -p /tmp/essai-tri && touch /tmp/essai-tri/b /tmp/essai-tri/a /tmp/essai-tri/c \
 && test "$(LD_PRELOAD=/opt/partage/libtri-dossiers.so ls -f /tmp/essai-tri | tr '\n' ' ')" = ". .. a b c " \
 && rm -rf /tmp/essai-tri
ENV LD_PRELOAD=/opt/partage/libtri-dossiers.so

WORKDIR /src
