// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.RichInputConnection
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.InputTypeUtils

/** Snapshot the field before binding. IDs alone are frequently zero or reused by editor hosts. */
internal class DictationEditor private constructor(
    private val ime: LatinIME,
    private val generation: Long,
    info: EditorInfo,
    private val connection: InputConnection,
    val ephemeral: Boolean,
) {
    private val pkg = info.packageName
    private val field = info.fieldId
    private val type = info.inputType
    private val options = info.imeOptions
    private val actionId = info.actionId
    private val boundary = Settings.getValues().let {
        if (it.mLocale.language == "de" || it.mSecondaryLocales.any { locale -> locale.language == "de" })
            TextJoiner.Boundary.PRESERVE_CASE else TextJoiner.Boundary.SENTENCE_CASE
    }
    private lateinit var cache: RichInputConnection
    private var before = ""
    private var composing = false
    private var committed = false

    companion object {
        private fun privateField(info: EditorInfo) =
            info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0 ||
                Settings.getValues().mIncognitoModeEnabled

        fun capture(ime: LatinIME, generation: Long): DictationEditor? {
            val info = ime.currentInputEditorInfo ?: return null
            if (InputTypeUtils.isAnyPasswordInputType(info.inputType) || Settings.getValues().mInputAttributes.mIsPasswordField)
                return null
            val connection = ime.currentInputConnection ?: return null
            return DictationEditor(ime, generation, info, connection, privateField(info))
        }
    }

    fun current(now: Long): Boolean {
        val info = ime.currentInputEditorInfo ?: return false
        return generation == now && connection === ime.currentInputConnection &&
            pkg == info.packageName && field == info.fieldId && type == info.inputType &&
            options == info.imeOptions && actionId == info.actionId && ephemeral == privateField(info)
    }

    fun begin() {
        cache = ime.beginDictation()
        connection.finishComposingText()
        if (!ephemeral) before = connection.getTextBeforeCursor(64, 0)?.toString().orEmpty()
    }

    private fun join(text: String) = if (ephemeral) text else TextJoiner.join(before, text, boundary)

    fun preview(text: String) {
        if (committed || ephemeral) return
        val joined = join(text)
        if (joined.isEmpty()) return clearPreview()
        composing = cache.replaceDictation(connection, joined, true) || composing
    }

    fun clearPreview() {
        if (composing) {
            cache.replaceDictation(connection, "", false)
            composing = false
        }
    }

    /** Leaves any live composing preview committed in the editor instead of deleting it. */
    fun keepPreview() {
        if (composing) {
            connection.finishComposingText()
            composing = false
            committed = true
        }
    }

    fun commit(result: Transcript, now: Long): String? {
        if (committed || !current(now) || result.text.isBlank()) return null
        committed = true
        val text = join(result.text)
        if (!cache.replaceDictation(connection, text, false)) return null
        composing = false
        if (result.insertAction && !ephemeral && current(now)) {
            val action = if (actionId != 0) actionId else options and EditorInfo.IME_MASK_ACTION
            if (actionId != 0 || action > EditorInfo.IME_ACTION_NONE) connection.performEditorAction(action)
        }
        return text
    }
}
