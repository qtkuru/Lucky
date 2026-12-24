package com.jhaiian.lucky.ui.settings

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SettingsBackupRestore
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jhaiian.lucky.R
import com.jhaiian.lucky.app.LuckyApplication
import com.jhaiian.lucky.customtheme.CUSTOM_THEME_REVISION_PREF
import com.jhaiian.lucky.data.LuckyPrefs
import com.jhaiian.lucky.data.Profiles
import com.jhaiian.lucky.data.SettingsBackup
import com.jhaiian.lucky.ui.components.ChoiceRow
import com.jhaiian.lucky.ui.components.DialogButtonRole
import com.jhaiian.lucky.ui.components.DialogCard
import com.jhaiian.lucky.ui.components.LuckyDialog
import com.jhaiian.lucky.ui.components.LuckyTextButton
import com.jhaiian.lucky.ui.components.rememberHaptics
import com.jhaiian.lucky.ui.player.SidePanelPin
import com.jhaiian.lucky.ui.theme.LocalLuckyColors
import com.jhaiian.lucky.util.LocaleHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class BackupActions(
    val export: () -> Unit,
    val import: () -> Unit,
    val busy: Boolean,
    val dialog: @Composable () -> Unit
)

@Composable
internal fun rememberBackup(): BackupActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val activity = rememberLuckyActivity()
    val prefs = remember { LuckyPrefs.get(context) }
    var busy by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<SettingsBackup.Preview?>(null) }
    var mode by remember { mutableStateOf(SettingsBackup.Mode.REPLACE) }

    fun tell(@StringRes message: Int) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()

    fun appearance() = listOf(
        prefs.getString(LuckyPrefs.THEME, null),
        prefs.getString(LuckyPrefs.ACCENT, null),
        prefs.getString(LuckyPrefs.SURFACE_INTENSITY, null),
        prefs.getString(LocaleHelper.PREF_APP_LANGUAGE, null),
        prefs.getLong(CUSTOM_THEME_REVISION_PREF, 0L)
    )

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(SettingsBackup.MIME_TYPE)) { uri ->
        if (uri != null) {
            scope.launch {
                busy = true
                val saved = withContext(Dispatchers.IO) { SettingsBackup.write(context, uri) }
                busy = false
                tell(if (saved) R.string.backup_exported else R.string.backup_export_failed)
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                busy = true
                val result = withContext(Dispatchers.IO) { SettingsBackup.read(context, uri) }
                busy = false
                when (result) {
                    is SettingsBackup.ReadResult.Ready -> {
                        mode = SettingsBackup.Mode.REPLACE
                        preview = result.preview
                    }
                    is SettingsBackup.ReadResult.Failed -> tell(
                        when (result.reason) {
                            SettingsBackup.Failure.NOT_A_BACKUP -> R.string.backup_error_not_backup
                            SettingsBackup.Failure.TOO_NEW -> R.string.backup_error_too_new
                            SettingsBackup.Failure.UNREADABLE -> R.string.backup_error_unreadable
                        }
                    )
                }
            }
        }
    }

    return BackupActions(
        export = { exportLauncher.launch(SettingsBackup.FILE_NAME) },
        import = { importLauncher.launch(arrayOf("*/*")) },
        busy = busy,
        dialog = {
            BackupPreviewDialog(
                preview = preview,
                mode = mode,
                onMode = { mode = it },
                onDismiss = { preview = null },
                onConfirm = {
                    val chosen = preview ?: return@BackupPreviewDialog
                    val selected = mode
                    val before = appearance()
                    preview = null
                    scope.launch {
                        busy = true
                        val skipped = withContext(Dispatchers.IO) { SettingsBackup.apply(context, chosen.backup, selected) }
                        busy = false
                        SidePanelPin.load(prefs)
                        if (skipped > 0) {
                            Toast.makeText(
                                context,
                                context.resources.getQuantityString(R.plurals.backup_imported_skipped, skipped, skipped, Profiles.MAX_PROFILES),
                                Toast.LENGTH_LONG
                            ).show()
                        } else {
                            tell(R.string.backup_imported)
                        }
                        if (appearance() != before) {
                            (activity?.application as? LuckyApplication)?.applyNightMode()
                            activity?.recreate()
                        }
                    }
                }
            )
        }
    )
}

@Composable
private fun BackupPreviewDialog(
    preview: SettingsBackup.Preview?,
    mode: SettingsBackup.Mode,
    onMode: (SettingsBackup.Mode) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val colors = LocalLuckyColors.current
    val haptics = rememberHaptics()
    var lastPreview by remember { mutableStateOf(preview) }
    if (preview != null) lastPreview = preview
    val shown = lastPreview
    LuckyDialog(visible = preview != null, onDismiss = onDismiss) {
        if (shown == null) return@LuckyDialog
        val missing = shown.missingFonts(mode)
        DialogCard(
            icon = Icons.Rounded.SettingsBackupRestore,
            title = stringResource(R.string.backup_preview_title),
            onClose = onDismiss,
            modifier = Modifier
                .windowInsetsPadding(WindowInsets.systemBars)
                .padding(vertical = 16.dp)
        ) {
            Column(
                Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp, vertical = 14.dp)
            ) {
                Text(
                    stringResource(R.string.backup_preview_intro),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.secondaryText
                )
                listOf(
                    pluralStringResource(R.plurals.backup_count_settings, shown.settingCount, shown.settingCount),
                    pluralStringResource(R.plurals.backup_count_themes, shown.themeCount, shown.themeCount),
                    pluralStringResource(R.plurals.backup_count_profiles, shown.profileCount, shown.profileCount)
                ).forEach { line ->
                    Text(
                        line,
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.onSurface,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
                Column(Modifier.padding(top = 14.dp)) {
                    ChoiceRow(
                        label = stringResource(R.string.backup_mode_replace),
                        detail = stringResource(R.string.backup_mode_replace_detail),
                        selected = mode == SettingsBackup.Mode.REPLACE,
                        onClick = {
                            haptics.tick()
                            onMode(SettingsBackup.Mode.REPLACE)
                        }
                    )
                    ChoiceRow(
                        label = stringResource(R.string.backup_mode_merge),
                        detail = stringResource(R.string.backup_mode_merge_detail),
                        selected = mode == SettingsBackup.Mode.MERGE,
                        onClick = {
                            haptics.tick()
                            onMode(SettingsBackup.Mode.MERGE)
                        }
                    )
                }
                if (missing.isNotEmpty()) {
                    Text(
                        stringResource(R.string.backup_missing_fonts, missing.joinToString(", ")),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.secondaryText,
                        modifier = Modifier.padding(top = 12.dp)
                    )
                }
            }
            DialogActions {
                LuckyTextButton(
                    label = stringResource(R.string.settings_action_cancel),
                    role = DialogButtonRole.SECONDARY,
                    onClick = onDismiss
                )
                LuckyTextButton(
                    label = stringResource(R.string.backup_import_action),
                    onClick = onConfirm
                )
            }
        }
    }
}
