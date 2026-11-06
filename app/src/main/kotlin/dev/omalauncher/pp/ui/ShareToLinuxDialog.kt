package dev.omalauncher.pp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.omalauncher.pp.R
import dev.omalauncher.pp.linux.LinuxInbox
import dev.omalauncher.pp.linux.Shared

/** Where the share to Linux is: waiting for the user, copying, waiting for Linux and the agent, or failed. */
sealed interface ShareToLinuxState {
    data object Asking : ShareToLinuxState

    data object Saving : ShareToLinuxState

    data object Starting : ShareToLinuxState

    data object Failed : ShareToLinuxState
}

/**
 * Asks what to do with what was shared ([dev.omalauncher.pp.ShareToLinuxActivity]): save it to ~/Inbox, or ask
 * [agent] about it, with a field for what to ask. Without Linux it only says so; without an agent, it only saves.
 */
@Composable
internal fun ShareToLinuxDialog(
    shared: Shared,
    /** The files' names, once read; null meanwhile. */
    names: List<String>?,
    linux: Boolean,
    /** The default agent's name; null with none installed. */
    agent: String?,
    state: ShareToLinuxState,
    onSave: () -> Unit,
    onAsk: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var request by rememberSaveable { mutableStateOf("") }
    val busy = state == ShareToLinuxState.Saving || state == ShareToLinuxState.Starting
    DialogFrame(onDismiss = { if (!busy) onDismiss() }) {
        BasicText(stringResource(R.string.share_linux_title), style = Mono.copy(fontSize = TextSize.Title))
        if (!linux) {
            BasicText(stringResource(R.string.share_linux_no_linux), style = Mono.copy(color = Palette.red))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                BracketAction(stringResource(R.string.share_linux_cancel), Palette.muted, onClick = onDismiss)
            }
            return@DialogFrame
        }
        What(shared, names)
        BasicText(
            stringResource(R.string.share_linux_where, "~/${LinuxInbox.DIR}"),
            style = Mono.copy(color = Palette.muted, fontSize = TextSize.Small),
        )
        if (agent != null) {
            BasicTextField(
                value = request,
                onValueChange = { request = it },
                enabled = !busy,
                minLines = 2,
                textStyle = Mono.copy(color = Palette.foreground),
                cursorBrush = SolidColor(Palette.accent),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                decorationBox = { field ->
                    if (request.isEmpty()) BasicText(stringResource(R.string.share_linux_ask_hint, agent), style = Mono.copy(color = Palette.muted))
                    field()
                },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 200.dp)
                        .frame(1.dp, Palette.border, radius = 12.dp)
                        .background(Palette.background)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        when (state) {
            ShareToLinuxState.Saving -> BasicText(stringResource(R.string.share_linux_saving), style = Mono.copy(color = Palette.muted))
            ShareToLinuxState.Starting -> BasicText(stringResource(R.string.share_linux_starting, agent.orEmpty()), style = Mono.copy(color = Palette.muted))
            ShareToLinuxState.Failed -> BasicText(stringResource(R.string.share_linux_failed), style = Mono.copy(color = Palette.red))
            ShareToLinuxState.Asking -> {}
        }
        if (!busy) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                BracketAction(stringResource(R.string.share_linux_cancel), Palette.muted, onClick = onDismiss)
                BracketAction(stringResource(R.string.share_linux_save), if (agent == null) Palette.accent else Palette.foreground, onClick = onSave)
                if (agent != null) BracketAction(stringResource(R.string.share_linux_ask, agent), Palette.accent) { onAsk(request) }
            }
        }
    }
}

/** The files by name (the first few), or the start of the text. */
@Composable
private fun What(
    shared: Shared,
    names: List<String>?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (shared.uris.isNotEmpty()) {
            val shown = names.orEmpty().take(SHOWN)
            for (name in shown) BasicText(name, style = Mono.copy(fontSize = TextSize.Large), maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            val more = shared.uris.size - shown.size
            if (more > 0) BasicText(pluralStringResource(R.plurals.share_linux_more, more, more), style = Mono.copy(color = Palette.muted))
        }
        val text = shared.text?.trim()?.takeIf(String::isNotEmpty)
        if (text != null) BasicText(text, style = Mono.copy(color = Palette.muted), maxLines = 4, overflow = TextOverflow.Ellipsis)
    }
}

private const val SHOWN = 3
