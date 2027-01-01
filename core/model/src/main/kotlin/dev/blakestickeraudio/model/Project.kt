package dev.blakestickeraudio.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The editable document. Everything the editor can do is described here as plain data: original files are only
 * referenced (never modified), so any edit can be undone and a project can always be reopened as it was left.
 *
 * Geometry is expressed in canvas units: the long side of the canvas is always [CANVAS_UNITS] units long, whatever
 * resolution is used to preview or export.
 */
@Serializable
data class StickerProject(
    val id: String,
    val name: String,
    val mode: ProjectMode,
    val createdAt: Long,
    val updatedAt: Long,
    val canvas: CanvasSpec = CanvasSpec(),
    val sources: List<MediaSource> = emptyList(),
    /** Visual track: clips play one after another, in list order. */
    val clips: List<VisualClip> = emptyList(),
    /** Text and graphics track, drawn above the clips, from bottom to top. */
    val layers: List<Layer> = emptyList(),
    /** Audio track: clips are placed freely in time and may overlap. */
    val audio: List<AudioClip> = emptyList(),
    val outline: OutlineSpec = OutlineSpec(),
    val loop: LoopMode = LoopMode.FORWARD,
    /** Repeat the animation until the audio ends, instead of cutting the audio when the animation ends. */
    val loopToAudio: Boolean = true,
    val fps: Int = 15,
    val export: ExportSettings = ExportSettings(),
    val editor: EditorState = EditorState(),
    /** The library sticker created from this project, replaced when it is exported again. */
    val stickerId: String? = null,
    /** The pack where the sticker was started: it is saved there unless the user chooses another one. */
    val packId: String? = null,
    val version: Int = 1,
) {
    fun source(id: String): MediaSource? = sources.firstOrNull { it.id == id }

    companion object {
        const val CANVAS_UNITS = 512f
        const val MAX_DURATION_US = 60_000_000L
        const val DEFAULT_STILL_US = 3_000_000L
        const val MIN_CLIP_US = 40_000L
    }
}

val ProjectJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    classDiscriminator = "type"
}

@Serializable
enum class ProjectMode { STATIC, ANIMATED }

@Serializable
enum class CanvasAspect(val w: Int, val h: Int, val label: String) {
    SQUARE(1, 1, "1:1"),
    PORTRAIT(4, 5, "4:5"),
    STORY(9, 16, "9:16"),
    LANDSCAPE(16, 9, "16:9"),
}

@Serializable
data class CanvasSpec(
    val aspect: CanvasAspect = CanvasAspect.SQUARE,
    /** ARGB color, or null for a transparent canvas. */
    val background: Int? = null,
) {
    val width: Float get() = if (aspect.w >= aspect.h) UNITS else UNITS * aspect.w / aspect.h
    val height: Float get() = if (aspect.h >= aspect.w) UNITS else UNITS * aspect.h / aspect.w

    private companion object {
        const val UNITS = StickerProject.CANVAS_UNITS
    }
}

@Serializable
enum class SourceKind { IMAGE, ANIMATION, VIDEO, AUDIO }

/** An original file copied into the project, byte for byte. */
@Serializable
data class MediaSource(
    val id: String,
    val kind: SourceKind,
    val fileName: String,
    val displayName: String,
    val mimeType: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val durationUs: Long = 0,
    val hasAudio: Boolean = false,
    val sizeBytes: Long = 0,
    /** Of an animation. Zero in projects from before. */
    val frames: Int = 0,
) {
    val framesPerSecond: Int get() = if (durationUs > 0) Math.round(frames * 1_000_000.0 / durationUs).toInt() else 0
}

@Serializable
data class Transform(
    /** Center, as a fraction of the canvas. */
    val cx: Float = 0.5f,
    val cy: Float = 0.5f,
    val scale: Float = 1f,
    val rotation: Float = 0f,
    val flipH: Boolean = false,
    val flipV: Boolean = false,
)

@Serializable
enum class CropShape { RECTANGLE, ROUNDED, CIRCLE }

/** Kept area of the source, as fractions of its size. */
@Serializable
data class CropSpec(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
    val shape: CropShape = CropShape.RECTANGLE,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val isFull: Boolean get() = this == FULL

    companion object {
        val FULL = CropSpec()
    }
}

/** Each value goes from -1 to 1; 0 leaves the image as it is. */
@Serializable
data class ColorAdjust(
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
) {
    val isNeutral: Boolean get() = brightness == 0f && contrast == 0f && saturation == 0f
}

@Serializable
enum class FadeSide { ALL, TOP, BOTTOM, LEFT, RIGHT }

/** How a picture vanishes towards its edges, which are those of its visible part. */
@Serializable
data class FadeSpec(
    /** 0 leaves the edges as they are; with 1 only the center, or the opposite side, stays opaque. */
    val amount: Float = 0f,
    val side: FadeSide = FadeSide.ALL,
)

