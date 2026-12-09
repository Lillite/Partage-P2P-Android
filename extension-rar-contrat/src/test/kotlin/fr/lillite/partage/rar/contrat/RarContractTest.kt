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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RarContractTest {
    private fun constants(prefix: String): Map<String, Int> =
        RarContract::class.java.declaredFields.filter { it.name.startsWith(prefix) && it.type == Int::class.javaPrimitiveType }
            .associate { it.name.removePrefix(prefix) to it.getInt(null) }

    /** The Kotlin codes and the native ones (partage_unrar.hpp) must never drift apart. */
    @Test fun resultCodesMatchTheNativeSide() {
        val header = File("../extension-rar/src/main/cpp/partage_unrar.hpp").readText()
        val native = Regex("^\\s*([A-Z_]+) = (\\d+),", RegexOption.MULTILINE).findAll(header)
            .associate { it.groupValues[1] to it.groupValues[2].toInt() }
        val kotlin = constants("RESULT_") - "REFUSED" // decided by the service, never by the native side
        assertEquals(kotlin, native)
        val flags = Regex("FLAG_([A-Z]+) = (\\d+)").findAll(header).associate { it.groupValues[1] to it.groupValues[2].toInt() }
        assertEquals(constants("FLAG_"), flags)
    }

    @Test fun everyResultIsExplained() {
        val codes = constants("RESULT_").values
        assertEquals("codes distincts", codes.size, codes.toSet().size)
        val texts = codes.map { RarContract.describe(it) }
        assertTrue(texts.none { it.startsWith("erreur inconnue") })
        assertEquals("explications distinctes", texts.size, texts.toSet().size)
    }

    @Test fun messagesAreDistinct() {
        val msgs = constants("MSG_").values
        assertEquals(msgs.size, msgs.toSet().size)
    }
}
