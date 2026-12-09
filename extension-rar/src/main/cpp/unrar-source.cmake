# Source officielle d'UnRAR (RARLAB), téléchargée à la compilation et jamais copiée dans le dépôt.
# Le robot veille-natif.yml signale chaque nouvelle version publiée sur https://www.rarlab.com/rar_add.htm.
#
# Empreintes SHA-256 acceptées pour cette version, relevées chez des empaqueteurs indépendants
# (RARLAB a déjà republié une même version sous le même nom de fichier, d'où deux empreintes) :
#  - MacPorts, archivers/unrar/Portfile : f61a1160…14f99
#  - NixOS, pkgs/by-name/un/unrar/package.nix (sha256-zaeQ+w9T…BDE= en base64) : cda790fb…30431
# Si le fichier téléchargé n'a aucune de ces empreintes, la compilation s'arrête et affiche la sienne :
# on ne l'ajoute qu'après l'avoir recoupée avec une autre source.
set(UNRAR_VERSION "7.3.2")
set(UNRAR_URL "https://www.rarlab.com/rar/unrarsrc-${UNRAR_VERSION}.tar.gz")
set(UNRAR_SHA256
    "f61a1160d6e2ebbda2ad353c8e82f62ab4312f97fde23c6c2c982d25e0014f99"
    "cda790fb0f53f79c71e460e5b936917fda27ab2c9b88c617b5caebfbe8b30431"
)
