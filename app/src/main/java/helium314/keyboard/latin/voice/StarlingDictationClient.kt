// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import dev.starling.dictation.v1.IDictationCallback
import dev.starling.dictation.v1.IDictationService
import dev.starling.mobile.dictation.DictationContract as Wire
import helium314.keyboard.latin.BuildConfig
import java.util.concurrent.Executors

internal data class StarlingTarget(val component: ComponentName, val signed: Boolean) {
    companion object {
        private const val MOBILE = "dev.starling.mobile"

        /** Always prefer a verified IPC endpoint, even over a preferred variant's public recognizer. */
        fun discover(context: Context, ephemeral: Boolean): StarlingTarget? {
            val pm = context.packageManager
            val variants = if (BuildConfig.DEBUG) listOf("$MOBILE.debug", MOBILE, "$MOBILE.experimental")
                else listOf(MOBILE, "$MOBILE.experimental", "$MOBILE.debug")
            var fallback: StarlingTarget? = null
            for (pkg in variants) {
                val signature = pm.checkSignatures(context.packageName, pkg)
                if (signature == PackageManager.SIGNATURE_MATCH) {
                    val component = ComponentName(pkg, "$MOBILE.DictationService")
                    val info = runCatching { pm.getServiceInfo(component, 0) }.getOrNull()
                    if (info?.exported == true && info.enabled) return StarlingTarget(component, true)
                } else if (!ephemeral && signature == PackageManager.SIGNATURE_NO_MATCH && fallback == null) {
                    val component = ComponentName(pkg, "$MOBILE.StarlingRecognitionService")
                    val intent = Intent(RecognitionService.SERVICE_INTERFACE).setPackage(pkg)
                    if (pm.queryIntentServices(intent, 0).any {
                            it.serviceInfo.name == component.className && it.serviceInfo.exported
                        }) fallback = StarlingTarget(component, false)
                }
            }
            return fallback
        }
    }
}

internal data class Transcript(val text: String, val mode: String, val flags: Int) {
    val staged get() = flags and Wire.FLAG_STAGED != 0 || mode == "draft" || mode == "message"
    val showingRaw get() = flags and Wire.FLAG_SHOWING_RAW != 0
    val insertAction get() = flags and Wire.FLAG_INSERT_ACTION != 0
}

/** Once settled only staged edits may replace the result. */
internal class CallbackOrder(private val session: Long) {
    private var last = Long.MIN_VALUE
    private var settled = false
    private var terminal = false

    fun accept(id: Long, sequence: Long, result: Transcript? = null): Boolean {
        if (id != session || sequence <= last || terminal || (settled && result == null)) return false
        last = sequence
        if (result != null) {
            settled = true
            terminal = !result.staged
        }
        return true
    }
}

