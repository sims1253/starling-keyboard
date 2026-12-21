// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.starling.mobile.dictation.DictationContract as Wire
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.support.SupportAsk
import helium314.keyboard.latin.utils.DirectBoot
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.prefs

private const val TAG = "StarlingDictation"

@SuppressLint("NewApi")
class DictationController(private val ime: LatinIME) : VoiceInputView.Actions {
    companion object {
        const val SAMPLE_RATE = 16_000
        val supported get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        private const val UNDO_WINDOW_MS = 30_000L
        private const val CURSOR_SETTLE_MS = 300L
        private const val MAX_RECORDING_MS = 30 * 60_000L
        private const val TAP_TOGGLE_MS = 250L
    }

    private enum class State { IDLE, CONNECTING, RECORDING, TRANSCRIBING, DRAFT }
    private val main = Handler(Looper.getMainLooper())
    private var state = State.IDLE
    private var engine: RecordingEngine? = null
    private var client: StarlingDictationClient? = null
    private var panel: VoiceInputView? = null
    private var generation = 0L
    private var editor: DictationEditor? = null
    private var offered: StarlingTarget? = null
    private var draft: Transcript? = null
    private val recordingLimit = Runnable { stopRecording() }
    private var lastStatus: EngineStatus? = null
    private var notifiedListening = false
    private var listeningStartedAt = 0L
    /** what the last dictation typed, for the "Delete dictation" pill and opt-in backspace undo */
    private val typedBlock = StringBuilder()
    private var typedBlockAt = 0L
    /** what was just deleted via the pill or opt-in backspace undo, for the 1-tap "Undo" pill */
    private var deletedBlock: String? = null
    private var deletedBlockAt = 0L
    private var typing = false
    private val actionTimeout = Runnable { clearUndoState(resumeSuggestions = true) }
    private var focusRequest: AudioFocusRequest? = null
    // Push-to-talk (hold-to-talk) state: press starts immediately, release after
    // >= TAP_TOGGLE_MS stops immediately; quick tap stays hands-free.
    private var holdingMic = false
    private var holdDownMs = 0L
    private var stopOnUp = false
    private var stopOnReady = false
    private var suppressNextMicClick = false

    fun onMicPressDown(eventTimeMs: Long) {
        if (!supported || locked()) return
        if (state == State.IDLE) {
            if (panel != null) {
                suppressNextMicClick = true
                cancel()
                return
            }
            holdingMic = true
            holdDownMs = eventTimeMs
            stopOnUp = false
            stopOnReady = false
            suppressNextMicClick = true
            start()
            if (state == State.IDLE) holdingMic = false
        } else if (state == State.RECORDING || state == State.CONNECTING) {
            holdingMic = false
            stopOnUp = true
            suppressNextMicClick = true
        }
    }

    fun onMicPressUp(eventTimeMs: Long, cancelled: Boolean) {
        if (holdingMic) {
            holdingMic = false
            val heldMs = eventTimeMs - holdDownMs
            if (cancelled || heldMs >= TAP_TOGGLE_MS) {
                if (state == State.RECORDING) stopRecording()
                else if (state == State.CONNECTING) stopOnReady = true
            }
        } else if (stopOnUp) {
            stopOnUp = false
            if (state == State.RECORDING) stopRecording()
            else if (state == State.CONNECTING) stopOnReady = true
        }
    }

    fun onMicKey() {
        if (suppressNextMicClick) {
            suppressNextMicClick = false
            return
        }
        if (!supported || locked()) return
        if (state == State.RECORDING) stopRecording()
        else if (state == State.IDLE) {
            if (panel != null) cancel() else start()
        }
    }

    private fun locked() = runCatching {
        !DirectBoot.isUnlocked(ime) || helium314.keyboard.compat.isDeviceLocked(ime)
    }.getOrDefault(true)

