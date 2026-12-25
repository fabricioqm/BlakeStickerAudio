package dev.blakestickeraudio.data

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import dev.blakestickeraudio.model.WhatsAppRules

/** Installed WhatsApp apps and what they accept. */
data class WhatsAppApp(val packageName: String, val label: String, val version: String) {
    val supportsSounds: Boolean get() = WhatsAppRules.supportsSounds(version)
}

/** Talks to WhatsApp only through the mechanism it documents: https://github.com/WhatsApp/stickers */
class WhatsApp(private val context: Context) {
    val authority = "${context.packageName}.stickers"
    val copies = WhatsAppCopies(context)

    fun installed(): List<WhatsAppApp> = APPS.mapNotNull { (id, label) ->
        runCatching {
            val info = context.packageManager.getPackageInfo(id, 0)
            WhatsAppApp(id, label, info.versionName.orEmpty()).takeIf { info.applicationInfo?.enabled == true }
        }.getOrNull()
    }

    /** Identifier of a WhatsApp pack: the app's pack plus the part of it (see [WhatsAppRules.split]). */
    fun identifier(packId: String, part: WhatsAppRules.PackPart<*>) = "$packId-${part.key}"

    /** Whether WhatsApp already has this pack. */
    fun isAdded(app: WhatsAppApp, identifier: String): Boolean = runCatching {
        val uri = Uri.Builder().scheme(ContentResolver.SCHEME_CONTENT)
            .authority("${app.packageName}.provider.sticker_whitelist_check").appendPath("is_whitelisted")
            .appendQueryParameter("authority", authority).appendQueryParameter("identifier", identifier).build()
        context.contentResolver.query(uri, null, null, null, null)?.use {
            it.moveToFirst() && it.getInt(it.getColumnIndexOrThrow("result")) == 1
        } ?: false
    }.getOrDefault(false)

    /** Opens WhatsApp's own confirmation to add the pack. */
    fun addIntent(app: WhatsAppApp, identifier: String, name: String): Intent =
        Intent("com.whatsapp.intent.action.ENABLE_STICKER_PACK")
            .setPackage(app.packageName)
            .putExtra("sticker_pack_id", identifier)
            .putExtra("sticker_pack_authority", authority)
            .putExtra("sticker_pack_name", name)

    /** Tells WhatsApp that a pack it already has was changed. */
    fun notifyChanged(identifier: String) {
        context.contentResolver.notifyChange(Uri.parse("content://$authority/metadata/$identifier"), null)
    }

    companion object {
        private val APPS = listOf("com.whatsapp" to "WhatsApp", "com.whatsapp.w4b" to "WhatsApp Business")

        fun isWhatsApp(packageName: String?): Boolean = APPS.any { (id, _) -> id == packageName }

        fun partName(pack: Pack, parts: List<WhatsAppRules.PackPart<*>>, part: WhatsAppRules.PackPart<*>): String {
            val suffix = buildList {
                if (parts.any { it.animated != part.animated } && part.animated) add("animados")
                if (parts.count { it.animated == part.animated } > 1) add("${part.number}")
            }
            return if (suffix.isEmpty()) pack.name else "${pack.name.take(WhatsAppRules.MAX_NAME - 20)} (${suffix.joinToString(" ")})"
        }
    }
}
