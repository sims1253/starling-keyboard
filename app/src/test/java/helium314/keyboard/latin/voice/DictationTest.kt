// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

class DictationTest {

    // ---- recording engine: the Third Ear Bluetooth rules in the keyboard ----

    @Test
    fun `bluetooth that only delivers zeros falls back to the phone after 8 s, with a cue`() {
        val clock = FakeClock()
        val sink = FakeSink()
        val listener = RecordingListener()
        lateinit var engine: RecordingEngine
        var phoneReads = 0
        val sources = PcmSourceFactory { kind, _, _ ->
            when (kind) {
                // an LE input still starting: exact zeros, forever
                Source.BLUETOOTH -> FakeSource(kind, clock, emptyList(), tail = 2)
                Source.PHONE -> FakeSource(kind, clock, emptyList(), tail = 1, onRead = { if (++phoneReads == 20) engine.stop() })
            }
        }
        engine = RecordingEngine(sources, sink, 16_000, preferBluetooth = true, bluetoothAvailable = { true }, listener = listener, clock = clock::get, readChunkMs = 100)
        engine.runLoop()
        assertEquals(listOf(SourcePolicy.Cue.FALLBACK_TO_PHONE), listener.cues)
        assertTrue(sink.finished)
        // the zeros before the fallback are not dictation; only the phone's audio is kept
        assertEquals(20 * 1600L, sink.samplesWritten)
        assertTrue(listener.statuses.any { it.waitingForBluetooth })
        assertEquals(null, listener.failure)
    }

    @Test
    fun `a bluetooth input that comes up after 3 s is kept`() {
        val clock = FakeClock()
        val sink = FakeSink()
        val listener = RecordingListener()
        lateinit var engine: RecordingEngine
        val sources = PcmSourceFactory { kind, _, _ ->
            // 30 reads (3 s) of zeros, then speech; stop after 50 reads
            FakeSource(kind, clock, List(30) { 2 } + List(20) { 1 }, onRead = { if (it == 49) engine.stop() })
        }
        engine = RecordingEngine(sources, sink, 16_000, preferBluetooth = true, bluetoothAvailable = { true }, listener = listener, clock = clock::get, readChunkMs = 100)
        engine.runLoop()
        assertTrue(listener.cues.isEmpty())
        assertEquals(Source.BLUETOOTH, listener.statuses.last().source)
        assertEquals(20 * 1600L, sink.samplesWritten)
    }

    @Test
    fun `with the headset microphone turned off a connected headset is never opened`() {
        val clock = FakeClock()
        val sink = FakeSink()
        val listener = RecordingListener()
        lateinit var engine: RecordingEngine
        val opened = mutableListOf<Source>()
        var asked = false
        val sources = PcmSourceFactory { kind, _, _ ->
            opened += kind
            FakeSource(kind, clock, emptyList(), onRead = { if (it == 9) engine.stop() })
        }
        engine = RecordingEngine(sources, sink, 16_000, preferBluetooth = false, bluetoothAvailable = { asked = true; true }, listener = listener, clock = clock::get, readChunkMs = 100)
        engine.runLoop()
        assertEquals(listOf(Source.PHONE), opened)
        assertTrue(!asked)
        assertTrue(listener.cues.isEmpty())
        assertTrue(listener.statuses.none { it.waitingForBluetooth || it.fallbackReason != null })
        assertEquals(10 * 1600L, sink.samplesWritten)
    }

    @Test
    fun `cancel drops the audio`() {
        val clock = FakeClock()
        val sink = FakeSink()
        lateinit var engine: RecordingEngine
        val sources = PcmSourceFactory { kind, _, _ -> FakeSource(kind, clock, emptyList(), onRead = { if (it == 5) engine.stop(discardAudio = true) }) }
        engine = RecordingEngine(sources, sink, 16_000, preferBluetooth = false, bluetoothAvailable = { false }, listener = RecordingListener(), clock = clock::get)
        engine.runLoop()
        assertTrue(sink.aborted)
        assertTrue(!sink.finished)
    }

    @Test
    fun `default phone capture uses 25 ms reads and finishes sink before closing source`() {
        val clock = FakeClock()
        val events = mutableListOf<String>()
        val sink = object : AudioSink {
            override var samplesWritten = 0L
                private set
            override fun write(pcm: ShortArray, count: Int) { samplesWritten += count }
            override fun finish() { events += "sink.finish" }
            override fun abort() { events += "sink.abort" }
        }
        lateinit var engine: RecordingEngine
        val sources = PcmSourceFactory { kind, _, _ ->
            object : PcmSource {
                override val kind = kind
                private var reads = 0
                override fun read(buffer: ShortArray, count: Int): Int {
                    if (reads == 0) buffer.fill(0, 0, count) else buffer.fill(100, 0, count)
                    if (++reads == 4) engine.stop()
                    return count
                }
                override fun routed() = RoutedInput.PHONE
                override fun close() { events += "source.close" }
            }
        }
        engine = RecordingEngine(sources, sink, 16_000, preferBluetooth = false, bluetoothAvailable = { false }, listener = RecordingListener(), clock = clock::get)
        engine.runLoop()
        // 4 x 25 ms reads at 16 kHz = 1600 samples, including the initial quiet phone chunk.
        assertEquals(1600L, sink.samplesWritten)
        assertEquals(listOf("sink.finish", "source.close"), events)
    }

    // ---- text joiner: Gboard-like spacing and capitals ----

    @Test
    fun `starts a sentence with a capital and no space`() {
        assertEquals("Ahoj, ako sa máš", TextJoiner.join("", "ahoj, ako sa máš"))
        assertEquals(" Ďakujem", TextJoiner.join("Dobre.", "ďakujem"))
        assertEquals("Ďakujem", TextJoiner.join("Dobre. ", "ďakujem"))
        assertEquals("Hello", TextJoiner.join("line\n", "hello"))
    }

    @Test
    fun `continues a sentence in lowercase with one space`() {
        assertEquals(" zajtra ráno", TextJoiner.join("Stretneme sa", "Zajtra ráno"))
        assertEquals("zajtra ráno", TextJoiner.join("Stretneme sa ", "Zajtra ráno"))
        assertEquals(" NASA launched", TextJoiner.join("I read that", "NASA launched"))
        assertEquals(" I think so", TextJoiner.join("well,", "I think so"))
    }

    @Test
    fun `no space after an opening bracket or before punctuation`() {
        assertEquals("poznámka", TextJoiner.join("(", "Poznámka"))
        assertEquals(", a potom", TextJoiner.join("najprv", ", a potom"))
    }

    @Test
    fun `empty phrase types nothing`() {
        assertEquals("", TextJoiner.join("abc", "   "))
    }
}
