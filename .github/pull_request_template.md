## Ce qui change

<!-- En quelques phrases simples : ce que l'utilisateur voit de nouveau, ou ce qui est corrigé.
     What changes, in a few plain sentences. Cahier des charges ou ticket lié : lien. -->

## Comment c'est vérifié

<!-- Tests ajoutés ou lancés, essai sur l'émulateur ou le téléphone, contrôles de la CI.
     Un vrai test automatique par comportement ; les lignes de pure documentation sont vérifiées
     par les robots de documentation. Tableau attendu (une ligne par ligne du cahier) :

| Ligne du cahier | Test ou contrôle | Résultat |
|---|---|---|
| XX-1 | `MonTest.leComportement` | vert |
-->

## Captures d'écran

<!-- Écran modifié : captures claires et sombres produites par la CI (artefact des tests Android),
     ou « aucun écran modifié ». Screens changed: light and dark CI screenshots, or "none". -->

## Documentation mise à jour

<!-- Cocher ce qui s'applique ; les contrôles de origines.yml bloquent la plupart des oublis, releases.py
     prévient pour nouveautes-en.txt (docs/README.md, « Règles de mise à jour »). Tick what applies. -->

- [ ] Nouvelle fonction ou fonction changée : sa ligne dans `docs/origines/<FAMILLE>.md`, le fichier de sa famille d'ORIGINES (identifiant, origine, statut)
- [ ] Dépendance, action GitHub, outil ou image ajouté ou mis à jour : `docs/PROJETS.md`
- [ ] Correctif natif : `docs/CORRECTIFS.md` ; extension de protocole : `docs/specs/`
- [ ] Nouveau réglage : `python3 .github/scripts/reglages.py --ecrire` lancé
- [ ] Nouveau robot : sa ligne dans `docs/ROBOTS.md` et `docs/ROBOTS.en.md`
- [ ] Nouveau document dans `docs/` : sa version anglaise `.en.md`, liée dans les deux sens
- [ ] Changement visible : son propre fichier `app/src/main/assets/nouveautes/fr/AAAA-MM-JJ-sujet.txt` (sujet : a-z, 0-9, -) et son jumeau anglais du même nom dans `nouveautes/en/` (première ligne `## AAAA-MM-JJ`, puis `# titre` et ses lignes), plutôt qu'une section ajoutée à `nouveautes.txt` : deux PR ne s'y croisent jamais (pas de conflit). Visible change: its own file in `nouveautes/fr/` and its English twin in `nouveautes/en/`.

## Règles (obligatoire)

<!-- Les trois cases sont vérifiées à la relecture ; une PR qui ne peut pas les cocher n'est pas fusionnée.
     The three boxes are checked at review; a PR that cannot tick them is not merged. -->

- [ ] Cette contribution ne contient aucune fonction de triche, d'usurpation ni rien qui nuise à un réseau ou à une communauté ([docs/INTERDITS.md](https://github.com/Lillite/Partage-P2P-Android/blob/main/docs/INTERDITS.md)). Une telle proposition conduit au blocage définitif de son auteur. / This contribution contains no cheating, no impersonation and nothing that harms a network or a community; proposing one leads to a permanent block.
- [ ] Rien n'est retiré ni remplacé par une version plus pauvre (un renommage est justifié ci-dessus). / Nothing is removed or replaced by a poorer version.
- [ ] Aucun nom, domaine, capture ni exemple de tracker privé ou de communauté discrète, aucune passkey, adresse IP, pseudo ni donnée personnelle réels, ni dans le code, ni dans les commits, ni dans ce texte. / No private tracker or discreet community named, no real passkey, IP address, nickname or personal data anywhere.

## À savoir

<!-- Points d'attention, limites, suite prévue. Rien ? Laisser vide. -->
