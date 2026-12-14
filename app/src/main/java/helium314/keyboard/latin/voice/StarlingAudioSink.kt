// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/** Single producer (RecordingEngine), single writer. A stalled reader must never stall AudioRecord. */
internal class StarlingAudioSink(
    private val output: OutputStream,
    private val onFailure: () -> Unit,
) : AudioSink {
    // At most ten seconds of 100 ms reads. Fail the session rather than delivering audio with gaps.
    private val queue = LinkedBlockingQueue<ByteArray>(100)
    private val end = ByteArray(0)
    private val aborted = AtomicBoolean()
    override var samplesWritten = 0L
        private set

    init {
        Thread({
            try {
                output.use {
                    while (!aborted.get()) {
                        val bytes = queue.take()
                        if (bytes === end) break
                        it.write(bytes)
                    }
                    if (!aborted.get()) it.flush()
                }
            } catch (_: IOException) {
                fail()
            }
        }, "starling-pcm-writer").start()
    }

    override fun write(pcm: ShortArray, count: Int) {
        if (aborted.get()) return
        val bytes = ByteArray(count * 2)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm, 0, count)
        if (queue.offer(bytes)) samplesWritten += count else fail()
    }

    override fun finish() {
        if (!queue.offer(end)) fail()
    }

    override fun abort() = terminate(failed = false)

    private fun fail() = terminate(failed = true)

    private fun terminate(failed: Boolean) {
        if (!aborted.compareAndSet(false, true)) return
        queue.clear()
        queue.offer(end)
        if (failed) onFailure()
    }
}
