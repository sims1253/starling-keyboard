// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import dev.starling.mobile.dictation.DictationContract as Wire
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StarlingTest {
    @Test
    fun sessionAndSequenceGate() {
        val order = CallbackOrder(42)
        assertFalse(order.accept(41, 5))
        assertTrue(order.accept(42, 0))
        assertFalse(order.accept(42, 0))
        assertTrue(order.accept(42, 2))
        assertFalse(order.accept(42, 1))
        val final = Transcript("done", "direct", Wire.FLAG_INSERT_ACTION)
        assertTrue(order.accept(42, 3, final))
        assertFalse(order.accept(42, 4, final))
        assertFalse(order.accept(42, 5))
    }

    @Test
    fun onlyResultsCanReviseDraft() {
        val order = CallbackOrder(1)
        assertTrue(order.accept(1, 0, Transcript("a", "message", 0)))
        assertFalse(order.accept(1, 1))
        val raw = Transcript("b", "draft", Wire.FLAG_STAGED or Wire.FLAG_SHOWING_RAW)
        assertTrue(raw.showingRaw)
        assertTrue(order.accept(1, 2, raw))
        assertFalse(order.accept(1, 1, raw))
    }

    @Test
    fun germanNounsAndMessageFormattingSurviveInsertion() {
        val preserve = TextJoiner.Boundary.PRESERVE_CASE
        assertEquals(" Haus\nund Hof", TextJoiner.join("mein", "Haus\nund Hof", preserve))
        assertEquals("Haus", TextJoiner.join("mein ", "Haus", preserve))
        assertEquals(", bitte", TextJoiner.join("Ja", ", bitte", preserve))
    }

    @Test
    fun writerCopiesAudioAndFlushesBeforeClosing() {
        val closed = CountDownLatch(1)
        val out = object : ByteArrayOutputStream() {
            override fun close() { closed.countDown() }
        }
        val sink = StarlingAudioSink(out) { error("unexpected write failure") }
        val buffer = shortArrayOf(0x1234, -1, 0)
        sink.write(buffer, 2)
        buffer.fill(0)
        sink.write(buffer, 1)
        sink.finish()
        assertTrue(closed.await(2, TimeUnit.SECONDS))
        assertEquals(3L, sink.samplesWritten)
        assertContentEquals(byteArrayOf(0x34, 0x12, -1, -1, 0, 0), out.toByteArray())
    }

    @Test
    fun stalledReaderFailsOnceWithoutBlockingCapture() {
        val release = CountDownLatch(1)
        val out = object : OutputStream() {
            override fun write(b: Int) { release.await(2, TimeUnit.SECONDS) }
        }
        var failures = 0
        val sink = StarlingAudioSink(out) { failures++ }
        try {
            repeat(150) { sink.write(shortArrayOf(1), 1) }
            assertEquals(1, failures)
        } finally {
            release.countDown()
        }
    }
}
