package dev.blakestickeraudio.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Typeface
import android.util.LruCache
import androidx.core.content.res.ResourcesCompat
import dev.blakestickeraudio.model.AudioClip
import dev.blakestickeraudio.model.FrameGrid
import dev.blakestickeraudio.model.ImageLayer
import dev.blakestickeraudio.model.MediaSource
import dev.blakestickeraudio.model.SourceKind
import dev.blakestickeraudio.model.SteadyProgress
import dev.blakestickeraudio.model.StickerFont
import dev.blakestickeraudio.model.StickerProject
import dev.blakestickeraudio.model.VisualClip
import java.io.File
import java.nio.ShortBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

/**
 * Files of one project. [projectDir] holds what must never be lost: the originals and the masks. [workDir] holds what
 * can be prepared again at any time: preview frames and decoded sound.
 */
class ProjectWorkspace(val projectDir: File, val workDir: File, private val reader: SafeReader) {
    val sourcesDir = File(projectDir, "sources")
    val masksDir = File(projectDir, "masks")

    fun sourceFile(source: MediaSource) = File(sourcesDir, safe(source.fileName))
    fun maskFile(name: String) = File(masksDir, safe(name))
    fun pcmFile(sourceId: String) = File(workDir, safe("$sourceId.pcm"))

    fun framesFile(source: MediaSource, clip: VisualClip) = File(
        workDir,
        safe(if (source.kind == SourceKind.VIDEO) "${source.id}_${clip.windowInUs}_${clip.windowOutUs}.bsf" else "${source.id}.bsf"),
    )

    /** The names come from the project, which may come from someone else: none can lead to another folder. */
    private fun safe(name: String): String = name.also { require('/' !in it && it != "." && it != "..") { "El proyecto está dañado" } }

    /** Prepares whatever is missing to open the project. Safe to call at any time: it does nothing when all is ready. */
    suspend fun prepare(project: StickerProject, onProgress: (Float) -> Unit = {}) {
        val clips = project.clips.mapNotNull { clip ->
            val source = project.source(clip.sourceId) ?: return@mapNotNull null
            if (source.kind != SourceKind.VIDEO && source.kind != SourceKind.ANIMATION) return@mapNotNull null
            if (framesFile(source, clip).exists()) null else source to clip
        }.distinctBy { (source, clip) -> framesFile(source, clip) }
        val sounds = project.audio.mapNotNull { project.source(it.sourceId) }.distinct().filter { !pcmFile(it.id).exists() }
        val steps = clips.size + sounds.size
        val progress = SteadyProgress(onProgress)
        var done = 0
        for ((source, clip) in clips) {
            workDir.room()
            FramePreparer.prepare(reader, sourceFile(source), source.kind, clip.windowInUs, clip.windowOutUs, framesFile(source, clip), progress.stage(++done / steps.toFloat()))
        }
        for (source in sounds) {
            workDir.room()
            AudioDecoder.decode(sourceFile(source), pcmFile(source.id), onProgress = progress.stage(++done / steps.toFloat()))
        }
    }

    fun openPcm(sourceId: String): ShortBuffer? = AudioDecoder.open(pcmFile(sourceId))

    fun mix(clips: List<AudioClip>, durationUs: Long): ShortArray {
        val open = HashMap<String, ShortBuffer?>()
        return dev.blakestickeraudio.codec.Pcm.mix(clips, durationUs) { id -> open.getOrPut(id) { openPcm(id) } }
    }
}

/** Fonts available for sticker text. */
object StickerFonts {
    private val loaded = ConcurrentHashMap<StickerFont, Typeface>()

    fun typeface(context: Context, font: StickerFont): Typeface = loaded.getOrPut(font) {
        val id = when (font) {
            StickerFont.FIGTREE -> R.font.figtree
            StickerFont.ANTON -> R.font.anton
            StickerFont.BANGERS -> R.font.bangers
            StickerFont.FREDOKA -> R.font.fredoka
            StickerFont.PACIFICO -> R.font.pacifico
            StickerFont.BEBAS -> R.font.bebas_neue
        }
        val base = runCatching { ResourcesCompat.getFont(context, id) }.getOrNull() ?: Typeface.DEFAULT_BOLD
        // The variable fonts look too thin as sticker text at their normal weight.
        if (font == StickerFont.FIGTREE || font == StickerFont.FREDOKA) Typeface.create(base, 700, false) else base
    }
}

/** Pictures the renderer needs. */
interface RenderAssets {
    /** The clip's picture at an instant of its source, with its mask applied, at least [side] pixels long if possible. */
    fun clipPicture(project: StickerProject, clip: VisualClip, sourceUs: Long, side: Int): Bitmap?
    fun layerPicture(project: StickerProject, layer: ImageLayer, side: Int): Bitmap?
    fun typeface(font: StickerFont): Typeface
}

/**
 * Loads pictures from a project. With [exporting] on, video frames come from the original file at full quality instead
 * of the prepared preview. Instances are not thread safe: use each one from a single thread.
 */
