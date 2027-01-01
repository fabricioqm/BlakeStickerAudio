package dev.blakestickeraudio

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.IntentCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import dev.blakestickeraudio.design.BlakeStickerTheme
import dev.blakestickeraudio.ui.AppNavigation
import kotlinx.coroutines.flow.MutableStateFlow

/** Something another app sent: files to make a sticker from, or a pack or project to open. */
sealed interface Incoming {
    data class Media(val uris: List<Uri>) : Incoming
    data class Document(val uri: Uri) : Incoming
}

class MainActivity : ComponentActivity() {
    private val incoming = MutableStateFlow<Incoming?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        val transparent = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(transparent, transparent)
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) receive(intent)
        // Navigation looks for addresses of screens in the intent, and any app can send one.
        setIntent(Intent(Intent.ACTION_MAIN))
        setContent { BlakeStickerTheme { AppNavigation(incoming) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) CopyService.schedule(this)
    }

    private fun receive(intent: Intent) {
        // Reading what another app put in the intent can fail: it may not even be what it says.
        val uris = runCatching {
            when (intent.action) {
                Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
                Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                Intent.ACTION_VIEW -> listOfNotNull(intent.data)
                else -> emptyList()
            }
        }.getOrDefault(emptyList()).filter(::isForeign)
        if (uris.isEmpty()) return
        incoming.value = if (intent.action == Intent.ACTION_VIEW) Incoming.Document(uris.first()) else Incoming.Media(uris.take(30))
    }

    /**
     * Whether it is a file of another app. The files of this one are opened with its own permissions, so a path or an
     * address of its providers would let any app use the user's private files.
     */
    private fun isForeign(uri: Uri): Boolean {
        val authority = uri.authority?.substringAfterLast('@') ?: return false
        return uri.scheme == ContentResolver.SCHEME_CONTENT && !authority.startsWith("$packageName.")
    }
}
