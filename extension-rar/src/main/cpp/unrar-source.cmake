# Source officielle d'UnRAR (RARLAB), téléchargée à la compilation et jamais copiée dans le dépôt.
# Le robot veille-natif.yml signale chaque nouvelle version publiée sur https://www.rarlab.com/rar_add.htm.
#
# Empreinte SHA-256 acceptée pour cette version, relevée chez deux empaqueteurs indépendants qui concordent :
#  - Termux, packages/unrar/build.sh : d4221a21…c970
#  - MSYS2, mingw-w64-unrar/PKGBUILD : d4221a21…c970
# (NixOS, pkgs/by-name/un/unrar/package.nix, donne une autre empreinte, cccbb1fb…92f1, sans seconde source :
# RARLAB republie parfois une même version sous le même nom de fichier ; elle n'est pas acceptée tant
# qu'aucune autre source ne la confirme.)
# Si le fichier téléchargé n'a aucune de ces empreintes, la compilation s'arrête et affiche la sienne :
# on ne l'ajoute qu'après l'avoir recoupée avec une autre source.
set(UNRAR_VERSION "7.3.3")
set(UNRAR_URL "https://www.rarlab.com/rar/unrarsrc-${UNRAR_VERSION}.tar.gz")
set(UNRAR_SHA256
    "d4221a218c58be33154e0aba4249b6f5eb022e9f72fa7ba3d61906f63be8c970"
)
