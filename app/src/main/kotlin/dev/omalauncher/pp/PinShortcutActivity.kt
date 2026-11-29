package dev.omalauncher.pp

import android.content.pm.LauncherApps
import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import dev.omalauncher.pp.ui.KeyIndicated
import dev.omalauncher.pp.ui.LauncherDirection
import dev.omalauncher.pp.ui.home.PinShortcutDialog
import dev.omalauncher.pp.apps.shortcutLabel
import dev.omalauncher.pp.system.AppLanguage

/**
 * Asks before an app puts a shortcut on the home screen (ShortcutManager.requestPinShortcut): a website installed
 * from a browser, a chat, a contact. Android leaves asking to the default home app, and apps only offer shortcuts
 * when it can: without this, browsers don't install websites at all. Added, the shortcut goes on the home page last
 * shown, and into the drawer.
 */
class PinShortcutActivity : ComponentActivity() {
    private val runtime get() = (application as App).runtime

    /** In the language picked in settings. */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        AppLanguage.applyTo(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A plain Application while a backup or device transfer runs: no runtime to add the shortcut to.
        if (application !is App) {
            finish()
            return
        }
        val request =
            getSystemService(LauncherApps::class.java)
                .getPinItemRequest(intent)
                ?.takeIf { it.requestType == LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT && it.isValid }
        val info = request?.shortcutInfo
        val catalog = runtime.androidApps
        // The private space's apps stay off home, which shows while it's locked too.
        if (request == null || info == null || catalog.isPrivate(info.userHandle)) {
            finish()
            return
        }
        setContent {
            KeyIndicated {
                LauncherDirection {
                    PinShortcutDialog(
                        label = shortcutLabel(info),
                        from = catalog.apps.firstOrNull { it.component.packageName == info.`package` && it.user == info.userHandle }?.label,
                        loadIcon = { catalog.iconOf(info) },
                        onAdd = {
                            catalog.accept(request)?.let { runtime.widgets.shortcuts.addAndroidShortcut(it, runtime.widgets.activePage) }
                            finish()
                        },
                        onDismiss = ::finish,
                    )
                }
            }
        }
    }
}
