package dev.blakestickeraudio.data

import android.content.Context
import androidx.core.content.edit
import dev.blakestickeraudio.model.WhatsAppRules
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Remembers what WhatsApp has read of each pack. WhatsApp keeps its own copy and says whether it has a pack, but not
 * which version: this is the only way to know that there are changes it has not taken yet.
 */
class WhatsAppCopies(context: Context) {
    private val store = context.getSharedPreferences("whatsapp", Context.MODE_PRIVATE)
    private val saved = MutableStateFlow(store.all.mapNotNull { (key, value) -> (value as? String)?.let { key to it } }.toMap())

    /** Packs WhatsApp is asking the user about right now, with what it has read to show them. */
    private val asking = HashMap<String, String?>()

    /** What each app has, by [key]. A pack that is not here was added before this record existed, or never. */
    val contents: StateFlow<Map<String, String>> = saved.asStateFlow()

    /** WhatsApp has read the list of stickers of a pack. */
    @Synchronized fun read(app: String, identifier: String, contents: String) {
        val key = key(app, identifier)
        // The user has not accepted yet: if they go back, WhatsApp stays as it was.
        if (key in asking) asking[key] = contents else save(key, contents)
    }

    /** WhatsApp is going to ask the user whether to add a pack, or its changes. */
    @Synchronized fun ask(app: String, identifier: String) { asking[key(app, identifier)] = null }

    @Synchronized fun answered(app: String, identifier: String, accepted: Boolean) {
        val key = key(app, identifier)
        val contents = asking.remove(key)
        if (accepted && contents != null) save(key, contents)
    }

    private fun save(key: String, contents: String) {
        saved.value += key to contents
        store.edit { putString(key, contents) }
    }

    companion object {
        fun key(app: String, identifier: String) = "$app/$identifier"

        /** Summary of all that WhatsApp receives of a part: it changes whenever there is something to update. */
        fun contentsOf(pack: PackWithStickers, parts: List<WhatsAppRules.PackPart<Sticker>>, part: WhatsAppRules.PackPart<Sticker>): String {
            val all = listOf(WhatsApp.partName(pack.pack, parts, part), pack.pack.publisher, pack.cover?.id, pack.cover?.updatedAt) +
                part.stickers.flatMap { listOf(it.id, it.updatedAt, it.name) }
            return "%08x".format(all.hashCode())
        }
    }
}
