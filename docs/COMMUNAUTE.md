# Règles de la communauté

*English version: [COMMUNAUTE.en.md](COMMUNAUTE.en.md).*

Ces règles valent pour le serveur Discord du projet, les Discussions GitHub, les tickets et les commentaires du site. Elles sont reprises telles quelles dans le salon « règles » du serveur Discord ([DISCORD.md](DISCORD.md)), et résumées sur la page Communauté du site avec un lien vers ce document. Exigence SI-59 de [ORIGINES.md](ORIGINES.md#si).

## Le sujet

On parle du développement de Partage P2P : le code, l'architecture, les tests, l'interface, la traduction, la documentation, les bugs et les idées. Le serveur n'est pas un lieu d'échange de fichiers.

## Ce qui est interdit

1. Aucun lien vers un contenu protégé, aucune demande de contenu protégé (films, séries, musique, jeux, logiciels, livres…), sous quelque forme que ce soit : lien magnet, lien ed2k, fichier .torrent, nom de fichier à chercher.
2. Aucun nom, domaine, capture ni exemple de tracker privé ou de communauté discrète. On parle de « trackers privés » en général.
3. Aucune passkey, aucun identifiant ni mot de passe, aucune adresse IP, aucune donnée personnelle (la vôtre ou celle d'un autre). Dans un journal ou une capture partagés pour un bug, masquez-les d'abord : le journal de l'appli masque déjà les secrets connus, vérifiez quand même.
4. Pour les tests, seulement des fichiers libres : distributions Linux, logiciels libres, œuvres du domaine public ou sous licence libre.
5. Aucune invitation vers un autre serveur, aucune publicité, aucun message en masse.
6. Respect de chacun : aucune insulte, aucun harcèlement, aucune discrimination. Les débuts sont bienvenus : chacun a commencé un jour.

## Où poster

- Un bug : décrivez-le dans le salon « bugs » pour une première aide, puis ouvrez un ticket avec le [formulaire de bug](https://github.com/Lillite/Partage-P2P-Android/issues/new/choose) (le journal de l'appli aide beaucoup : Réglages › Centre de santé › Journal, plantages et rapports).
- Une idée : le salon « idées », puis un ticket ou une Discussion GitHub, où l'historique est gardé.
- Une faille de sécurité : jamais en public. Utilisez [le signalement privé de GitHub](https://github.com/Lillite/Partage-P2P-Android/security/advisories/new) ([SECURITE.md](SECURITE.md)).
- En anglais : le salon « english ».

## Modération

La modération est faite par le mainteneur et l'équipe de modération. Les sanctions sont graduées : rappel de la règle, sourdine de 24 heures, exclusion. Un message qui enfreint les points 1 à 3 est supprimé tout de suite, souvent par le filtre automatique du serveur. En cas de doute, demandez avant de poster.

GitHub Discussions reste le lieu de référence du projet : ce qui est décidé sur Discord est reporté dans un ticket ou une Discussion.

## Réglages du mainteneur (une fois)

Ces réglages du dépôt ne se font que depuis la page GitHub du mainteneur (les robots n'y ont pas
accès). Tout le reste est déjà dans le dépôt.

1. **Activer les Discussions** : Settings › General › Features › cocher « Discussions ». GitHub
   crée alors ses catégories d'office ; les formulaires de [.github/DISCUSSION_TEMPLATE/](../.github/DISCUSSION_TEMPLATE/)
   s'appliquent d'eux-mêmes à quatre d'entre elles, par leur identifiant :

   | Catégorie (identifiant) | Format | Usage | Formulaire |
   |---|---|---|---|
   | Announcements (`announcements`) | annonce, seul le mainteneur publie | versions, changements importants | aucun |
   | Q&A (`q-a`) | question / réponse, une réponse peut être marquée | aide sur l'appli, un réglage, un réseau | `q-a.yml` |
   | Ideas (`ideas`) | discussion ouverte | idées avant un ticket « Idée » | `ideas.yml` |
   | General (`general`) | discussion ouverte | développement : code, tests, interface, traduction, documentation | `general.yml` |
   | Show and tell (`show-and-tell`) | discussion ouverte | configurations, automatisations, mesures | `show-and-tell.yml` |
   | Polls (`polls`) | sondage | choix soumis à la communauté | aucun (GitHub n'en accepte pas) |

   Ne pas renommer ces catégories : l'identifiant suivrait le nouveau nom et le formulaire ne
   s'appliquerait plus. Les descriptions peuvent être changées librement. Les commentaires du site
   (Giscus, [SITE.md](SITE.md)) utilisent aussi les Discussions.
2. **Soutien financier (facultatif)** : ouvrir un compte sur une plateforme (GitHub Sponsors,
   Liberapay, Open Collective, Ko-fi), retirer le « # » de sa ligne dans
   [.github/FUNDING.yml](../.github/FUNDING.yml) avec son identifiant, puis cocher Settings ›
   General › Features › « Sponsorships ». Le bouton « Sponsor » du dépôt et le lien de la page
   Communauté du site apparaissent alors. Tant qu'aucune ligne n'est active, rien
   ne s'affiche.
3. **Traduction sur Weblate (facultatif)** : étapes dans [TRADUIRE.md](TRADUIRE.md).
4. **Badge OpenSSF Best Practices (facultatif)** : réponses préparées dans [OPENSSF.md](OPENSSF.md).
5. **Serveur Discord** : guide pas à pas dans [DISCORD.md](DISCORD.md).