    private fun start() {
        if (locked()) return
        val field = DictationEditor.capture(ime, generation) ?: return
        val target = StarlingTarget.discover(ime, field.ephemeral)
        if (target == null) {
            showPanel(VoiceInputView.Mode.INFO, ime.getString(R.string.voice_starling_missing),
                ime.getString(R.string.voice_starling_missing_detail))
            return
        }
        if (!MicPermissionActivity.hasMic(ime)) {
            MicPermissionActivity.start(ime)
            return
        }
        clearUndoState(resumeSuggestions = false)
        editor = field
        if (!target.signed) {
            offered = target
            showPanel(VoiceInputView.Mode.INFO, ime.getString(R.string.voice_signature_mismatch),
                ime.getString(R.string.voice_recognition_offer, target.component.packageName), VoiceInputView.Button.RECOGNIZE)
            return
        }
        connect(target, field)
    }

    override fun onRecognizeTapped() {
        val target = offered ?: return
        val field = editor ?: return
        if (field.ephemeral || !isSameField() || locked() || StarlingTarget.discover(ime, false) != target) return cancel()
        offered = null
        connect(target, field)
    }

    private fun connect(target: StarlingTarget, field: DictationEditor) {
        field.begin()
        notifiedListening = false
        listeningStartedAt = 0L
        lastStatus = null
        state = State.CONNECTING
        showPanel(VoiceInputView.Mode.STARTING, ime.getString(R.string.voice_starting), null)
        val mode = ime.prefs().getString(Settings.PREF_DICTATION_MODE, Defaults.PREF_DICTATION_MODE).orEmpty()
        val session = StarlingDictationClient(ime, target, field.ephemeral, mode, listener)
        client = session
        session.start()
    }

    private val listener = object : StarlingDictationClient.Listener {
        override fun ready(sink: AudioSink?) {
            if (!isSameField() || locked()) return cancel()
            if (stopOnReady) {
                stopOnReady = false
                return cancel()
            }
            state = State.RECORDING
            main.postDelayed(recordingLimit, MAX_RECORDING_MS)
            if (sink == null) {
                panel?.show(VoiceInputView.Mode.LISTENING, ime.getString(R.string.voice_speak_now), null)
                return
            }
            val session = client ?: return
            pauseOtherAudio()
            engine = RecordingEngine(
                sources = AndroidSources(ime),
                sink = sink,
                sampleRate = SAMPLE_RATE,
                preferBluetooth = ime.prefs().getBoolean(Settings.PREF_DICTATION_USE_BLUETOOTH_MIC, Defaults.PREF_DICTATION_USE_BLUETOOTH_MIC),
                bluetoothAvailable = { BluetoothMics.available(ime) },
                listener = engineListener(session),
            ).also { it.start() }
        }

        override fun partial(text: String, delivery: Int) {
            if (!isSameField() || locked()) return cancel()
            val field = editor ?: return
            if (field.ephemeral) return
            panel?.preview(if (delivery == Wire.DELIVERY_DRAFT) text else "")
            if (delivery == Wire.DELIVERY_COMPOSING) field.preview(text) else field.clearPreview()
        }

        override fun result(transcript: Transcript) {
            if (!isSameField() || locked()) return cancel()
            main.removeCallbacks(recordingLimit)
            if (transcript.staged) {
                editor?.clearPreview()
                state = State.DRAFT
                draft = transcript
                showPanel(VoiceInputView.Mode.INFO, ime.getString(R.string.voice_draft), null)
                panel?.showDraft(transcript.text, transcript.showingRaw)
            } else insert(transcript)
        }

        override fun failed(code: Int) = error(when (code) {
            Wire.ERR_BUSY -> R.string.voice_starling_busy
            Wire.ERR_DISK_FULL -> R.string.voice_starling_disk_full
            Wire.ERR_UNAUTHORIZED -> R.string.voice_starling_missing_detail
            Wire.ERR_CAPTURE -> R.string.voice_mic_failed
            else -> R.string.voice_transcription_failed
        })
    }

