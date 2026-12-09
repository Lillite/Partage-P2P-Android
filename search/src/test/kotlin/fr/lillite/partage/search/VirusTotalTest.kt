package fr.lillite.partage.search

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VirusTotalTest {
    @Test fun parsesTheFileReport() {
        val body = """{"data":{"id":"x","type":"file","attributes":{"meaningful_name":"setup.exe",
            "last_analysis_stats":{"harmless":0,"type-unsupported":4,"suspicious":1,"confirmed-timeout":0,"timeout":0,"failure":0,"malicious":12,"undetected":55}}}}"""
        val v = VirusTotal.parse(body) as VirusTotal.Verdict.Known
        assertEquals(12, v.malicious)
        assertEquals(72, v.total)
        assertTrue(v.dangerous)
        assertEquals("setup.exe", v.name)
        assertTrue(VirusTotal.parse("<html>") is VirusTotal.Verdict.Failed)
    }

    @Test fun noKeyNoRequest() = runBlocking {
        assertTrue(VirusTotal({ null }).check("00") is VirusTotal.Verdict.Failed)
    }
}