@Serializable
data class TimeRange(val startUs: Long, val endUs: Long) {
    val lengthUs: Long get() = endUs - startUs
}

@Serializable
data class VisualClip(
    val id: String,
    val sourceId: String,
    /** Part of the source prepared for editing. Long videos are only prepared in part; the original stays whole. */
    val windowInUs: Long = 0,
    val windowOutUs: Long,
    val inUs: Long = 0,
    val outUs: Long,
    val speed: Float = 1f,
    val reversed: Boolean = false,
    /** Removed frames, as ranges of source time. Sorted and never overlapping (see [Timeline.addCut]). */
    val cuts: List<TimeRange> = emptyList(),
    val transform: Transform = Transform(),
    val crop: CropSpec = CropSpec.FULL,
    val adjust: ColorAdjust = ColorAdjust(),
    val opacity: Float = 1f,
    /** Transparency mask file for still images, relative to the project folder. */
    val maskFile: String? = null,
    /** One mask per frame for videos and animations, relative to the project folder. */
    val frameMasksFile: String? = null,
    /** Part of the source that [frameMasksFile] covers. Null in projects from before, where it was the prepared one. */
    val masksInUs: Long? = null,
    val masksOutUs: Long? = null,
    /** How the background of the frames is removed. Stricter than with a still picture: the haze would flicker. */
    val cutout: CutoutOptions = CutoutOptions(strength = 0.7f),
    val fade: FadeSpec = FadeSpec(),
)

/**
 * How much of a picture is taken as background.
 *
 * @param strength how much is removed, from 0 (keeps every doubtful area) to 1 (keeps only what is certain)
 * @param edge moves the outline: negative cuts into the subject, positive leaves a margin around it. In pixels of a
 * picture of 1024
 * @param softness width of the fade of the outline, in the same pixels. It goes inwards: outwards it would show the background
 * @param onlyMain keeps a single subject, the largest and most centered
 */
@Serializable
data class CutoutOptions(val strength: Float = 0.5f, val edge: Float = 0f, val softness: Float = 0f, val onlyMain: Boolean = false)

@Serializable
enum class Motion { NONE, PULSE, SHAKE, BOUNCE, FLOAT, SWING, SPIN, BLINK }

@Serializable
enum class StickerFont { FIGTREE, ANTON, BANGERS, FREDOKA, PACIFICO, BEBAS }

@Serializable
enum class ShapeKind { HEART, STAR, BUBBLE, CIRCLE, SQUARE, ARROW, BURST, LIGHTNING }

@Serializable
data class StrokePath(
    /** x, y pairs in canvas units. */
    val points: List<Float>,
    val color: Int,
    val width: Float,
    val eraser: Boolean = false,
)

@Serializable
sealed interface Layer {
    val id: String
    val transform: Transform
    /** Visible from here… */
    val startUs: Long
    /** …to here, or until the end when null. */
    val endUs: Long?
    val motion: Motion
    val opacity: Float
}

@Serializable
@SerialName("text")
data class TextLayer(
    override val id: String,
    val text: String,
    override val transform: Transform = Transform(),
    override val startUs: Long = 0,
    override val endUs: Long? = null,
    override val motion: Motion = Motion.NONE,
    override val opacity: Float = 1f,
    val font: StickerFont = StickerFont.FREDOKA,
    val size: Float = 72f,
    val color: Int = 0xFFFFFFFF.toInt(),
    val strokeColor: Int = 0xFF000000.toInt(),
    val strokeWidth: Float = 8f,
    val boxColor: Int? = null,
) : Layer

@Serializable
@SerialName("image")
data class ImageLayer(
    override val id: String,
    val sourceId: String,
    override val transform: Transform = Transform(scale = 0.45f),
    override val startUs: Long = 0,
    override val endUs: Long? = null,
    override val motion: Motion = Motion.NONE,
    override val opacity: Float = 1f,
    val crop: CropSpec = CropSpec.FULL,
    val maskFile: String? = null,
    val fade: FadeSpec = FadeSpec(),
) : Layer

@Serializable
@SerialName("shape")
data class ShapeLayer(
    override val id: String,
    val shape: ShapeKind,
    override val transform: Transform = Transform(),
    override val startUs: Long = 0,
    override val endUs: Long? = null,
    override val motion: Motion = Motion.NONE,
    override val opacity: Float = 1f,
    val color: Int = 0xFFFF5C8A.toInt(),
    val strokeColor: Int = 0xFFFFFFFF.toInt(),
    val strokeWidth: Float = 8f,
    val size: Float = 130f,
) : Layer

@Serializable
@SerialName("drawing")
data class DrawingLayer(
    override val id: String,
    val strokes: List<StrokePath>,
    override val transform: Transform = Transform(),
    override val startUs: Long = 0,
    override val endUs: Long? = null,
    override val motion: Motion = Motion.NONE,
    override val opacity: Float = 1f,
) : Layer