    override fun onEdit(operation: Int, offset: Int) {
        if (state != State.DRAFT || draft == null) return
        if (!isSameField()) return cancel()
        draft = null // wait for the edited result before allowing another edit or insertion
        client?.edit(operation, offset)
    }

    override fun onInsert() {
        draft?.let { insert(it) }
    }

    private fun insert(result: Transcript) {
        val field = editor ?: return
        if (!isSameField() || locked()) return cancel()
        val block = field.commit(result, generation) ?: return error(R.string.voice_transcription_failed)
        endSession(cancel = false)
        if (!field.ephemeral && isSameField()) {
            SupportAsk.onAction(ime)
            typedBlock.append(block)
            typedBlockAt = SystemClock.elapsedRealtime()
            showDeleteDictationAction()
        } else editor = null
    }

    private fun stopRecording() {
        if (state != State.RECORDING) return
        state = State.TRANSCRIBING
        main.removeCallbacks(recordingLimit)
        // Return immediately to the typing keyboard while Starling finalizes the take.
        hidePanel()
        engine?.stop() ?: client?.stop()
    }

    private fun endSession(cancel: Boolean) {
        holdingMic = false
        stopOnUp = false
        stopOnReady = false
        main.removeCallbacks(recordingLimit)
        engine?.stop(discardAudio = true)
        engine = null
        resumeOtherAudio()
        client?.close(cancel)
        client = null
        draft = null
        offered = null
        state = State.IDLE
        hidePanel()
    }

    private fun cancel() {
        if (isSameField()) editor?.clearPreview()
        endSession(cancel = state != State.DRAFT)
        editor = null
    }

    private fun error(message: Int) {
        val current = isSameField()
        cancel()
        if (current) showPanel(VoiceInputView.Mode.ERROR, ime.getString(message), null, VoiceInputView.Button.RETRY)
    }

    private fun engineListener(session: StarlingDictationClient) = object : RecordingEngine.Listener {
        override fun onStatus(status: EngineStatus) {
            main.post { if (client === session) onEngineStatus(status) }
        }

        override fun onCue(cue: SourcePolicy.Cue) {
            tone(ToneGenerator.TONE_PROP_NACK, 250, AudioManager.STREAM_SYSTEM)
        }

        override fun onLog(message: String) {
            Log.i(TAG, message)
        }

        override fun onFinished(samples: Long, failure: String?) {
            main.post {
                if (client !== session) return@post
                engine = null
                resumeOtherAudio()
                if (samples == 0L || failure != null) error(R.string.voice_mic_failed)
                else if (state == State.RECORDING) stopRecording()
                else session.stop()
            }
        }
    }

    private fun onEngineStatus(s: EngineStatus) {
        val wasWaiting = lastStatus?.waitingForBluetooth == true
        lastStatus = s
        val p = panel ?: return
        if (state != State.RECORDING) return
        showRecording(p, s, wasWaiting)
    }

    private fun showRecording(p: VoiceInputView, s: EngineStatus, wasWaiting: Boolean) {
        when {
            s.starting || s.switching -> p.show(VoiceInputView.Mode.STARTING, ime.getString(R.string.voice_starting), micLabel(s))
            s.waitingForBluetooth -> p.show(VoiceInputView.Mode.WAITING_BLUETOOTH, ime.getString(R.string.voice_waiting_bluetooth), micLabel(s))
            else -> {
                if (listeningStartedAt == 0L) {
                    listeningStartedAt = SystemClock.elapsedRealtime()
                }
                p.setListeningStart(listeningStartedAt)
                if (!notifiedListening) {
                    notifiedListening = true
                    if (wasWaiting && s.input.bluetooth) {
                        tone(ToneGenerator.TONE_PROP_BEEP, 120, AudioManager.STREAM_VOICE_CALL) // go ahead, into the headset
                    } else if (!s.input.bluetooth) {
                        helium314.keyboard.latin.AudioAndHapticFeedbackManager.getInstance()
                            .performHapticConstant(p, HapticFeedbackConstants.CLOCK_TICK)
                    }
                }
                val title = if (s.silent) ime.getString(R.string.voice_silent) else ime.getString(R.string.voice_speak_now)
                p.show(VoiceInputView.Mode.LISTENING, title, micLabel(s), urgent = s.silent)
                p.setLevel(s.amplitude)
            }
        }
    }

