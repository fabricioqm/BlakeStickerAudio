package dev.blakestickeraudio.data

import android.content.Context
import dev.blakestickeraudio.media.room
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Everything the user has made, in a single file they keep outside the app: when it is uninstalled, Android deletes what
 * is inside. What is restored keeps its identity, so WhatsApp goes on recognizing the packs it already had.
 */
class Backup(private val context: Context, private val library: StickerLibrary, private val projects: ProjectRepository) {

    /**
     * @param already what was not touched because it is still in the app
     * @param damaged what could not be read
     */
    data class Summary(val stickers: Int, val packs: Int, val projects: Int, val already: Int = 0, val damaged: Int = 0)

    @Serializable
    private data class Manifest(val format: Int = 1, val stickers: List<Entry> = emptyList(), val packs: List<Group> = emptyList(), val projects: List<String> = emptyList()) {
        @Serializable
        data class Entry(
            val id: String, val name: String, val emojis: String = "", val projectId: String? = null, val createdAt: Long = 0,
        )

        @Serializable
        data class Group(val id: String, val name: String, val publisher: String, val cover: String? = null, val createdAt: Long = 0, val version: Int = 1, val stickers: List<String> = emptyList())
    }

    suspend fun isEmpty(): Boolean = library.stickers.first().isEmpty() && library.packs.first().isEmpty() && projects.projects.first().isEmpty()

    /** @param onProgress from 0 to 1 */
    suspend fun write(output: OutputStream, onProgress: (Float) -> Unit = {}): Summary = withContext(Dispatchers.IO) {
        val stickers = library.stickers.first().filter { library.image(it.id).isFile }
        val packs = library.packs.first()
        val saved = projects.projects.first().map { it.id }.filter { projects.exists(it) }
        val manifest = Manifest(
            stickers = stickers.map { Manifest.Entry(it.id, it.name, it.emojis, it.projectId, it.createdAt) },
            packs = packs.map { (pack, content) -> Manifest.Group(pack.id, pack.name, pack.publisher, pack.coverId, pack.createdAt, pack.version, content.map { it.id }) },
            projects = saved,
        )
        val steps = (stickers.size + saved.size).coerceAtLeast(1)
        var done = 0
        ZipOutputStream(output.buffered()).use { zip ->
            // Pictures, sounds and videos are already compressed.
            zip.setLevel(1)
            // The first one: it is how the file is told from a pack or a project, and what says what to expect of the rest.
            zip.write(FILE, json.encodeToString(Manifest.serializer(), manifest).byteInputStream())
            for (sticker in stickers) {
                ensureActive()
                zip.write("stickers/${sticker.id}.webp", library.image(sticker.id).inputStream())
                for (extra in listOf(library.sound(sticker.id), library.video(sticker.id))) {
                    if (extra.isFile) zip.write("stickers/${sticker.id}.${extra.extension}", extra.inputStream())
                }
                onProgress(++done / steps.toFloat())
            }
            for (id in saved) {
                ensureActive()
                zip.putNextEntry(ZipEntry("projects/$id.${ProjectRepository.EXTENSION}"))
                projects.exportTo(id, object : FilterOutputStream(zip) {
                    override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
                    override fun close() = flush()
                })
                zip.closeEntry()
                onProgress(++done / steps.toFloat())
            }
        }
        Summary(stickers.size, packs.size, saved.size)
    }

