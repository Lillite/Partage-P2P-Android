package fr.lillite.partage.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The box's XML is parsed without DOCTYPE nor external entity (XXE). */
class UpnpSoapTest {
    @Test fun ordinaryAnswerIsRead() {
        val doc = UpnpSoap.secureXml("<r><errorCode> 718 </errorCode></r>".toByteArray())
        assertEquals("718", doc.getElementsByTagName("errorCode").item(0).textContent.trim())
    }

    @Test fun externalEntityIsNeverRead() {
        val secret = Files.createTempFile("secret", ".txt").toFile().apply { writeText("ne doit pas sortir") }
        try {
            val evil = """<?xml version="1.0"?><!DOCTYPE r [<!ENTITY x SYSTEM "${secret.toURI()}">]><r><errorCode>&x;</errorCode></r>"""
            val read = runCatching { UpnpSoap.secureXml(evil.toByteArray()).documentElement.textContent }
            assertTrue("DOCTYPE refusé ou entité non lue", read.isFailure || !read.getOrThrow().contains("ne doit pas sortir"))
        } finally { File(secret.path).delete() }
    }
}