    private fun micLabel(s: EngineStatus?): String {
        if (s == null) return ""
        val reason = s.fallbackReason
        return when {
            s.input.bluetooth -> ime.getString(R.string.voice_mic_headset, s.input.name ?: ime.getString(R.string.voice_mic_bluetooth))
            s.source == Source.BLUETOOTH -> ime.getString(R.string.voice_mic_headset, ime.getString(R.string.voice_mic_bluetooth))
            reason != null && s.source == Source.PHONE && reason != "no Bluetooth microphone connected" ->
                ime.getString(R.string.voice_mic_phone_fallback)
            else -> ime.getString(R.string.voice_mic_phone)
        }
    }

    /** Anything typed/swiped/picked by the user after dictation: the block is theirs now and the pill goes away. */
    fun onOtherInput() {
        if (typing) return
        if (state == State.TRANSCRIBING) {
            if (isSameField()) editor?.keepPreview()
            endSession(cancel = true)
            editor = null
        } else if (client != null || offered != null) {
            cancel()
        }
        clearUndoState(resumeSuggestions = false)
    }

    /** The user moved the cursor: dismiss the dictation action pill once the cursor leaves the dictated block. */
    fun onCursorMoved() {
        if (typing || state != State.IDLE) return
        if (typedBlock.isEmpty() && deletedBlock == null) return
        if (!isSameField()) {
            clearUndoState(resumeSuggestions = false)
            return
        }
        if (typedBlock.isNotEmpty()) {
            val stillAtBlock = runCatching { ime.isTextBeforeCursor(typedBlock.toString()) }.getOrDefault(false)
            if (!stillAtBlock) clearUndoState(resumeSuggestions = false)
        } else if (deletedBlock != null && SystemClock.elapsedRealtime() - deletedBlockAt > CURSOR_SETTLE_MS) {
            clearUndoState(resumeSuggestions = false)
        }
    }

    fun onStartInput() {
        // Android may reuse the same connection and field ID for a different editor.
        generation++
        onFinishInput()
    }

    fun onFinishInput() {
        cancel()
        clearUndoState(resumeSuggestions = false)
    }

    fun onKeyEvent(backspace: Boolean): Boolean {
        if (state == State.TRANSCRIBING) {
            if (isSameField()) editor?.keepPreview()
            endSession(cancel = true)
            editor = null
        } else if (client != null || offered != null) {
            cancel()
        }
        if (typedBlock.isEmpty() && deletedBlock == null) return false
        if (backspace && typedBlock.isNotEmpty()
            && ime.prefs().getBoolean(Settings.PREF_DICTATION_BACKSPACE_UNDO, Defaults.PREF_DICTATION_BACKSPACE_UNDO)
        ) {
            return deleteCurrentDictation()
        }
        clearUndoState(resumeSuggestions = false)
        return false
    }

    private fun isSameField() = editor?.current(generation) == true

    private fun showDeleteDictationAction() {
        main.removeCallbacks(actionTimeout)
        main.postDelayed(actionTimeout, UNDO_WINDOW_MS)
        ime.showDictationAction(
            ime.getString(R.string.voice_delete_dictation),
            KeyboardIconsSet.NAME_BIN,
            true,
            { deleteCurrentDictation() },
            { clearUndoState(resumeSuggestions = true) },
        )
    }

