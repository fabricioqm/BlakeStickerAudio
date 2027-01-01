package dev.blakestickeraudio.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.SettingsBackupRestore
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.blakestickeraudio.data.AutomaticCopy
import dev.blakestickeraudio.design.ActionRow
import dev.blakestickeraudio.design.Hint
import dev.blakestickeraudio.design.Sheet
import dev.blakestickeraudio.graph
import java.io.File

/** The ways to get back what was lost with another installation of the app. */
@Composable
fun RecoverSheet(onDismiss: () -> Unit, onCopy: (Uri) -> Unit, onWhatsApp: (List<Uri>) -> Unit) {
    val copy = rememberLauncherForActivityResult(OpenCopy()) { uri ->
        if (uri != null) {
            onDismiss()
            onCopy(uri)
        }
    }
    val stickers = rememberLauncherForActivityResult(OpenWhatsAppStickers()) { uris ->
        if (uris.isNotEmpty()) {
            onDismiss()
            onWhatsApp(uris)
        }
    }
    Sheet(onDismiss, "Recuperar mis stickers") {
        ActionRow(
            Icons.Rounded.SettingsBackupRestore, "Desde una copia de seguridad", { copy.launch(arrayOf("*/*")) },
            detail = "Vuelve todo: stickers, sonidos, paquetes y proyectos. La automática está en Descargas/BlakeStickerAudio. Lo que ya tienes no se toca.",
        )
        ActionRow(
            Icons.AutoMirrored.Rounded.Chat, "Desde WhatsApp", { stickers.launch(arrayOf("image/webp")) },
            detail = "Abre la carpeta donde WhatsApp guarda los que has enviado o recibido. Mantén pulsado uno para elegir varios.",
        )
        Hint(
            "¿Falta alguno? Envíatelo en WhatsApp a tu propio chat y vuelve a mirar. Desde ahí vuelve la imagen, sin su sonido ni su proyecto.",
            Modifier.padding(top = 6.dp),
        )
    }
}

/** Android's own file picker, which needs no permission, opened where WhatsApp keeps the stickers of the chats. */
private class OpenWhatsAppStickers : ActivityResultContracts.OpenMultipleDocuments() {
    override fun createIntent(context: Context, input: Array<String>): Intent {
        val business = context.graph.whatsApp.installed().map { it.packageName } == listOf("com.whatsapp.w4b")
        val folder = if (business) "com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Stickers" else "com.whatsapp/WhatsApp/Media/WhatsApp Stickers"
        return super.createIntent(context, input).startingIn("Android/media/$folder")
    }
}

/** Without a place to start from, Android proposes the last one, which may be the folder of WhatsApp. */
class SaveCopy : ActivityResultContracts.CreateDocument("application/octet-stream") {
    override fun createIntent(context: Context, input: String) = super.createIntent(context, input).startingIn("Download")
}

private class OpenCopy : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent {
        // Where the automatic copies are, if there has been any. Without that folder, Android would open the last one used.
        val automatic = @Suppress("DEPRECATION") File(Environment.getExternalStorageDirectory(), AutomaticCopy.FOLDER).isDirectory
        return super.createIntent(context, input).startingIn(if (automatic) AutomaticCopy.FOLDER else Environment.DIRECTORY_DOWNLOADS)
    }
}

private fun Intent.startingIn(folder: String): Intent =
    putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$folder"))