/** One binding per session. All client state and listener calls are confined to the main thread. */
internal class StarlingDictationClient(
    private val context: Context,
    private val target: StarlingTarget,
    private val ephemeral: Boolean,
    private val mode: String,
    private val listener: Listener,
) : ServiceConnection {
    interface Listener {
        fun ready(sink: AudioSink?)
        fun partial(text: String, delivery: Int)
        fun result(transcript: Transcript)
        fun failed(code: Int)
    }

    private val id = SystemClock.elapsedRealtimeNanos()
    private val order = CallbackOrder(id)
    private val main = Handler(Looper.getMainLooper())
    private val control = Executors.newSingleThreadExecutor()
    private var bound = false
    @Volatile private var closed = false
    private var ready = false
    private var staged = false
    private var service: IDictationService? = null
    @Volatile private var sink: StarlingAudioSink? = null
    @Volatile private var writer: ParcelFileDescriptor? = null
    private var recognizer: SpeechRecognizer? = null
    private val timeout = Runnable { fail() }

    fun start() {
        main.postDelayed(timeout, 15_000)
        try {
            if (target.signed) {
                bound = context.bindService(Intent().setComponent(target.component), this, Context.BIND_AUTO_CREATE)
                if (!bound) fail()
            } else {
                check(!ephemeral)
                startRecognition()
            }
        } catch (_: Exception) {
            fail()
        }
    }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        if (closed || service != null) return
        if (name != target.component || context.packageManager.checkSignatures(context.packageName, name.packageName)
            != PackageManager.SIGNATURE_MATCH) return fail(Wire.ERR_UNAUTHORIZED)
        val remote = IDictationService.Stub.asInterface(binder)
        service = remote
        send {
            val required = Wire.CAP_STREAMING or if (ephemeral) Wire.CAP_EPHEMERAL else Wire.CAP_STAGING
            check(remote.protocolVersion == Wire.PROTOCOL_VERSION && remote.capabilities and required == required)
            val (read, write) = ParcelFileDescriptor.createPipe()
            if (closed) {
                runCatching { read.close() }
                runCatching { write.close() }
                return@send
            }
            val audioSink = StarlingAudioSink(ParcelFileDescriptor.AutoCloseOutputStream(write)) { post { fail() } }
            writer = write
            sink = audioSink
            read.use { remote.start(id, it, if (ephemeral) "direct" else mode, ephemeral, callback) }
        }
    }

    override fun onServiceDisconnected(name: ComponentName) = fail()
    override fun onBindingDied(name: ComponentName) = fail()
    override fun onNullBinding(name: ComponentName) = fail()

    private val callback = object : IDictationCallback.Stub() {
        override fun ready(sessionId: Long) = post {
            if (sessionId == id) beginCapture()
        }

        override fun partial(sessionId: Long, sequence: Long, text: String, delivery: Int) = post {
            if (ready && order.accept(sessionId, sequence)) listener.partial(text, delivery)
        }

        override fun result(sessionId: Long, sequence: Long, raw: String, processed: String, effectiveMode: String, flags: Int) = post {
            val result = Transcript(processed, effectiveMode, flags)
            if (ready && order.accept(sessionId, sequence, result)) {
                main.removeCallbacks(timeout)
                if (ephemeral && (result.staged || flags and Wire.FLAG_EPHEMERAL == 0)) fail()
                else {
                    staged = result.staged
                    listener.result(result)
                }
            }
        }

        override fun error(sessionId: Long, code: Int, message: String?) = post {
            if (sessionId == id) fail(code)
        }
    }

    private fun beginCapture() {
        if (ready || closed) return
        ready = true
        main.removeCallbacks(timeout)
        listener.ready(sink)
    }

    fun stop() {
        if (closed) return
        main.postDelayed(timeout, 10 * 60_000L)
        service?.let { send { it.stop(id) } }
        runCatching { recognizer?.stopListening() }.onFailure { fail() }
    }

    fun edit(operation: Int, offset: Int) {
        if (closed) return
        main.postDelayed(timeout, 15_000)
        service?.let { send { it.edit(id, operation, offset) } }
    }

    fun close(cancel: Boolean) {
        if (closed) return
        closed = true
        main.removeCallbacks(timeout)
        sink?.abort()
        val remote = service
        val releaseDraft = staged
        control.execute {
            sink?.abort()
            runCatching {
                if (cancel) remote?.cancel(id)
                else if (releaseDraft) remote?.finish(id)
            }
            // Also wake a writer blocked in write() if the remote stopped draining the pipe.
            runCatching { writer?.close() }
            main.post { if (bound) runCatching { context.unbindService(this) } }
        }
        control.shutdown()
        recognizer?.let {
            if (cancel) runCatching { it.cancel() }
            runCatching { it.destroy() }
        }
    }

    private fun fail(code: Int = Wire.ERR_TRANSCRIPTION) {
        if (closed) return
        close(cancel = true)
        listener.failed(code)
    }

    private fun send(block: () -> Unit) {
        control.execute {
            try { block() } catch (_: Exception) { post { fail() } }
        }
    }

    private fun post(block: () -> Unit) {
        main.post {
            if (!closed) try { block() } catch (_: Exception) { fail() }
        }
    }

    /** Explicitly opted in, non-private only. Starling's RecognitionService owns its microphone. */
    private fun startRecognition() {
        val speech = SpeechRecognizer.createSpeechRecognizer(context, target.component)
        recognizer = speech
        speech.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = beginCapture()
            override fun onBeginningOfSpeech() = beginCapture()
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
            override fun onError(error: Int) = fail()
            override fun onPartialResults(partialResults: Bundle?) {
                if (!closed) partialResults?.best()?.let { listener.partial(it, Wire.DELIVERY_COMPOSING) }
            }
            override fun onResults(results: Bundle?) {
                if (closed) return
                val text = results?.best() ?: return fail()
                listener.result(Transcript(text, "direct", 0))
            }
        })
        speech.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        })
    }

    private fun Bundle.best() = getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
}