    /**
     * Adds what is missing. What is already in the app is left as it is, even if the copy has another version of it. The file
     * may come from anyone: everything goes through the same checks as a pack or a project that is imported.
     */
    suspend fun restore(input: InputStream, onProgress: (Float) -> Unit = {}): Summary = withContext(Dispatchers.IO) {
        val temporary = File(context.cacheDir, "${ProjectRepository.IMPORT}${newId()}")
        val newStickers = ArrayList<String>()
        val newPacks = ArrayList<String>()
        val newProjects = ArrayList<String>()
        var already = 0
        var damaged = 0
        var steps = 1
        var done = 0
        fun advance(by: Int = 1) {
            done += by
            onProgress((done / steps.toFloat()).coerceAtMost(1f))
        }
        try {
            var manifest: Manifest? = null
            var left = temporary.room()
            ZipInputStream(input.buffered()).use { zip ->
                var entries = 0
                while (true) {
                    val name = (zip.nextEntry ?: break).name
                    ensureActive()
                    if (++entries > MAX_ENTRIES) throw IOException("El archivo tiene demasiados elementos")
                    val content = manifest
                    if (content == null) {
                        if (name != FILE) throw IOException("No es una copia de seguridad")
                        val text = ByteArrayOutputStream().also { zip.copyLimited(it, MAX_MANIFEST) }.toString(Charsets.UTF_8.name())
                        manifest = runCatching { json.decodeFromString(Manifest.serializer(), text) }
                            .getOrElse { throw IOException("La copia está dañada o es de una versión más nueva") }
                        // Each sticker is read first and checked at the end, with the others.
                        steps = (manifest.stickers.size * 2 + manifest.projects.size).coerceAtLeast(1)
                        continue
                    }
                    val sticker = STICKER.matchEntire(name)
                    val project = PROJECT.matchEntire(name)?.groupValues?.get(1)
                    if (sticker != null) {
                        val (id, kind) = sticker.destructured
                        val target = File(temporary, "$id.$kind")
                        // One that is already here is read all the same: a zip cannot be skipped without going through it.
                        left -= FileOutputStream(target).use { zip.copyLimited(it, minOf(left, MAX_BYTES.getValue(kind))) { ensureActive() } }
                        if (kind == "webp") advance()
                    } else if (project != null && project in content.projects && project !in newProjects) {
                        if (projects.exists(project)) {
                            already++
                            zip.copyLimited(Nowhere, ProjectRepository.MAX_IMPORT) { ensureActive() }
                        } else {
                            try {
                                projects.restore(project, object : FilterInputStream(zip) { override fun close() = Unit })
                                newProjects += project
                            } catch (e: IOException) {
                                if (temporary.room() < MIN_ROOM) throw e
                                damaged++
                            }
                            // What follows is only reached by going through the rest of this one.
                            zip.copyLimited(Nowhere, ProjectRepository.MAX_IMPORT) { ensureActive() }
                        }
                        advance()
                    } else {
                        left -= zip.copyLimited(Nowhere, left) { ensureActive() }
                    }
                }
            }
            val content = manifest ?: throw IOException("No es una copia de seguridad")
            for (group in content.stickers.filter { ID.matches(it.id) }.distinctBy { it.id }.chunked(20)) {
                ensureActive()
                val missing = group.filter { library.sticker(it.id) == null }
                already += group.size - missing.size
                advance(group.size - missing.size)
                for (entry in missing) {
                    fun file(kind: String) = File(temporary, "${entry.id}.$kind").takeIf { it.isFile }
                    val restored = file("webp")?.let { library.restore(entry.id, entry.name, entry.emojis, entry.projectId, entry.createdAt, it, file("opus"), file("mp4")) }
                    if (restored == true) newStickers += entry.id else damaged++
                    advance()
                }
            }
            for (group in content.packs.filter { ID.matches(it.id) }.distinctBy { it.id }) {
                if (library.pack(group.id) != null) {
                    already++
                    continue
                }
                newPacks += group.id
                // WhatsApp may have read newer versions than the one of the copy: no one that follows can be taken for one of those.
                val version = group.version.coerceIn(1, 1_000_000) + VERSIONS_APART
                library.restorePack(Pack(group.id, group.name, group.publisher, group.cover, group.createdAt, System.currentTimeMillis(), version), group.stickers)
            }
            Summary(newStickers.size, newPacks.size, newProjects.size, already, damaged)
        } catch (e: Throwable) {
            // Half a copy would be hard to tell from a whole one.
            withContext(NonCancellable) {
                newPacks.forEach { library.deletePack(it) }
                library.delete(newStickers)
                newProjects.forEach { projects.delete(it) }
            }
            throw e
        } finally {
            temporary.deleteRecursively()
        }
    }

    companion object {
        const val EXTENSION = "bsacopia"
        internal const val FILE = "copia.json"
        private const val MAX_MANIFEST = 16L * 1024 * 1024
        private const val MAX_ENTRIES = 50_000
        private const val MIN_ROOM = 20L * 1024 * 1024
        private const val VERSIONS_APART = 1_000
        private val MAX_BYTES = mapOf("webp" to 10L, "opus" to 4L, "mp4" to 200L).mapValues { (_, megabytes) -> megabytes * 1024 * 1024 }
        private val ID = Regex("[A-Za-z0-9]{1,40}")
        private val STICKER = Regex("""stickers/([A-Za-z0-9]{1,40})\.(webp|opus|mp4)""")
        private val PROJECT = Regex("""projects/([A-Za-z0-9]{1,40})\.${ProjectRepository.EXTENSION}""")
        private val json = Json { ignoreUnknownKeys = true }
    }
}
