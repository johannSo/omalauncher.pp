package dev.omalauncher.pp.ui

import android.Manifest
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.omalauncher.pp.R
import dev.omalauncher.pp.Runtime

/**
 * Settings › linux › phone storage ([dev.omalauncher.pp.linux.PhoneStorage]): the phone's files at /sdcard and
 * ~/storage in Linux, on or off. Turning it on asks Android for all files access first (the storage permission on
 * Android 10), from its own settings page; coming back from there checks again.
 */
@Composable
internal fun PhoneStorageRow(runtime: Runtime) {
    val storage = runtime.storage
    val context = LocalContext.current
    // Allowed (or taken back) in Android's settings while away.
    LifecycleResumeEffect(Unit) {
        storage.recheck()
        onPauseOrDispose {}
    }
    val askLegacy = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { storage.recheck() }
    val allow: () -> Unit = {
        val pages = storage.permissionPages()
        if (pages.isEmpty()) {
            askLegacy.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            // The first page Android has; some phones lack the one for a single app.
            pages.firstOrNull { page -> runCatching { context.startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
        }
    }
    val status =
        when {
            storage.on -> stringResource(R.string.phone_storage_on)
            storage.wanted -> stringResource(R.string.phone_storage_waiting)
            else -> stringResource(R.string.phone_storage_offer)
        }
    Column(Modifier.card(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                BasicText(stringResource(R.string.phone_storage_title), style = Mono.copy(fontSize = TextSize.Item))
                BasicText(status, style = Mono.copy(color = if (storage.on) Palette.green else Palette.muted, fontSize = TextSize.Small))
            }
            val passed = Modifier.takesPassedKeys().passesKeys()
            when {
                storage.on -> BracketAction(stringResource(R.string.phone_storage_turn_off), Palette.red, passed, storage::turnOff)
                storage.wanted -> {
                    BracketAction(stringResource(R.string.phone_storage_allow), Palette.accent, passed, allow)
                    BracketAction(stringResource(R.string.phone_storage_turn_off), Palette.muted, passed, storage::turnOff)
                }
                else ->
                    BracketAction(stringResource(R.string.phone_storage_turn_on), Palette.accent, passed) {
                        storage.turnOn()
                        if (!storage.granted) allow()
                    }
            }
        }
        if (storage.wanted) {
            BasicText(
                stringResource(if (storage.on) R.string.phone_storage_on_body else R.string.phone_storage_waiting_body),
                style = Mono.copy(color = Palette.muted, fontSize = TextSize.Small),
            )
        }
    }
}
