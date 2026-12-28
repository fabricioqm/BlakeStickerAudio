package dev.blakestickeraudio.data

import android.content.Context
import android.graphics.ImageDecoder
import dev.blakestickeraudio.codec.OggOpus
import dev.blakestickeraudio.codec.Webp
import dev.blakestickeraudio.media.MediaIntake
import dev.blakestickeraudio.media.ProjectExporter
import dev.blakestickeraudio.media.room
import dev.blakestickeraudio.model.AutomaticName
import dev.blakestickeraudio.model.WhatsAppRules
import dev.blakestickeraudio.model.printable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipOutputStream

data class PackWithStickers(val pack: Pack, val stickers: List<Sticker>) {
    val cover: Sticker? get() = stickers.firstOrNull { it.id == pack.coverId } ?: stickers.firstOrNull()

    /** How WhatsApp will receive it: still and animated stickers go in separate packs. */
    val parts: List<WhatsAppRules.PackPart<Sticker>> get() = WhatsAppRules.split(stickers) { it.animated }
}

/** Finished files of a new sticker. */
class NewSticker(
    val name: String,
    val webp: ByteArray,
    val sound: ByteArray? = null,
    val emojis: String = "",
    val projectId: String? = null,
)

/** The stickers and packs created with the app. */
class StickerLibrary(private val context: Context, private val dao: LibraryDao, private val intake: MediaIntake) {
    private val root = File(context.filesDir, "stickers")

    val stickers: Flow<List<Sticker>> = dao.stickers()
    val packs: Flow<List<PackWithStickers>> = combine(dao.packs(), dao.packRows()) { packs, rows ->
        val byPack = rows.groupBy({ it.packId }, { it.sticker })
        packs.map { PackWithStickers(it, byPack[it.id].orEmpty()) }
    }

    fun image(id: String) = File(folder(id), "sticker.webp")
    fun sound(id: String) = File(folder(id), "sound.opus")
    fun video(id: String) = File(folder(id), "video.mp4")

    private fun folder(id: String): File {
        require(id.isNotEmpty() && id.all { it.isLetterOrDigit() }) { "Identificador no válido" }
        return File(root, id)
    }

    suspend fun sticker(id: String): Sticker? = dao.sticker(id)

    suspend fun pack(id: String): PackWithStickers? = dao.pack(id)?.let { pack -> PackWithStickers(pack, dao.rowsOf(id).map { it.sticker }) }

    /**
     * Saves a sticker. With [replaceId], updates that one in every pack where it already is.
     */
    suspend fun save(new: NewSticker, replaceId: String? = null): Sticker = save(new, replaceId, newId(), System.currentTimeMillis())

    private suspend fun save(new: NewSticker, replaceId: String?, newId: String, createdAt: Long): Sticker = withContext(Dispatchers.IO) {
        val info = Webp.parse(new.webp) ?: throw IOException("El sticker no es un WebP válido")
        val previous = replaceId?.let { dao.sticker(it) }
        val now = System.currentTimeMillis()
        val id = previous?.id ?: newId
        folder(id).mkdirs()
        write(image(id), new.webp)
        if (new.sound != null) write(sound(id), new.sound) else sound(id).delete()
        val sticker = Sticker(
            id = id,
            name = new.name,
            animated = info.isAnimated,
            sizeBytes = new.webp.size.toLong(),
            durationMs = info.durationMs,
            frameCount = info.frames.size.coerceAtLeast(1),
            soundMs = new.sound?.let { OggOpus.durationMs(it) }?.coerceAtLeast(0) ?: 0,
            soundBytes = new.sound?.size?.toLong() ?: 0,
            hasVideo = video(id).exists(),
            emojis = new.emojis.ifEmpty { previous?.emojis.orEmpty() },
            projectId = new.projectId ?: previous?.projectId,
            createdAt = previous?.createdAt ?: createdAt,
            updatedAt = now,
        )
        dao.save(sticker)
        if (previous != null) dao.touchPacks(dao.packsContaining(listOf(id)), now)
        sticker
    }

