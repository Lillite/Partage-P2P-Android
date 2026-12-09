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

/** The native RAR driver (src/main/cpp): UnRAR, steered entry by entry through [Sink]. */
object UnrarNative {
    init {
        System.loadLibrary("partage_unrar")
    }

    /** Called from the native side, on the extracting thread. */
    interface Sink {
        /** A writable file descriptor for this entry, -1 to skip it, -2 to stop everything. */
        fun begin(name: String, size: Long, flags: Int): Int

        /** Bytes the entry just accepted may take at most. */
        fun budget(): Long

        /** Bytes written so far; false cancels. */
        fun progress(total: Long): Boolean

        /** The entry is over (a RarContract.RESULT_ code): close its descriptor. */
        fun finished(code: Int)

        /** Whether the archive may allocate a dictionary of this size. */
        fun allowDictionary(bytes: Long): Boolean
    }

    /**
     * Extracts the archive whose first volume is [path]. [password] is copied by the native side,
     * which wipes its copy; the caller wipes this array. Returns (result, files, bytes).
     */
    external fun extract(path: String, password: CharArray?, sink: Sink): LongArray

    /** « 7.3.2 (DLL 9) »: the UnRAR source this was built from. */
    external fun version(): String
}
