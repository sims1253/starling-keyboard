// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.screens

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.Theme
import helium314.keyboard.latin.utils.previewDark
import helium314.keyboard.latin.voice.DictationController
import helium314.keyboard.latin.voice.StarlingTarget
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.Setting
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.settings.initPreview
import helium314.keyboard.settings.preferences.ListPreference
import helium314.keyboard.settings.preferences.SwitchPreference

enum class DictationStatus {
    READY,
    RECOGNITION_ONLY,
    NOT_INSTALLED,
    UNSUPPORTED,
}

fun checkDictationStatus(context: Context): DictationStatus {
    if (!DictationController.supported) return DictationStatus.UNSUPPORTED
    return when (StarlingTarget.discover(context, ephemeral = false)?.signed) {
        true -> DictationStatus.READY
        false -> DictationStatus.RECOGNITION_ONLY
        null -> DictationStatus.NOT_INSTALLED
    }
}

@Composable
fun dictationShortSummary(status: DictationStatus): String = when (status) {
    DictationStatus.READY -> stringResource(R.string.dictation_status_ready_short)
    DictationStatus.RECOGNITION_ONLY -> stringResource(R.string.dictation_status_unavailable_short)
    DictationStatus.NOT_INSTALLED -> stringResource(R.string.dictation_status_missing_short)
    DictationStatus.UNSUPPORTED -> stringResource(R.string.dictation_status_unsupported_short)
}

@Composable
fun VoiceDictationScreen(
    onClickBack: () -> Unit,
) {
    val ctx = LocalContext.current
    var dictationStatus by remember { mutableStateOf(checkDictationStatus(ctx)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        dictationStatus = checkDictationStatus(ctx)
    }
    val prefKeys = listOf(
        Settings.PREF_DICTATION_MODE,
        Settings.PREF_DICTATION_USE_BLUETOOTH_MIC,
        Settings.PREF_DICTATION_BACKSPACE_UNDO,
    )
    SearchSettingsScreen(
        onClickBack = onClickBack,
        title = stringResource(R.string.settings_screen_voice_dictation),
        settings = emptyList(),
    ) {
        Scaffold(contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)) { innerPadding ->
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(innerPadding)
            ) {
                DictationStatusCard(
                    status = dictationStatus,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                )
                prefKeys.forEach { key ->
                    SettingsActivity.settingsContainer[key]?.Preference()
                }
            }
        }
    }
}

@Composable
fun DictationStatusCard(
    status: DictationStatus,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val containerColor = when (status) {
        DictationStatus.READY -> colors.secondaryContainer
        DictationStatus.UNSUPPORTED -> colors.surfaceContainerLow
        DictationStatus.RECOGNITION_ONLY, DictationStatus.NOT_INSTALLED -> colors.surfaceContainer
    }
    val contentColor = when (status) {
        DictationStatus.READY -> colors.onSecondaryContainer
        else -> colors.onSurface
    }
    val title = when (status) {
        DictationStatus.READY -> stringResource(R.string.dictation_status_ready_title)
        DictationStatus.RECOGNITION_ONLY -> stringResource(R.string.voice_signature_mismatch)
        DictationStatus.NOT_INSTALLED -> stringResource(R.string.voice_starling_missing)
        DictationStatus.UNSUPPORTED -> stringResource(R.string.dictation_status_unsupported_short)
    }
    val detail = when (status) {
        DictationStatus.READY -> stringResource(R.string.dictation_status_ready_summary)
        DictationStatus.RECOGNITION_ONLY -> stringResource(R.string.dictation_status_recognition_detail)
        DictationStatus.NOT_INSTALLED -> stringResource(R.string.voice_starling_missing_detail)
        DictationStatus.UNSUPPORTED -> null
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
        contentColor = contentColor,
        border = if (status == DictationStatus.READY) null else BorderStroke(1.dp, colors.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            if (detail != null) Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = if (status == DictationStatus.READY) contentColor else colors.onSurfaceVariant
            )
        }
    }
}

fun createVoiceDictationSettings(context: Context) = listOf(
    Setting(context, Settings.PREF_DICTATION_MODE, R.string.dictation_mode) {
        val modes = listOf(
            stringResource(R.string.dictation_mode_default) to Defaults.PREF_DICTATION_MODE,
            stringResource(R.string.dictation_mode_direct) to "direct",
            stringResource(R.string.dictation_mode_draft) to "draft",
            stringResource(R.string.dictation_mode_message) to "message",
        )
        ListPreference(it, modes, Defaults.PREF_DICTATION_MODE)
    },
    Setting(
        context, Settings.PREF_DICTATION_USE_BLUETOOTH_MIC,
        R.string.dictation_use_bluetooth_mic, R.string.dictation_use_bluetooth_mic_summary
    ) {
        SwitchPreference(it, Defaults.PREF_DICTATION_USE_BLUETOOTH_MIC)
    },
    Setting(
        context, Settings.PREF_DICTATION_BACKSPACE_UNDO,
        R.string.dictation_backspace_undo, R.string.dictation_backspace_undo_summary
    ) {
        SwitchPreference(it, Defaults.PREF_DICTATION_BACKSPACE_UNDO)
    },
)

@Preview
@Composable
private fun Preview() {
    initPreview(LocalContext.current)
    Theme(previewDark) {
        Surface {
            VoiceDictationScreen { }
        }
    }
}
