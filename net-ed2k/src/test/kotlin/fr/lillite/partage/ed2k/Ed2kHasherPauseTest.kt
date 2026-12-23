package fr.lillite.partage.ed2k

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.channels.FileChannel
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/** PF-I5: hashing waits while the processor limit asks it to, then ends with the same hash. */
class Ed2kHasherPauseTest {
    @get:Rule val tmp = TemporaryFolder()

    @After fun resume() {
        Ed2kHasher.paused = { false }
    }

    @Test fun hashingWaitsWhilePausedThenFinishesTheSame() {
        val f = tmp.newFile("f").apply { writeBytes(Random(7).nextBytes(2_000_000)) }
        fun hash(progress: (Long) -> Unit = {}) = FileChannel.open(f.toPath()).use { Ed2kHasher.hash(it, f.length(), progress = progress) }
        val expected = hash()
        val pause = AtomicBoolean(true)
        Ed2kHasher.paused = { pause.get() }
        val done = AtomicLong(0)
        val exec = Executors.newSingleThreadExecutor()
        val result = exec.submit<FileHashes> { hash { done.set(it) } }
        Thread.sleep(1_200)
        assertTrue("en pause : rien n'est lu (${done.get()} octets)", done.get() == 0L && !result.isDone)
        pause.set(false)
        val got = result.get(20, TimeUnit.SECONDS)
        exec.shutdown()
        assertArrayEquals(expected.md4, got.md4)
        assertArrayEquals(expected.aich, got.aich)
    }

    /** A cancelled hash is not held by the pause. */
    @Test fun cancelEndsAPausedHash() {
        val f = tmp.newFile("g").apply { writeBytes(Random(8).nextBytes(500_000)) }
        Ed2kHasher.paused = { true }
        val cancel = AtomicBoolean(false)
        val exec = Executors.newSingleThreadExecutor()
        val result = exec.submit<Any?> { runCatching { FileChannel.open(f.toPath()).use { Ed2kHasher.hash(it, f.length(), cancelled = { cancel.get() }) } }.exceptionOrNull() }
        Thread.sleep(700)
        cancel.set(true)
        assertTrue(result.get(10, TimeUnit.SECONDS) is HashCancelledException)
        exec.shutdown()
    }
}
