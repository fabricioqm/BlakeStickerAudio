package dev.blakestickeraudio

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
        setContent { BlakeStickerTheme { AppNavigation(incoming) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    private fun receive(intent: Intent) {
        incoming.value = when (intent.action) {
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { Incoming.Media(listOf(it)) }
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.takeIf { it.isNotEmpty() }?.let { Incoming.Media(it.take(30)) }
            Intent.ACTION_VIEW -> intent.data?.let { Incoming.Document(it) }
            else -> null
        } ?: return
    }
}
