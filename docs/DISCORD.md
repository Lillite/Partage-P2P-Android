# Serveur Discord du projet : guide du mainteneur

*English version: [DISCORD.en.md](DISCORD.en.md).*

Le serveur Discord est créé et modéré par le mainteneur, centré sur le développement de l'appli. Ce guide donne chaque étape, dans l'ordre ; tout le reste (règles, robot, site, lien dans l'appli) est déjà prêt dans le dépôt. Exigences SI-56 à SI-64 de [ORIGINES.md](ORIGINES.md#si). Les règles publiques sont dans [COMMUNAUTE.md](COMMUNAUTE.md).

Les noms des menus sont ceux de l'appli Discord pour ordinateur ou navigateur, en français ; ils changent parfois de place, la fonction reste la même.

## 1. Créer le serveur

1. Dans Discord, le bouton « + » en bas de la liste des serveurs, puis « Créer le mien », « Pour un club ou une communauté ».
2. Nom : « Partage P2P ». Icône : le fichier [site/icone.svg](../site/icone.svg) exporté en PNG, ou l'image d'aperçu `site/apercu.png`.

## 2. Activer les fonctions Communauté

Paramètres du serveur › « Activer la Communauté » › « Commencer ». L'assistant demande :

- une adresse mail vérifiée sur les comptes de l'équipe de modération ;
- le **niveau de vérification** : choisir « Moyen » (compte Discord de plus de 5 minutes) ou « Élevé » (membre du serveur depuis plus de 10 minutes avant de parler) ;
- le **filtre de contenu explicite** : « Analyser les messages de tous les membres » ;
- le salon des règles : « règles » (créé à l'étape 3) ; le salon des mises à jour de Discord : « journal-modération ».

## 3. Salons (SI-57)

| Catégorie | Salon | Usage | Qui écrit |
|---|---|---|---|
| Accueil | règles | Règles FR et EN (texte de [COMMUNAUTE.md](COMMUNAUTE.md) puis de [COMMUNAUTE.en.md](COMMUNAUTE.en.md)) | Mainteneur |
| Accueil | annonces | Nouvelles versions, postées par le robot (salon d'annonces) | Robot |
| Accueil | bienvenue | Présentation du projet et liens : site, dépôt, Discussions, formulaires | Mainteneur |
| Développement | général-dev | Code et architecture | Tous |
| Développement | compiler-et-tester | Compiler, lancer les tests, la CI ([ROBOTS.md](ROBOTS.md)) | Tous |
| Développement | bittorrent, emule, i2p | Un salon par réseau | Tous |
| Développement | interface | Écrans, ergonomie, accessibilité | Tous |
| Développement | traduction | Traductions de l'appli et de la doc | Tous |
| Retours | bugs | Première aide, puis ticket GitHub (formulaire) | Tous |
| Retours | idées | Propositions, puis ticket ou Discussion | Tous |
| Robots | robots-github | PR fusionnées, tickets, régressions des tableaux | Robot |
| English | english | Discussion in English | Tous |
| Modération (privée) | journal-modération | Alertes AutoMod et actions de modération | Modération |
| Vocal | réunion-dev | Réunions ponctuelles | Tous |

Pour « règles », « annonces » et « robots-github » : Modifier le salon › Permissions › rôle `@everyone` › « Envoyer des messages » refusé. Pour « journal-modération » : salon privé, visible seulement par Mainteneur et Modération. « annonces » peut être un salon d'annonces (type « Annonces ») que d'autres serveurs suivent ; dans ce cas, un message du robot n'y est transmis aux abonnés qu'après un clic sur « Publier » sous le message. Un salon texte ordinaire convient aussi.

## 4. Rôles (SI-58)

Paramètres du serveur › Rôles, dans cet ordre (du plus haut au plus bas) :

| Rôle | Droits particuliers |
|---|---|
| Mainteneur | Administrateur |
| Modération | Gérer les messages (supprimer ; épingler aussi tant que Discord range l'épinglage dans cette permission), « Épingler des messages » si cette permission apparaît dans la liste, Exclure temporairement (sourdine), Expulser, Bannir, Voir le journal des audits |
| Contributeur | aucun droit de modération ; couleur visible |
| Traduction | aucun droit de modération |
| Testeur | aucun droit de modération |
| Robot | aucun droit ; pour une application ajoutée plus tard (un webhook n'a pas de rôle) |

Seuls Mainteneur et Modération peuvent épingler, mettre en sourdine ou exclure : vérifier que `@everyone` et les autres rôles n'ont ni « Gérer les messages » ni « Épingler des messages » (si elle existe), ni « Exclure temporairement », « Expulser », « Bannir », ni « Mentionner @everyone, @here et tous les rôles ».

## 5. AutoMod (SI-60)

Paramètres du serveur › AutoMod. Activer d'abord les règles proposées par Discord (spam de mentions, spam, mots signalés). Puis deux règles « Mots-clés personnalisés » :

1. Dans un terminal, à la racine du dépôt : `python3 .github/scripts/discord.py automod`. La commande affiche les expressions de la règle 1 et la liste des mots-clés de la règle 2 ; rien n'est publié ni envoyé.
2. **Règle « Liens de partage et clés »** : coller les expressions régulières (champ « Expressions régulières ») : liens magnet, liens ed2k, passkeys dans un texte ou une adresse d'annonce, invitations vers d'autres serveurs. Dans « Autoriser », ajouter les trois formes de l'invitation du serveur lui-même (étape 6) pour qu'elle reste permise : `discord.gg/CODE`, `discord.com/invite/CODE` et `discordapp.com/invite/CODE`. Réponses : « Bloquer le message » (avec le message : « Liens de partage, clés et invitations sont interdits, voir #règles ») et « Envoyer une alerte » dans « journal-modération ».
3. **Règle « Trackers privés »** : coller la liste de mots-clés telle quelle : domaines des trackers privés connus de l'appli, plus les noms que vous voulez bloquer. Ces noms se saisissent dans un fichier à vous, hors du dépôt, un par ligne, passé à la commande : `python3 .github/scripts/discord.py automod --noms ~/noms-trackers.txt`. La sortie de la commande n'est recopiée nulle part ailleurs que dans AutoMod (ni dans un salon, ni dans un fichier du dépôt). Mêmes réponses : bloquer le message et alerter « journal-modération ».
4. Exemptions : rôles Mainteneur et Modération, salon « journal-modération ».

Discord accepte au plus 10 expressions de 260 caractères et 1 000 mots-clés par règle ; la commande respecte ces limites (une règle de plus si la liste dépasse 1 000).

## 6. Invitation permanente et widget

1. Clic droit sur « bienvenue » › « Inviter des gens » › « Modifier le lien d'invitation » : expiration « Jamais », utilisations « Aucune limite ». Garder l'adresse (`https://discord.gg/…`).
2. Paramètres du serveur › Widget : activer « Activer le widget du serveur », salon d'invitation « bienvenue ». Copier l'« ID du serveur ».
3. Sur GitHub : Settings › Secrets and variables › Actions › onglet **Variables** › « New repository variable » :
   - `SITE_DISCORD_INVITATION` = l'adresse de l'invitation ;
   - `SITE_DISCORD_ID` = l'ID du serveur.

   Ce sont des valeurs publiques (elles s'affichent sur le site). À la publication suivante (une heure au plus), la page Communauté montre le bouton d'invitation et le widget, chargé seulement au clic du visiteur ([SITE.md](SITE.md)).

## 7. Webhooks du robot (SI-61 à SI-63)

1. Modifier le salon « annonces » › Intégrations › Webhooks › « Nouveau webhook ». Nom « Partage P2P ». « Copier l'URL du webhook ».
2. Sur GitHub : Settings › Secrets and variables › Actions › onglet **Secrets** › « New repository secret » : `DISCORD_WEBHOOK_ANNONCES` = cette adresse.
3. Même chose pour le salon « robots-github » : secret `DISCORD_WEBHOOK_ROBOTS`.
4. Facultatif : secret `DISCORD_NOMS_AUTOMOD`, avec les mêmes noms que le fichier passé à `--noms` (étape 5), séparés par des virgules. Le robot refuse alors aussi un titre qui contient l'un de ces noms. Sans ce secret, il applique les motifs et les domaines de l'appli, pas ces noms.

L'adresse d'un webhook permet d'écrire dans le salon : elle ne va que dans les secrets, jamais dans un message ni un fichier. Si elle fuit, la supprimer dans Discord et en créer une autre.

Ensuite le robot [`discord.yml`](../.github/workflows/discord.yml) annonce chaque release dans « annonces » (après la compilation de `main` qui l'a publiée, à la publication d'une version finale, ou dès sa publication si elle est faite à la main) (français puis anglais, lien, empreintes SHA-256 des APK) et poste dans « robots-github » les PR fusionnées, les nouveaux tickets et les régressions des tableaux de la nuit (case d'interopérabilité qui passait et qui échoue, compilation qui n'est plus reproductible). Ses messages n'ont aucune mention (personne n'est notifié), ni aperçu de lien, et passent par les contrôles de confidentialité et de données personnelles avant l'envoi : un message refusé n'est pas envoyé. AutoMod ne relit pas les messages d'un webhook : le robot applique donc lui-même ces règles (motifs, domaines, et les noms du secret facultatif `DISCORD_NOMS_AUTOMOD`) et n'envoie pas un titre qui les enfreint ; une PR refusée n'empêche pas l'annonce des autres ; le balisage Discord et les adresses écrites dans un titre sont neutralisés. Sans les secrets, il ne fait rien et le dit dans son résumé. Essai : Actions › Discord › Run workflow (le message est affiché sans être envoyé ; cocher « Envoyer vraiment » pour l'envoyer).

## 8. Après la création

- Épingler dans « bienvenue » : le site, le dépôt, les Discussions, les formulaires de tickets.
- Paramètres du serveur › Écran d'accueil (Communauté) : renvoyer vers « règles » et « bienvenue ».
- Dans l'appli, Réglages › Application › « Communauté » ouvre la page Communauté du site, d'où l'invitation est accessible (SI-64).
