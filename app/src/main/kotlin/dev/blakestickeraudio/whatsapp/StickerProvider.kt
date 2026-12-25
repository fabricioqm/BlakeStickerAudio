package dev.blakestickeraudio.whatsapp

import android.content.ContentProvider
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import dev.blakestickeraudio.data.PackWithStickers
import dev.blakestickeraudio.data.Sticker
import dev.blakestickeraudio.data.WhatsApp
import dev.blakestickeraudio.data.WhatsAppCopies
import dev.blakestickeraudio.graph
import dev.blakestickeraudio.model.WhatsAppRules
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileNotFoundException

/**
 * Hands the packs over to WhatsApp. Column names and addresses are fixed by WhatsApp and must not change:
 * https://github.com/WhatsApp/stickers/tree/main/Android
 *
 * Only packs WhatsApp would accept are offered, since a single invalid one could make it reject the others.
 *
 * The permission of the manifest is the one WhatsApp requires, but it does not protect anything by itself: any app can
 * declare it and give it to itself. That is why who asks is also checked here.
 */
class StickerProvider : ContentProvider() {
    private class Offer(
        val identifier: String, val name: String, val pack: PackWithStickers, val part: WhatsAppRules.PackPart<Sticker>, val contents: String,
    )

    override fun onCreate() = true

    private val authority get() = "${context!!.packageName}.stickers"

    /** Stickers hold the user's photos and voice: only WhatsApp, or the app itself, can read them. */
    private fun checkCaller() {
        // Android has already verified that this name belongs to whoever is calling.
        if (Binder.getCallingUid() != Process.myUid() && !WhatsApp.isWhatsApp(callingPackage)) throw SecurityException("Only WhatsApp can read the stickers")
    }

    private fun offer(identifier: String): Offer? = runBlocking {
        // Identifier = pack id + "-" + part key.
        val pack = context!!.graph.library.runCatching { pack(identifier.substringBeforeLast('-')) }.getOrNull() ?: return@runBlocking null
        offers(pack).firstOrNull { it.identifier == identifier }
    }

    private fun offers(pack: PackWithStickers): List<Offer> {
        val parts = pack.parts
        return parts.filter { it.isReady }
            .map { Offer("${pack.pack.id}-${it.key}", WhatsApp.partName(pack.pack, parts, it), pack, it, WhatsAppCopies.contentsOf(pack, parts, it)) }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor {
        checkCaller()
        val path = uri.pathSegments
        val cursor = when {
            path == listOf("metadata") -> packs(runBlocking { context!!.graph.library.packs.first() }.flatMap(::offers))
            path.size == 2 && path[0] == "metadata" -> packs(listOfNotNull(offer(path[1])))
            path.size == 2 && path[0] == "stickers" -> offer(path[1]).let { offer ->
                callingPackage?.takeIf { offer != null && WhatsApp.isWhatsApp(it) }?.let { context!!.graph.whatsApp.copies.read(it, offer!!.identifier, offer.contents) }
                stickers(offer)
            }
            else -> throw IllegalArgumentException("Unknown URI: $uri")
        }
        cursor.setNotificationUri(context!!.contentResolver, uri)
        return cursor
    }

    private fun packs(offers: List<Offer>) = MatrixCursor(
        arrayOf(
            "sticker_pack_identifier", "sticker_pack_name", "sticker_pack_publisher", "sticker_pack_icon", "android_play_store_link",
            "ios_app_download_link", "sticker_pack_publisher_email", "sticker_pack_publisher_website", "sticker_pack_privacy_policy_website",
            "sticker_pack_license_agreement_website", "image_data_version", "whatsapp_will_not_cache_stickers", "animated_sticker_pack",
        ),
    ).apply {
        for (offer in offers) {
            addRow(
                arrayOf<Any>(
                    offer.identifier, offer.name, offer.pack.pack.publisher, TRAY, "", "", "", "", "", "",
                    offer.pack.pack.version.toString(), 0, if (offer.part.animated) 1 else 0,
                ),
            )
        }
    }

    private fun stickers(offer: Offer?) =
        MatrixCursor(arrayOf("sticker_file_name", "sticker_emoji", "sticker_accessibility_text", "sticker_sound_file_name")).apply {
            for (sticker in offer?.part?.stickers.orEmpty()) {
                addRow(
                    arrayOf<Any?>(
                        "${sticker.id}.webp", sticker.emojis.ifBlank { DEFAULT_EMOJI }, sticker.name.take(120),
                        // Official sound, played when the sticker is tapped. Older versions of WhatsApp ignore this column.
                        if (sticker.hasSound && isValidSound(sticker)) "${sticker.id}.opus" else null,
                    ),
                )
            }
        }

    private fun isValidSound(sticker: Sticker) =
        sticker.soundBytes <= WhatsAppRules.SOUND_MAX_BYTES && sticker.soundMs in 1..WhatsAppRules.SOUND_MAX_MS

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
        checkCaller()
        // Android asks for the permission to read only when a file is opened to be read.
        if (mode != "r") throw FileNotFoundException("Stickers are read-only")
        val path = uri.pathSegments
        if (path.size != 3 || path[0] != "stickers_asset") throw FileNotFoundException("$uri")
        val offer = offer(path[1]) ?: throw FileNotFoundException("$uri")
        val library = context!!.graph.library
        val name = path[2]
        val file: File = if (name == TRAY) {
            File(context!!.cacheDir, "tray/${offer.pack.pack.id}-${offer.pack.pack.version}.png").also { icon ->
                if (!icon.exists()) {
                    icon.parentFile?.mkdirs()
                    icon.writeBytes(library.trayIcon(offer.pack) ?: throw FileNotFoundException("$uri"))
                }
            }
        } else {
            // Only files of stickers that belong to the pack can be read.
            val sticker = offer.part.stickers.firstOrNull { it.id == name.substringBeforeLast('.') } ?: throw FileNotFoundException("$uri")
            when (name.substringAfterLast('.')) {
                "webp" -> library.image(sticker.id)
                "opus" -> library.sound(sticker.id)
                else -> throw FileNotFoundException("$uri")
            }
        }
        return AssetFileDescriptor(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), 0, file.length())
    }

    override fun getType(uri: Uri): String {
        val path = uri.pathSegments
        return when {
            path == listOf("metadata") -> "vnd.android.cursor.dir/vnd.$authority.metadata"
            path.firstOrNull() == "metadata" -> "vnd.android.cursor.item/vnd.$authority.metadata"
            path.firstOrNull() == "stickers" -> "vnd.android.cursor.dir/vnd.$authority.stickers"
            path.lastOrNull().orEmpty().endsWith(".opus") -> "audio/ogg"
            path.lastOrNull().orEmpty().endsWith(".webp") -> "image/webp"
            path.lastOrNull() == TRAY -> "image/png"
            else -> throw IllegalArgumentException("Unknown URI: $uri")
        }
    }

    override fun insert(uri: Uri, values: ContentValues?) = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = throw UnsupportedOperationException()

    private companion object {
        const val TRAY = "tray.png"
        const val DEFAULT_EMOJI = "😀"
    }
}
