# Extension RAR de Partage P2P

Petite appli Android séparée qui ouvre les archives RAR pour Partage P2P : RAR 1.5 à RAR 7, archives en plusieurs parties (`.part1.rar`, `.r00`…), et archives protégées par un mot de passe, y compris quand les noms de fichiers sont chiffrés.

## Pourquoi une appli à part

Elle utilise **UnRAR** d'Alexander Roshal (RARLAB). Sa licence permet de s'en servir gratuitement dans n'importe quel logiciel pour ouvrir des archives RAR, mais elle ajoute des restrictions : interdiction de s'en servir pour créer des archives RAR ou pour reproduire leur compression. Ces restrictions la rendent incompatible avec la GPL-3 de Partage P2P. Voir `src/main/assets/licence-unrar.txt`.

Les deux applis restent donc séparées :

- **Aucun code en commun.** L'extension ne contient aucune ligne de l'appli, et l'appli ne dépend pas de ce module. La seule chose partagée est `:extension-rar-contrat`, sous licence Apache-2.0 : des noms de messages et des codes de résultat.
- **Deux APK distincts.** Les deux applis communiquent par un service Android lié (`android.os.Messenger`), avec des messages simples : « voici l'archive, voici le mot de passe », « voici le fichier où écrire cette entrée ». La FAQ de la GPL considère que des programmes séparés qui communiquent ainsi restent des programmes séparés.
- **Licences.** Notre code dans ce dossier est sous Apache-2.0 (`LICENSE`). UnRAR garde sa licence. Sa source n'est ni copiée ni modifiée ici : elle est téléchargée depuis rarlab.com à la compilation et vérifiée par son empreinte SHA-256 (`src/main/cpp/unrar-source.cmake`).
- **F-Droid.** L'extension ne peut pas y figurer, car UnRAR n'y est pas accepté. L'appli principale reste admissible.

## Sécurité

- **Appelants acceptés.** Le service ne répond qu'à une appli signée par la même clé. Cette clé est vérifiée deux fois : par la permission `signature`, déclarée par les deux applis, puis à chaque message.
- **Accès limités.** L'extension n'a pas accès à Internet. Elle ne lit que les archives que l'appli lui confie, sous forme de descripteurs de fichiers.
- **Emplacement des fichiers.** L'extension ne choisit jamais où écrire. Pour chaque entrée, l'appli crée elle-même le fichier, en refusant `..`, les chemins absolus et les liens. Elle donne ensuite à l'extension ce fichier seul et le nombre d'octets maximum qu'elle peut y écrire (place libre, protection contre les bombes de décompression).
- **Mot de passe.** Il ne vit qu'en mémoire. Il est effacé après usage dans l'appli, dans l'extension et dans le code natif, et n'est jamais écrit dans un journal.

## Compilation et tests

- **Compilation.** `./gradlew :extension-rar:assembleDebug` compile UnRAR et notre pilote (`src/main/cpp`) pour arm64-v8a, armeabi-v7a et x86_64. La compilation demande Internet la première fois, pour télécharger UnRAR.
- **Tests natifs sur PC.** Ils s'exécutent ainsi :

  ```
  cmake -S extension-rar/src/main/cpp -B /tmp/unrar -DPARTAGE_HOST_TESTS=ON
  cmake --build /tmp/unrar
  ctest --test-dir /tmp/unrar --output-on-failure
  ```

  Ils utilisent des archives de la suite de tests de libarchive (`tests/archives`, licence BSD) : mots de passe bons, mauvais et absents, noms chiffrés, archives en plusieurs parties, partie manquante, liens, limites et archives abîmées.
- **CI.** `build.yml` lance ces tests, construit l'APK, le signe avec la clé de l'appli et le publie dans chaque release sous le nom `ExtensionRAR-<version>.apk`.
- **Veille des versions.** `veille-natif.yml` signale chaque nouvelle version d'UnRAR, ainsi qu'un changement d'empreinte de la version utilisée.