    private fun showUndoDeleteAction() {
        main.removeCallbacks(actionTimeout)
        main.postDelayed(actionTimeout, UNDO_WINDOW_MS)
        ime.showDictationAction(
            ime.getString(R.string.voice_undo_delete_dictation),
            ToolbarKey.UNDO.name,
            false,
            { restoreDeletedDictation() },
            { clearUndoState(resumeSuggestions = true) },
        )
    }

    private fun deleteCurrentDictation(): Boolean {
        if (typedBlock.isEmpty() || state != State.IDLE) return false
        val block = typedBlock.toString()
        val fresh = SystemClock.elapsedRealtime() - typedBlockAt < UNDO_WINDOW_MS
        typedBlock.setLength(0)
        main.removeCallbacks(actionTimeout)
        if (!fresh || !isSameField()) {
            ime.dismissDictationAction(true)
            return false
        }
        val deleted = runCatching { ime.deleteDictatedBlock(block) }.getOrDefault(false)
        if (!deleted) {
            ime.dismissDictationAction(true)
            return false
        }
        deletedBlock = block
        deletedBlockAt = SystemClock.elapsedRealtime()
        ime.onDictationTextChanged()
        showUndoDeleteAction()
        return true
    }

    private fun restoreDeletedDictation() {
        val block = deletedBlock
        deletedBlock = null
        main.removeCallbacks(actionTimeout)
        ime.dismissDictationAction(false)
        if (block.isNullOrEmpty() || !isSameField()) return
        typing = true
        try {
            ime.onTextInput(block)
        } finally {
            typing = false
        }
    }

    private fun clearUndoState(resumeSuggestions: Boolean) {
        main.removeCallbacks(actionTimeout)
        typedBlock.setLength(0)
        deletedBlock = null
        if (state == State.IDLE && offered == null) editor = null
        ime.dismissDictationAction(resumeSuggestions)
    }

    // ---- other audio ----

    /** Music and podcasts pause while the microphone is on, and continue afterwards. */
    private fun pauseOtherAudio() {
        if (focusRequest != null) return
        runCatching {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setOnAudioFocusChangeListener({ }, main)
                .build()
            ime.getSystemService(AudioManager::class.java).requestAudioFocus(request)
            focusRequest = request
        }.onFailure { Log.w(TAG, "could not take audio focus", it) }
    }

    private fun resumeOtherAudio() {
        val request = focusRequest ?: return
        focusRequest = null
        runCatching { ime.getSystemService(AudioManager::class.java).abandonAudioFocusRequest(request) }
    }

    // ---- panel ----

    private fun wrapper(): ViewGroup? =
        ime.window?.window?.decorView?.findViewById(R.id.keyboard_view_wrapper)

    private fun showPanel(
        mode: VoiceInputView.Mode, title: String, detail: String?,
        primary: VoiceInputView.Button? = null,
    ) {
        var p = panel
        val current = wrapper()
        // a panel on another wrapper than the one on screen is a leftover of the keyboard's previous views
        // (Android builds them again on rotation): it has a parent, but nobody sees it
        if (p == null || p.parent !== current) {
            val w = current ?: return
            p?.let { (it.parent as? ViewGroup)?.removeView(it) }
            p = VoiceInputView(ime, this)
            w.addView(p, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            p.elevation = 100f
            panel = p
        }
        p.visibility = View.VISIBLE
        p.show(mode, title, detail, primary)
    }

    private fun hidePanel() {
        panel?.let { (it.parent as? ViewGroup)?.removeView(it) }
        panel = null
    }

    override fun onMicTapped() {
        when (state) {
            State.RECORDING -> stopRecording()
            State.CONNECTING -> cancel()
            State.IDLE -> { hidePanel(); start() }
            else -> Unit
        }
    }

    override fun onCancelTapped() = cancel()

    private fun tone(type: Int, ms: Int, stream: Int) {
        runCatching {
            val g = ToneGenerator(stream, 70)
            g.startTone(type, ms)
            main.postDelayed({ g.release() }, ms + 200L)
        }
    }
}
