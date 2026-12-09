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
package fr.lillite.partage.rar

import android.app.Activity
import android.os.Bundle
import android.widget.ScrollView
import android.widget.TextView

/** What this extension is, and UnRAR's licence, which has to travel with it. */
class AboutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val licence = runCatching { assets.open("licence-unrar.txt").bufferedReader().use { it.readText() } }.getOrDefault("")
        val version = runCatching { UnrarNative.version() }.getOrDefault("?")
        val text = TextView(this).apply {
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            setTextIsSelectable(true)
            text = buildString {
                append("Extension RAR de Partage P2P\n\n")
                append("Elle ouvre les archives RAR (RAR 1.5 à RAR 7), y compris protégées par un mot de passe, ")
                append("pour Partage P2P seulement. Elle n'a pas accès à Internet ni à tes fichiers : elle ne lit que ")
                append("les archives que l'appli lui confie et n'écrit que dans les fichiers que l'appli a créés.\n\n")
                append("Elle utilise UnRAR ").append(version).append(", d'Alexander Roshal (RARLAB), sous sa propre licence ")
                append("reproduite ci-dessous. Le reste du code de l'extension est sous licence Apache-2.0.\n\n")
                append(licence)
            }
        }
        setContentView(ScrollView(this).apply { addView(text) })
    }
}