class ProjectAssets(
    private val context: Context,
    private val workspace: ProjectWorkspace,
    private val exporting: Boolean,
) : RenderAssets, AutoCloseable {

    private class StillKey(val file: String, val mask: String?) {
        override fun equals(other: Any?) = other is StillKey && other.file == file && other.mask == mask
        override fun hashCode() = file.hashCode() * 31 + mask.hashCode()
    }

    /** A picture and its successive halves, so that shrinking it stays sharp. */
    private class Levels(full: Bitmap) {
        private val levels = arrayListOf(full)

        /** Counts the halves from the start, although they are made later: the cache needs a size that never changes. */
        val byteCount: Int = full.byteCount / 3 * 4

        fun atLeast(side: Int): Bitmap {
            var level = 0
            while (true) {
                val bitmap = levels[level]
                val w = bitmap.width / 2
                val h = bitmap.height / 2
                if (max(w, h) < side || w < 2 || h < 2) return bitmap
                if (level + 1 == levels.size) levels += Bitmap.createScaledBitmap(bitmap, w, h, true)
                level++
            }
        }
    }

    private val stills = object : LruCache<StillKey, Levels>(STILL_CACHE_KB) {
        override fun sizeOf(key: StillKey, value: Levels) = max(1, value.byteCount / 1024)
    }
    private val frames = object : LruCache<String, Bitmap>(FRAME_CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap) = max(1, value.byteCount / 1024)
    }
    private val stores = HashMap<String, FrameStore?>()
    private val readers = HashMap<String, VideoFrameReader>()

    override fun typeface(font: StickerFont) = StickerFonts.typeface(context, font)

    override fun clipPicture(project: StickerProject, clip: VisualClip, sourceUs: Long, side: Int): Bitmap? {
        val source = project.source(clip.sourceId) ?: return null
        return when (source.kind) {
            SourceKind.IMAGE -> still(source, clip.maskFile, side)
            SourceKind.ANIMATION -> stored(source, clip, sourceUs)
            SourceKind.VIDEO -> if (exporting) original(source, clip, sourceUs, side) else stored(source, clip, sourceUs)
            SourceKind.AUDIO -> null
        }
    }

    /** When a sticker of this project draws each frame. The animations must be prepared. */
    fun frameGrid(project: StickerProject): FrameGrid = FrameGrid.of(project) { clip ->
        project.source(clip.sourceId)?.takeIf { it.kind == SourceKind.ANIMATION }?.let { frameStore(it, clip)?.timesUs }
    }

    override fun layerPicture(project: StickerProject, layer: ImageLayer, side: Int): Bitmap? =
        project.source(layer.sourceId)?.let { still(it, layer.maskFile, side) }

    fun frameStore(source: MediaSource, clip: VisualClip): FrameStore? = store(workspace.framesFile(source, clip))

    /** Forgets pictures whose files changed, for example after preparing another part of a video. */
    fun refresh() {
        stores.values.forEach { it?.close() }
        stores.clear()
        frames.evictAll()
    }

    override fun close() {
        refresh()
        stills.evictAll()
        readers.values.forEach { it.close() }
        readers.clear()
    }

    private fun still(source: MediaSource, mask: String?, side: Int): Bitmap? {
        val key = StillKey(source.fileName, mask)
        val levels = stills[key] ?: runCatching {
            val image = StillImages.load(workspace.sourceFile(source), if (exporting) StillImages.MAX_SIDE else 1440)
            Levels(if (mask == null) image else Masks.apply(image, Masks.load(workspace.maskFile(mask))))
        }.getOrNull()?.also { stills.put(key, it) }
        return levels?.atLeast(side)
    }

    private fun stored(source: MediaSource, clip: VisualClip, sourceUs: Long): Bitmap? {
        val store = frameStore(source, clip) ?: return null
        val index = store.indexAt(shownAt(clip, sourceUs))
        val key = "${workspace.framesFile(source, clip).name}#$index#${clip.frameMasksFile}"
        frames[key]?.let { return it }
        val picture = store.bitmap(index) ?: return null
        return masked(picture, clip, sourceUs).also { frames.put(key, it) }
    }

    private fun original(source: MediaSource, clip: VisualClip, sourceUs: Long, side: Int): Bitmap? {
        // The same video may be used at several sizes, for example after dividing a clip and enlarging one half.
        val size = listOf(480, 960, 1920).first { it >= side || it == 1920 }
        val reader = readers.getOrPut("${source.id}@$size") { VideoFrameReader(workspace.sourceFile(source), size) }
        return reader.frameAt(shownAt(clip, sourceUs))?.let { masked(it, clip, sourceUs) }
    }

    /**
     * A mask only fits the frame it was made for. When there is not one for each frame, the one that has it is shown for a
     * little longer, instead of the next one with an outline that is not its own.
     */
    private fun shownAt(clip: VisualClip, sourceUs: Long): Long {
        val masks = clip.frameMasksFile?.let { store(workspace.maskFile(it)) } ?: return sourceUs
        val time = masks.timesUs[masks.indexAt(sourceUs)]
        return if (sourceUs - time in 0..LONGEST_WAIT_US) time else sourceUs
    }

    private fun masked(picture: Bitmap, clip: VisualClip, sourceUs: Long): Bitmap {
        val masks = clip.frameMasksFile?.let { store(workspace.maskFile(it)) } ?: return picture
        return Masks.apply(picture, Mask(masks.width, masks.height, masks.mask(masks.indexAt(sourceUs))))
    }

    private fun store(file: File): FrameStore? = stores.getOrPut(file.path) { FrameStore.open(file) }

    private companion object {
        const val STILL_CACHE_KB = 72 * 1024
        const val FRAME_CACHE_KB = 40 * 1024
        const val LONGEST_WAIT_US = 70_000L
    }
}