    /** Written aside and renamed, because WhatsApp could be reading the previous version. */
    private fun write(file: File, data: ByteArray) {
        val temporary = File(file.parentFile, file.name + ".tmp")
        temporary.writeBytes(data)
        if (!temporary.renameTo(file)) throw IOException("No se pudo guardar ${file.name}")
    }

    /** Keeps the exported video next to the sticker, to share it later. */
    suspend fun attachVideo(id: String, source: File) = withContext(Dispatchers.IO) {
        val sticker = dao.sticker(id) ?: return@withContext
        source.copyTo(video(id), overwrite = true)
        dao.save(sticker.copy(hasVideo = true))
    }

    suspend fun edit(id: String, name: String, emojis: String) {
        val sticker = dao.sticker(id) ?: return
        dao.save(sticker.copy(name = name.trim().ifEmpty { sticker.name }, emojis = emojis, updatedAt = System.currentTimeMillis()))
        dao.touchPacks(dao.packsContaining(listOf(id)), System.currentTimeMillis())
    }

    suspend fun duplicate(ids: List<String>) = withContext(Dispatchers.IO) {
        for (id in ids) {
            val sticker = dao.sticker(id) ?: continue
            val now = System.currentTimeMillis()
            val copy = sticker.copy(id = newId(), name = "${sticker.name} (copia)", createdAt = now, updatedAt = now, projectId = null)
            folder(id).copyRecursively(folder(copy.id))
            dao.save(copy)
        }
    }

    suspend fun delete(ids: List<String>) = withContext(Dispatchers.IO) {
        dao.deleteEverywhere(ids, System.currentTimeMillis())
        ids.forEach { folder(it).deleteRecursively() }
    }

    // ---- Packs -----------------------------------------------------------------------------------------------------

    suspend fun createPack(name: String, publisher: String, stickerIds: List<String> = emptyList()): String {
        val now = System.currentTimeMillis()
        val pack = Pack(newId(), clean(name), clean(publisher), stickerIds.firstOrNull(), now, now, 1)
        dao.insert(pack)
        if (stickerIds.isNotEmpty()) addToPack(pack.id, stickerIds)
        return pack.id
    }