fun Layer.withTransform(value: Transform): Layer = when (this) {
    is TextLayer -> copy(transform = value)
    is ImageLayer -> copy(transform = value)
    is ShapeLayer -> copy(transform = value)
    is DrawingLayer -> copy(transform = value)
}

fun Layer.withTiming(startUs: Long, endUs: Long?): Layer = when (this) {
    is TextLayer -> copy(startUs = startUs, endUs = endUs)
    is ImageLayer -> copy(startUs = startUs, endUs = endUs)
    is ShapeLayer -> copy(startUs = startUs, endUs = endUs)
    is DrawingLayer -> copy(startUs = startUs, endUs = endUs)
}

fun Layer.withMotion(value: Motion): Layer = when (this) {
    is TextLayer -> copy(motion = value)
    is ImageLayer -> copy(motion = value)
    is ShapeLayer -> copy(motion = value)
    is DrawingLayer -> copy(motion = value)
}

fun Layer.withOpacity(value: Float): Layer = when (this) {
    is TextLayer -> copy(opacity = value)
    is ImageLayer -> copy(opacity = value)
    is ShapeLayer -> copy(opacity = value)
    is DrawingLayer -> copy(opacity = value)
}

fun Layer.withId(value: String): Layer = when (this) {
    is TextLayer -> copy(id = value)
    is ImageLayer -> copy(id = value)
    is ShapeLayer -> copy(id = value)
    is DrawingLayer -> copy(id = value)
}

@Serializable
enum class AudioOrigin { EXTRACTED, IMPORTED, RECORDED }

@Serializable
data class AudioClip(
    val id: String,
    val sourceId: String,
    val origin: AudioOrigin,
    val inUs: Long = 0,
    val outUs: Long,
    /** Position on the timeline. */
    val startUs: Long = 0,
    /** 1 keeps the original level. */
    val volume: Float = 1f,
    val muted: Boolean = false,
    /** Changes the pitch too, like a tape played faster or slower. */
    val speed: Float = 1f,
    val fadeInUs: Long = 0,
    val fadeOutUs: Long = 0,
) {
    val lengthUs: Long get() = ((outUs - inUs) / speed).toLong()
    val endUs: Long get() = startUs + lengthUs
}

/** The classic sticker border around everything that is not transparent. */
@Serializable
data class OutlineSpec(
    val enabled: Boolean = false,
    val width: Float = 10f,
    val color: Int = 0xFFFFFFFF.toInt(),
) {
    /** Scale of a picture that fills [canvas] and leaves room for the border around it. */
    fun roomIn(canvas: CanvasSpec): Float = if (enabled) 1f - 2 * (width + 2f) / minOf(canvas.width, canvas.height) else 1f
}

/** Changes the border. The clips that fill the canvas are adjusted, so that the border is not cut at its edges. */
fun StickerProject.withOutline(new: OutlineSpec): StickerProject {
    val before = outline.roomIn(canvas)
    val after = new.roomIn(canvas)
    return copy(outline = new, clips = clips.map {
        val t = it.transform
        val fills = t.cx == 0.5f && t.cy == 0.5f && t.rotation == 0f && kotlin.math.abs(t.scale - before) < 0.001f
        if (fills) it.copy(transform = t.copy(scale = after)) else it
    })
}

@Serializable
enum class LoopMode { FORWARD, PING_PONG }

@Serializable
enum class ExportTarget { STATIC_STICKER, ANIMATED_STICKER, VIDEO, PROJECT }

@Serializable
data class ExportSettings(
    val target: ExportTarget? = null,
    val quality: Int = 80,
    /** Lower the quality (and then the frame rate) as needed to respect WhatsApp's file size. */
    val autoFit: Boolean = true,
    /** To respect that size, give up sharpness rather than frames. */
    val smooth: Boolean = false,
    /** Attach the project's audio as the sticker's official WhatsApp sound. */
    val includeSound: Boolean = true,
    val normalizeSound: Boolean = true,
    val videoSize: Int = 720,
    val videoFps: Int = 30,
    val videoQuality: VideoQuality = VideoQuality.HIGH,
    /** Videos cannot be transparent: this color goes behind a transparent canvas. */
    val videoBackground: Int = 0xFF111115.toInt(),
)

@Serializable
enum class VideoQuality(val bitsPerPixel: Float) { COMPACT(0.08f), BALANCED(0.14f), HIGH(0.24f) }

/** Where the user left the editor. */
@Serializable
data class EditorState(
    val playheadUs: Long = 0,
    val selectedId: String? = null,
    val previewBackground: PreviewBackground = PreviewBackground.CHECKER,
)

@Serializable
enum class PreviewBackground { CHECKER, LIGHT, DARK, CHAT }
