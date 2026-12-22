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
package fr.lillite.partage.python

import android.app.Activity
import android.os.Bundle
import android.widget.ScrollView
import android.widget.TextView

/** What this extension is, and the licences of Python and Chaquopy, which travel with it. */
class AboutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fun asset(name: String) = runCatching { assets.open(name).bufferedReader().use { it.readText() } }.getOrDefault("")
        val text = TextView(this).apply {
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            setTextIsSelectable(true)
            text = buildString {
                append(getString(R.string.about_intro)).append("\n\n")
                append(getString(R.string.about_licences)).append("\n\n")
                append("Chaquopy\n\n").append(asset("licence-chaquopy.txt")).append("\n\n")
                append("Python\n\n").append(asset("licence-python.txt"))
            }
        }
        setContentView(ScrollView(this).apply { addView(text) })
    }
}
