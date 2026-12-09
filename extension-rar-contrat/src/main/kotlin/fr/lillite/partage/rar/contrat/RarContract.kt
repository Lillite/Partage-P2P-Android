/*
 * Copyright 2026 The Partage P2P authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package fr.lillite.partage.rar.contrat

/**
 * The whole conversation between Partage P2P and the RAR extension, a separate app.
 *
 * The app binds [ACTION] in [PACKAGE] (a bound service protected by [PERMISSION], a signature
 * permission both apps declare) and talks with android.os.Messenger messages:
 *
 * 1. app → extension [MSG_EXTRACT]: [KEY_VOLUMES] (read-only file descriptors of the first volume and
 *    of the following ones), [KEY_NAMES] (their file names, so that the extension finds the next
 *    volume by its usual name), [KEY_PASSWORD] (char array, optional), [KEY_MAX_DICT] (bytes the app
 *    lets the extension allocate for a dictionary).
 * 2. extension → app [MSG_ENTRY] for each entry, in archive order: [KEY_NAME] (path inside the
 *    archive, as stored), [KEY_SIZE], [KEY_FLAGS] ([FLAG_DIR], [FLAG_ENCRYPTED], [FLAG_LINK]).
 * 3. app → extension [MSG_TARGET]: [KEY_TARGET] (a writable file descriptor of a file the app
 *    created and checked, absent to skip the entry) and [KEY_BUDGET] (bytes it may write there at
 *    most). [KEY_ABORT] true stops everything.
 * 4. extension → app [MSG_PROGRESS] ([KEY_BYTES]), then [MSG_DONE] with [KEY_RESULT] (a RESULT_
 *    code), [KEY_FILES] and [KEY_BYTES].
 *
 * The extension never chooses where a file goes: the app creates every file itself, inside the
 * folder it picked, and refuses « .. », absolute paths and links. The password only lives in
 * memory, is wiped after use and is never written to any log.
 */
object RarContract {
    const val PACKAGE = "fr.lillite.partage.rar"
    const val ACTION = "fr.lillite.partage.rar.EXTRAIRE"
    const val PERMISSION = "fr.lillite.partage.permission.EXTENSION_RAR"

    /** Raised only when a message changes in a way an older side cannot read. */
    const val PROTOCOL = 1

    const val MSG_EXTRACT = 1
    const val MSG_ENTRY = 2
    const val MSG_TARGET = 3
    const val MSG_PROGRESS = 4
    const val MSG_DONE = 5
    const val MSG_CANCEL = 6
    const val MSG_HELLO = 7

    const val KEY_PROTOCOL = "protocole"
    const val KEY_UNRAR_VERSION = "version-unrar"
    const val KEY_VOLUMES = "volumes"
    const val KEY_NAMES = "noms"
    const val KEY_PASSWORD = "mot-de-passe"
    const val KEY_MAX_DICT = "dictionnaire-max"
    const val KEY_NAME = "nom"
    const val KEY_SIZE = "taille"
    const val KEY_FLAGS = "drapeaux"
    const val KEY_TARGET = "cible"
    const val KEY_BUDGET = "budget"
    const val KEY_ABORT = "arreter"
    const val KEY_BYTES = "octets"
    const val KEY_FILES = "fichiers"
    const val KEY_RESULT = "resultat"

    const val FLAG_DIR = 1
    const val FLAG_ENCRYPTED = 2
    const val FLAG_LINK = 4

    // Same numbers as the native side (partage_unrar.hpp).
    const val RESULT_OK = 0
    const val RESULT_NEEDS_PASSWORD = 1
    const val RESULT_BAD_PASSWORD = 2
    const val RESULT_MISSING_VOLUME = 3
    const val RESULT_BAD_DATA = 4
    const val RESULT_UNKNOWN_FORMAT = 5
    const val RESULT_OPEN_FAILED = 6
    const val RESULT_CANCELLED = 7
    const val RESULT_WRITE_FAILED = 8
    const val RESULT_TOO_BIG = 9
    const val RESULT_NO_MEMORY = 10
    const val RESULT_DICT_TOO_LARGE = 11
    const val RESULT_BAD_DATA_OR_PASSWORD = 12
    const val RESULT_REFUSED = 13
    const val RESULT_OTHER = 99

    /** What a result means, in plain French, for the app's screens. */
    fun describe(result: Int): String = when (result) {
        RESULT_OK -> "extrait"
        RESULT_NEEDS_PASSWORD -> "l'archive est protégée par un mot de passe"
        RESULT_BAD_PASSWORD -> "mot de passe incorrect"
        RESULT_MISSING_VOLUME -> "il manque une partie de l'archive (partie suivante introuvable)"
        RESULT_BAD_DATA -> "l'archive est abîmée (contrôle d'intégrité en échec)"
        RESULT_UNKNOWN_FORMAT -> "ce n'est pas une archive RAR lisible"
        RESULT_OPEN_FAILED -> "l'archive n'a pas pu être lue"
        RESULT_CANCELLED -> "extraction annulée"
        RESULT_WRITE_FAILED -> "écriture impossible (espace plein ?)"
        RESULT_TOO_BIG -> "le contenu dépasse la place disponible ou la taille annoncée"
        RESULT_NO_MEMORY -> "pas assez de mémoire"
        RESULT_DICT_TOO_LARGE -> "l'archive demande plus de mémoire que le téléphone ne peut en donner"
        RESULT_BAD_DATA_OR_PASSWORD -> "mot de passe incorrect, ou archive abîmée"
        RESULT_REFUSED -> "l'extension refuse cette appli (clé de signature différente)"
        RESULT_OTHER -> "erreur inattendue dans l'extension RAR"
        else -> "erreur inconnue ($result)"
    }
}
