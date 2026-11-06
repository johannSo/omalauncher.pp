package dev.omalauncher.pp

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.lifecycleScope
import dev.omalauncher.pp.linux.LinuxInbox
import dev.omalauncher.pp.linux.Proot
import dev.omalauncher.pp.linux.Shared
import dev.omalauncher.pp.linux.agentInvocation
import dev.omalauncher.pp.tiles.QuickTiles
import dev.omalauncher.pp.ui.KeyIndicated
import dev.omalauncher.pp.ui.SettingsPage
import dev.omalauncher.pp.ui.ShareToLinuxDialog
import dev.omalauncher.pp.ui.ShareToLinuxState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Linux" in the share sheet: files, photos, links and text shared from any app go into ~/Inbox in Linux
 * ([LinuxInbox]), or to the coding agent with what the user asks it, which opens in a terminal with the saved files'
 * paths in its prompt. Only in the share sheet while Linux is installed ([LinuxInbox.shareTarget]).
 */
class ShareToLinuxActivity : ComponentActivity() {
    private val runtime get() = (application as App).runtime

    private var state by mutableStateOf<ShareToLinuxState>(ShareToLinuxState.Asking)

    /** In the language picked in settings. */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        AppLanguage.applyTo(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val shared = shared(intent)
        if (shared == null || (shared.uris.isEmpty() && shared.text.isNullOrBlank())) {
            finish()
            return
        }
        val inbox = LinuxInbox(this, runtime.proot)
        val agent = runtime.agents.default
        setContent {
            KeyIndicated {
                val names by produceState<List<String>?>(null) { value = withContext(Dispatchers.IO) { shared.uris.map { inbox.displayName(it) ?: "?" } } }
                ShareToLinuxDialog(
                    shared = shared,
                    names = names,
                    linux = runtime.proot.home.isDirectory,
                    agent = agent?.name,
                    state = state,
                    onSave = { save(inbox, shared) },
                    onAsk = { request -> ask(inbox, shared, request) },
                    onDismiss = ::finish,
                )
            }
        }
    }

    /** Into the inbox, text too; a toast says where. */
    private fun save(
        inbox: LinuxInbox,
        shared: Shared,
    ) {
        state = ShareToLinuxState.Saving
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) { runCatching { inbox.save(shared, textToo = true) } }
            saved
                .onSuccess { paths ->
                    val where = if (paths.size == 1) paths[0].replaceFirst(Proot.GUEST_HOME, "~") else "~/${LinuxInbox.DIR}"
                    Toast.makeText(applicationContext, getString(R.string.share_linux_saved, where), Toast.LENGTH_SHORT).show()
                    finish()
                }.onFailure { state = ShareToLinuxState.Failed }
        }
    }

    /**
     * Saves the files, brings Linux up and opens the agent on [request] in a terminal. The dialog stays until the
     * terminal's window is there: Android only lets an app open a window while one of its own shows.
     */
    private fun ask(
        inbox: LinuxInbox,
        shared: Shared,
        request: String,
    ) {
        val agent = runtime.agents.default ?: return
        state = ShareToLinuxState.Saving
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) { runCatching { inbox.save(shared, textToo = false) } }
            val files = saved.getOrNull()
            if (files == null) {
                state = ShareToLinuxState.Failed
                return@launch
            }
            state = ShareToLinuxState.Starting
            if (!QuickTiles.whenLinuxUp(runtime)) {
                runtime.openSettings(SettingsPage.Linux)
                return@launch finish()
            }
            val before = runtime.wm.appWindows.toSet()
            val prompt = LinuxInbox.prompt(request, files, shared.text)
            runtime.terminal("${agentInvocation(agent.bin, prompt)}; exec bash", SHARE_TERMINAL, agent)
            withTimeoutOrNull(WINDOW_WAIT_MS) { snapshotFlow { runtime.wm.appWindows.any { it !in before } }.first { it } }
            finish()
        }
    }

    private companion object {
        /** The agent's terminal's name, untranslated as the others are: its Wayland app_id is made from it. */
        const val SHARE_TERMINAL = "Shared"

        /** How long the dialog waits for the agent's window; foot takes a second or two, more on a cold Linux. */
        const val WINDOW_WAIT_MS = 30_000L

        /** What [intent] shares: its stream(s), and its text unless that's only the stream's own description. */
        fun shared(intent: Intent?): Shared? {
            intent ?: return null
            val uris =
                when (intent.action) {
                    Intent.ACTION_SEND -> listOfNotNull(stream(intent))
                    Intent.ACTION_SEND_MULTIPLE -> streams(intent)
                    else -> return null
                }
            val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            return Shared(uris.distinct(), text, intent.getStringExtra(Intent.EXTRA_SUBJECT))
        }

        @Suppress("DEPRECATION")
        private fun stream(intent: Intent): Uri? =
            if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else intent.getParcelableExtra(Intent.EXTRA_STREAM)

        @Suppress("DEPRECATION")
        private fun streams(intent: Intent): List<Uri> =
            (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) else intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM))
                .orEmpty()
    }
}
