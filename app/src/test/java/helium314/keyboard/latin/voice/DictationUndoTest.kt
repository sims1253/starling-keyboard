// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.content.ClipData
import android.content.ClipboardManager
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.content.edit
import dev.starling.mobile.dictation.DictationContract as Wire
import helium314.keyboard.ShadowDictionaryFacilitatorImpl
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.InputView
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.suggestions.SuggestionStripView
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowLooper
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowInputMethodService::class,
    ShadowDictionaryFacilitatorImpl::class,
    ShadowLooper::class,
])
class DictationUndoTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val keyboardSwitcher = KeyboardSwitcher.getInstance()
    private val dictationField = LatinIME::class.java.getDeclaredField("mDictation").apply { isAccessible = true }
    private fun property(name: String) = DictationController::class.java.getDeclaredField(name).apply { isAccessible = true }
    private var suggestionStripView: SuggestionStripView

    init {
        ShadowLog.setupLogging()
        ShadowLog.stream = System.out
        val inputView = keyboardSwitcher.onCreateInputView(latinIME, true) as InputView
        suggestionStripView = inputView.findViewById(R.id.suggestion_strip_view)
        keyboardSwitcher.reloadMainKeyboard()
    }

    private val dictation get() = dictationField.get(latinIME) as DictationController

    private fun startField(backspaceUndo: Boolean? = null, incognito: Boolean = false) {
        latinIME.prefs().edit(commit = true) {
            if (backspaceUndo == null) remove(Settings.PREF_DICTATION_BACKSPACE_UNDO)
            else putBoolean(Settings.PREF_DICTATION_BACKSPACE_UNDO, backspaceUndo)
            putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, incognito)
        }
        val info = EditorInfo().apply {
            packageName = "com.example.notes"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            fieldId = 42
        }
        ShadowInputMethodService.currentPackageName = info.packageName
        ShadowInputMethodService.currentInputType = info.inputType
        latinIME.onStartInput(info, false)
        latinIME.onStartInputView(info, false)
        val mkv = keyboardSwitcher.mainKeyboardView!!
        var v: View? = mkv
        while (v != null && v !is InputView) v = v.parent as? View
        suggestionStripView = (v as InputView).findViewById(R.id.suggestion_strip_view)
        val cm = latinIME.getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("", ""))
    }

    private fun beginDictation(): StarlingDictationClient.Listener {
        val generation = property("generation").getLong(dictation)
        val editor = assertNotNull(DictationEditor.capture(latinIME, generation))
        editor.begin()
        property("editor").set(dictation, editor)
        return property("listener").get(dictation) as StarlingDictationClient.Listener
    }

    private fun simulateDictation(text: String) {
        beginDictation().result(Transcript(text, "direct", 0))
    }

    private fun pressBackspace() {
        latinIME.onEvent(Event.createSoftwareKeypressEvent(Event.NOT_A_CODE_POINT, KeyCode.DELETE, 0, 0, 0, false))
    }

    private fun findPillTextView(): TextView? {
        val strip = suggestionStripView.findViewById<ViewGroup>(R.id.suggestions_strip)
        return findViewOfType(strip, TextView::class.java)
    }

    private fun findDismissButton(): ImageButton? {
        val strip = suggestionStripView.findViewById<ViewGroup>(R.id.suggestions_strip)
        return findViewOfType(strip, ImageButton::class.java)
    }

    private fun <T : View> findViewOfType(root: View, cls: Class<T>): T? {
        if (cls.isInstance(root)) return cls.cast(root)
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                findViewOfType(root.getChildAt(i), cls)?.let { return it }
            }
        }
        return null
    }

    private fun clipboardText(): String? {
        val cm = latinIME.getSystemService(ClipboardManager::class.java)
        return cm.primaryClip?.getItemAt(0)?.text?.toString()
    }

    @BeforeTest
    fun setUp() {
        ShadowInputMethodService.reset()
        keyboardSwitcher.reloadMainKeyboard()
    }

    @Test
    fun defaultBackspaceAfterDictationDeletesOnlyOneCharacterAndDismissesPill() {
        assertFalse(Defaults.PREF_DICTATION_BACKSPACE_UNDO, "Backspace undo of whole dictation must be opt-in")
        startField(backspaceUndo = null)

        simulateDictation("hello world")
        assertEquals("Hello world", ShadowInputMethodService.text)
        assertTrue(suggestionStripView.isDictationActionVisible, "Delete dictation pill should appear after dictation")
        assertEquals(latinIME.getString(R.string.voice_delete_dictation), findPillTextView()?.text?.toString())

        // With default OFF, backspace deletes just one character instead of the whole block.
        pressBackspace()
        assertEquals("Hello worl", ShadowInputMethodService.text)
        assertFalse(suggestionStripView.isDictationActionVisible, "Backspace should dismiss the dictation pill")
    }

    @Test
    fun deleteDictationPillLeavesClipboardUntouchedAndOffersOneTapUndo() {
        startField(backspaceUndo = false)

        simulateDictation("hello world")
        assertEquals("Hello world", ShadowInputMethodService.text)
        val deletePill = findPillTextView()
        assertNotNull(deletePill)
        assertEquals(latinIME.getString(R.string.voice_delete_dictation), deletePill.text.toString())

        // Tap "Delete dictation": removes the whole block, switches pill to "Undo".
        deletePill.performClick()
        assertEquals("", ShadowInputMethodService.text)
        assertEquals("", clipboardText())
        assertTrue(suggestionStripView.isDictationActionVisible)
        val undoPill = findPillTextView()
        assertNotNull(undoPill)
        assertEquals(latinIME.getString(R.string.voice_undo_delete_dictation), undoPill.text.toString())

        // Tap "Undo": restores the deleted text and dismisses the pill.
        undoPill.performClick()
        assertEquals("Hello world", ShadowInputMethodService.text)
        assertFalse(suggestionStripView.isDictationActionVisible)
    }

    @Test
    fun optInBackspaceUndoDeletesBlockLeavesClipboardUntouchedAndOffersUndo() {
        startField(backspaceUndo = true)

        simulateDictation("hello world")
        assertEquals("Hello world", ShadowInputMethodService.text)

        pressBackspace()
        assertEquals("", ShadowInputMethodService.text)
        assertEquals("", clipboardText())
        assertTrue(suggestionStripView.isDictationActionVisible)
        val undoPill = findPillTextView()
        assertNotNull(undoPill)
        assertEquals(latinIME.getString(R.string.voice_undo_delete_dictation), undoPill.text.toString())

        undoPill.performClick()
        assertEquals("Hello world", ShadowInputMethodService.text)
        assertFalse(suggestionStripView.isDictationActionVisible)
    }

    @Test
    fun incognitoModeCommitsVerbatimWithoutRetainingAnUndoBlock() {
        startField(incognito = true)
        simulateDictation("secret note")
        assertEquals("secret note", ShadowInputMethodService.text)
        assertFalse(suggestionStripView.isDictationActionVisible)
        assertEquals("", clipboardText())
    }

    @Test
    fun replacementAndGenerationGuard() {
        startField()
        val field = assertNotNull(DictationEditor.capture(latinIME, 12))
        field.begin()
        field.preview("eins")
        field.preview("eins zwei")
        assertEquals("Eins zwei", ShadowInputMethodService.text)
        field.clearPreview()
        assertEquals("", ShadowInputMethodService.text)
        val result = Transcript("drei", "direct", 0)
        assertNull(field.commit(result, 13))
        assertEquals("", ShadowInputMethodService.text)
        assertEquals("Drei", field.commit(result, 12))
        assertNull(field.commit(result, 12))
        assertEquals("Drei", ShadowInputMethodService.text)
    }

    @Test
    fun editorActionRequiresSuccessfulInsertion() {
        startField()
        ShadowInputMethodService.imeOptions = EditorInfo.IME_ACTION_SEND
        val result = Transcript("send", "direct", Wire.FLAG_INSERT_ACTION)
        ShadowInputMethodService.rejectCommit = true
        beginDictation().result(result)
        assertNull(ShadowInputMethodService.editorAction)
        ShadowInputMethodService.rejectCommit = false
        beginDictation().result(result)
        assertEquals(EditorInfo.IME_ACTION_SEND, ShadowInputMethodService.editorAction)
    }

    @Test
    fun stagedAndHeldTextWaitForInsert() {
        startField()
        val listener = beginDictation()
        listener.partial("first", Wire.DELIVERY_COMPOSING)
        assertEquals("First", ShadowInputMethodService.composingText)
        listener.partial("wait", Wire.DELIVERY_HELD)
        assertEquals("", ShadowInputMethodService.text)
        listener.partial("draft", Wire.DELIVERY_DRAFT)
        listener.result(Transcript("message", "message", Wire.FLAG_STAGED))
        assertEquals("", ShadowInputMethodService.text)
        listener.result(Transcript("edited", "message", Wire.FLAG_STAGED))
        dictation.onInsert()
        dictation.onInsert()
        assertEquals("Edited", ShadowInputMethodService.text)
    }

    @Test
    fun noLearningNeverReadsContextOrPreviews() {
        startField()
        ShadowInputMethodService.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        val reads = ShadowInputMethodService.surroundingReads
        val listener = beginDictation()
        listener.partial("private", Wire.DELIVERY_COMPOSING)
        assertEquals("", ShadowInputMethodService.text)
        listener.result(Transcript("private", "direct", Wire.FLAG_EPHEMERAL))
        assertEquals("private", ShadowInputMethodService.text)
        assertEquals(reads, ShadowInputMethodService.surroundingReads)
        assertFalse(suggestionStripView.isDictationActionVisible)
    }

    @Test
    fun passwordRejectsDictation() {
        startField()
        ShadowInputMethodService.currentInputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        assertNull(DictationEditor.capture(latinIME, 12))
    }

    @Test
    fun dismissButtonAndFurtherTypingDismissPill() {
        startField(backspaceUndo = false)

        simulateDictation("first take")
        assertTrue(suggestionStripView.isDictationActionVisible)
        val dismiss = findDismissButton()
        assertNotNull(dismiss)
        dismiss.performClick()
        assertFalse(suggestionStripView.isDictationActionVisible)
        assertEquals("First take", ShadowInputMethodService.text)

        simulateDictation("second take")
        assertTrue(suggestionStripView.isDictationActionVisible)
        latinIME.onStartBatchInput()
        assertFalse(suggestionStripView.isDictationActionVisible, "Starting a swipe must dismiss the dictation pill")
        assertNull(findPillTextView())
    }

    @Test
    fun stopRecordingHidesPanelImmediatelyAndAcceptsFinalResult() {
        startField()
        val listener = beginDictation()
        val stateClass = DictationController::class.java.declaredClasses.first { it.simpleName == "State" }
        val recordingState = stateClass.enumConstants!!.first { (it as Enum<*>).name == "RECORDING" }
        property("state").set(dictation, recordingState)
        val panel = VoiceInputView(latinIME, dictation)
        property("panel").set(dictation, panel)

        listener.partial("hallo welt", Wire.DELIVERY_COMPOSING)
        assertEquals("Hallo welt", ShadowInputMethodService.composingText)

        dictation.onMicTapped()
        assertNull(property("panel").get(dictation), "Stopping a recording must immediately return to the typing keyboard")

        listener.result(Transcript("Hallo Welt.", "direct", 0))
        assertEquals("Hallo Welt.", ShadowInputMethodService.text)
        assertTrue(suggestionStripView.isDictationActionVisible)
    }

    @Test
    fun typingWhileFinalizingKeepsLivePreviewInsteadOfDeletingIt() {
        startField()
        val listener = beginDictation()
        val stateClass = DictationController::class.java.declaredClasses.first { it.simpleName == "State" }
        val recordingState = stateClass.enumConstants!!.first { (it as Enum<*>).name == "RECORDING" }
        property("state").set(dictation, recordingState)

        listener.partial("live preview", Wire.DELIVERY_COMPOSING)
        assertEquals("Live preview", ShadowInputMethodService.composingText)

        dictation.onMicTapped()
        dictation.onOtherInput()
        assertEquals("Live preview", ShadowInputMethodService.text)
        assertEquals("", ShadowInputMethodService.composingText)
    }
}