    suspend fun updatePack(id: String, change: (Pack) -> Pack) {
        val pack = dao.pack(id) ?: return
        val changed = change(pack)
        val name = clean(changed.name).ifEmpty { pack.name }
        // Stickers named after the pack follow it.
        if (name != pack.name) for (row in dao.rowsOf(id)) if (row.sticker.name == pack.name) dao.save(row.sticker.copy(name = name))
        dao.update(
            changed.copy(
                name = name, publisher = clean(changed.publisher).ifEmpty { pack.publisher },
                version = pack.version + 1, updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun deletePack(id: String) = dao.deletePack(id)

    /** Stickers the user has not named take the name of the pack. */
    suspend fun addToPack(packId: String, stickerIds: List<String>) {
        val pack = dao.pack(packId) ?: return
        for (id in stickerIds) dao.sticker(id)?.takeIf { AutomaticName.matches(it.name) }?.let { dao.save(it.copy(name = pack.name)) }
        dao.addToPack(packId, stickerIds, System.currentTimeMillis())
    }

    suspend fun removeFromPack(packId: String, stickerIds: List<String>) = dao.removeFromPack(packId, stickerIds, System.currentTimeMillis())

    private fun clean(text: String) = text.replace(Regex("\\s+"), " ").printable().trim().take(WhatsAppRules.MAX_NAME)

    /** The pack's icon for WhatsApp, made from its cover. */
    fun trayIcon(pack: PackWithStickers): ByteArray? {
        val cover = pack.cover ?: return null
        val picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(image(cover.id))) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        return ProjectExporter.trayIcon(picture)
    }

    // ---- Export and import -----------------------------------------------------------------------------------------

    @Serializable
    private data class PackManifest(val format: Int = 1, val name: String, val publisher: String, val cover: Int = 0, val stickers: List<Entry>) {
        @Serializable
        data class Entry(val name: String, val image: String, val sound: String? = null, val video: String? = null, val emojis: String = "")
    }

    suspend fun exportPack(id: String, output: OutputStream) = withContext(Dispatchers.IO) {
        val pack = pack(id) ?: throw IOException("El paquete ya no existe")
        val entries = pack.stickers.mapIndexed { index, sticker ->
            val number = "%03d".format(index + 1)
            PackManifest.Entry(
                sticker.name, "$number.webp", if (sticker.hasSound) "$number.opus" else null,
                if (sticker.hasVideo) "$number.mp4" else null, sticker.emojis,
            )
        }
        val manifest = PackManifest(
            name = pack.pack.name, publisher = pack.pack.publisher, stickers = entries,
            cover = pack.stickers.indexOfFirst { it.id == pack.cover?.id }.coerceAtLeast(0),
        )
        ZipOutputStream(output.buffered()).use { zip ->
            zip.write("manifest.json", json.encodeToString(PackManifest.serializer(), manifest).byteInputStream())
            // Same files as the common ".wastickers" format, so other apps can recognize the pack.
            zip.write("title.txt", pack.pack.name.byteInputStream())
            zip.write("author.txt", pack.pack.publisher.byteInputStream())
            trayIcon(pack)?.let { zip.write("tray.png", it.inputStream()) }
            for ((entry, sticker) in entries.zip(pack.stickers)) {
                zip.write(entry.image, image(sticker.id).inputStream())
                entry.sound?.let { zip.write(it, sound(sticker.id).inputStream()) }
                entry.video?.let { zip.write(it, video(sticker.id).inputStream()) }
            }
        }
    }

    /** Imports a pack made with this app or a `.wastickers` file from another one. Returns the new pack's id. */
    suspend fun importPack(input: InputStream, defaultPublisher: String): String = withContext(Dispatchers.IO) {
        val temporary = File(context.cacheDir, "${ProjectRepository.IMPORT}${newId()}")
        val ids = ArrayList<String>()
        try {
            input.unpack(temporary.room(MAX_IMPORT), MAX_ENTRIES, { ensureActive() }) { path ->
                // Names are never used as paths, only their last part and only if it is a plain one.
                val name = path.substringAfterLast('/')
                val limit = MAX_BYTES[name.substringAfterLast('.').lowercase()]
                if (limit != null && SAFE_NAME.matches(name)) Unpacked(File(temporary, name), limit) else null
            }
            fun text(name: String) = File(temporary, name).takeIf { it.exists() && it.length() < 10_000 }?.readText()?.trim()
            val manifest = File(temporary, "manifest.json").takeIf { it.exists() }
                ?.let { runCatching { json.decodeFromString(PackManifest.serializer(), it.readText()) }.getOrNull() }
                ?: PackManifest(
                    name = text("title.txt")?.ifEmpty { null } ?: "Paquete importado",
                    publisher = text("author.txt")?.ifEmpty { null } ?: defaultPublisher,
                    stickers = temporary.listFiles().orEmpty().filter { it.extension.lowercase() == "webp" }.sortedBy { it.name }
                        .mapIndexed { index, file -> PackManifest.Entry("Sticker ${index + 1}", file.name) },
                )
            // Each file is used once: a list that repeats one thousands of times would fill the phone with copies.
            val used = HashSet<String>()
            fun file(name: String?): File? = name?.takeIf { SAFE_NAME.matches(it) && used.add(it) }?.let { File(temporary, it) }?.takeIf { it.isFile }
            val positions = HashMap<Int, String>()
            val pictures = manifest.stickers.take(MAX_STICKERS).mapIndexedNotNull { index, entry -> file(entry.image)?.let { Triple(index, entry, it) } }
            // A few at a time: there may be hundreds, and each one is read whole.
            for (group in pictures.chunked(20)) for ((picture, webp) in group.zip(usable(group.map { it.third }))) {
                ensureActive()
                val (index, entry) = picture
                if (webp == null) continue
                val sound = file(entry.sound)?.takeIf { it.length() <= WhatsAppRules.SOUND_MAX_BYTES }?.readBytes()?.takeIf { OggOpus.durationMs(it) > 0 }
                val sticker = save(NewSticker(clean(entry.name).ifEmpty { "Sticker ${index + 1}" }, webp, sound, clean(entry.emojis).take(40)))
                ids += sticker.id
                positions[index] = sticker.id
                file(entry.video)?.let { video ->
                    temporary.room()
                    if (intake.isVideo(video)) attachVideo(sticker.id, video)
                    video.delete()
                }
            }
            if (ids.isEmpty()) throw IOException("El archivo no contiene stickers")
            val packId = createPack(manifest.name.ifBlank { "Paquete importado" }, manifest.publisher.ifBlank { defaultPublisher }, ids)
            updatePack(packId) { it.copy(coverId = positions[manifest.cover] ?: ids.first()) }
            packId
        } catch (e: Throwable) {
            // Stickers of a pack that could not be opened whole would be left loose in the library.
            withContext(NonCancellable) { delete(ids) }
            throw e
        } finally {
            temporary.deleteRecursively()
        }
    }

    /** The contents of each sticker, or null if it is not one or does not open well. */
    private suspend fun usable(files: List<File>): List<ByteArray?> {
        val stickers = files.map { file ->
            file.readBytes().takeIf { webp ->
                // A sticker measures 512: much larger ones only serve to exhaust the memory of whoever opens them.
                Webp.parse(webp)?.let { it.width in 1..MAX_SIDE && it.height in 1..MAX_SIDE } == true
            }
        }
        val good = intake.usable(stickers.filterNotNull()).iterator()
        return stickers.map { webp -> webp?.takeIf { good.next() } }
    }

    /** Puts back a sticker of a safety copy, which is still the same one. Returns false if its files are not what they say. */
    internal suspend fun restore(
        id: String, name: String, emojis: String, projectId: String?, createdAt: Long, picture: File, sound: File?, video: File?,
    ): Boolean = withContext(Dispatchers.IO) {
        val webp = usable(listOf(picture)).single() ?: return@withContext false
        val heard = sound?.takeIf { it.length() <= WhatsAppRules.SOUND_MAX_BYTES }?.readBytes()?.takeIf { OggOpus.durationMs(it) > 0 }
        val from = projectId?.takeIf { it.isNotEmpty() && it.all(Char::isLetterOrDigit) }
        save(NewSticker(clean(name).ifEmpty { "Sticker" }, webp, heard, clean(emojis).take(40), from), null, id, createdAt.coerceIn(0, System.currentTimeMillis()))
        if (video != null && intake.isVideo(video)) attachVideo(id, video)
        true
    }

    internal suspend fun restorePack(pack: Pack, stickerIds: List<String>) {
        val present = stickerIds.distinct().filter { dao.sticker(it) != null }
        dao.insert(
            pack.copy(
                name = clean(pack.name).ifEmpty { "Paquete" }, publisher = clean(pack.publisher).ifEmpty { "BlakeStickerAudio" },
                coverId = pack.coverId?.takeIf { it in present }, createdAt = pack.createdAt.coerceIn(0, pack.updatedAt),
            ),
        )
        dao.addToPack(pack.id, present, pack.updatedAt)
    }

    suspend fun storageBytes(): Long = withContext(Dispatchers.IO) { root.sizeOnDisk() }

    companion object {
        const val PACK_EXTENSION = "bsapack"
        internal const val MAX_IMPORT = 500L * 1024 * 1024
        private const val MAX_ENTRIES = 5_000
        private const val MAX_STICKERS = 1_000
        private const val MAX_SIDE = 1024

        /** The only files a pack needs, and how large each can be. */
        private val MAX_BYTES = mapOf("json" to 2L, "txt" to 1L, "webp" to 10L, "opus" to 4L, "mp4" to 200L).mapValues { (_, megabytes) -> megabytes * 1024 * 1024 }
        private val SAFE_NAME = Regex("""[A-Za-z0-9 _()-][A-Za-z0-9 ._()-]*\.(json|txt|webp|opus|mp4)""")
        private val json = Json { ignoreUnknownKeys = true }
    }
}
