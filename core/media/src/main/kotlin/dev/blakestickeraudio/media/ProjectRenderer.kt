package dev.blakestickeraudio.media

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ComposeShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import dev.blakestickeraudio.codec.EdgeFade
import dev.blakestickeraudio.codec.Outline
import dev.blakestickeraudio.model.ColorAdjust
import dev.blakestickeraudio.model.CropShape
import dev.blakestickeraudio.model.CropSpec
import dev.blakestickeraudio.model.DrawingLayer
import dev.blakestickeraudio.model.FadeSide
import dev.blakestickeraudio.model.FadeSpec
import dev.blakestickeraudio.model.ImageLayer
import dev.blakestickeraudio.model.Layer
import dev.blakestickeraudio.model.MotionFrame
import dev.blakestickeraudio.model.ShapeKind
import dev.blakestickeraudio.model.ShapeLayer
import dev.blakestickeraudio.model.StickerFont
import dev.blakestickeraudio.model.StickerProject
import dev.blakestickeraudio.model.StrokePath
import dev.blakestickeraudio.model.TextLayer
import dev.blakestickeraudio.model.Timeline
import dev.blakestickeraudio.model.Transform
import dev.blakestickeraudio.model.VisualClip
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Draws one instant of a project. The preview and every exporter use this same code, so what is seen while editing is
 * what comes out. Not thread safe: each thread needs its own instance.
 */
class ProjectRenderer(private val assets: RenderAssets) {
    private var content: Bitmap? = null
    private var part: Bitmap? = null
    private var border: Bitmap? = null
    private var outline: Outline? = null
    private var alphaIn = ByteArray(0)
    private var alphaOut = ByteArray(0)
    private var alphaPart = ByteArray(0)

    /** Picture of the clip at the instant being drawn, which the border may need several times. */
    private var frame: Bitmap? = null

    private enum class Look {
        PICTURE,

        /** Without fades. */
        SHAPE,

        /** Only the opacity that the fade gives to each point, also outside the picture. */
        FADE,
    }

    /**
     * @param out bitmap with the proportions of the project's canvas
     * @param background draw the canvas color, if the project has one
     */
    fun render(project: StickerProject, timeUs: Long, out: Bitmap, background: Boolean = true) {
        out.eraseColor(0)
        val canvas = Canvas(out)
        project.canvas.background?.let { if (background) canvas.drawColor(it) }
        if (!project.outline.enabled || project.outline.width <= 0f) {
            frame = null
            drawContent(project, timeUs, canvas, out.width, out.height)
            frame = null
            return
        }
        frame = null
        val picture = blank(content, out).also { content = it }
        drawContent(project, timeUs, Canvas(picture), out.width, out.height)
        val radius = project.outline.width * out.width / project.canvas.width
        canvas.drawBitmap(borderOf(project, timeUs, picture, radius), 0f, 0f, Paint().apply { color = project.outline.color })
        canvas.drawBitmap(picture, 0f, 0f, null)
        frame = null
    }

    private fun blank(reused: Bitmap?, like: Bitmap): Bitmap =
        reused?.takeIf { it.width == like.width && it.height == like.height }?.also { it.eraseColor(0) }
            ?: Bitmap.createBitmap(like.width, like.height, Bitmap.Config.ARGB_8888)

    /**
     * Opacity of the border, which is drawn under the [picture]. It follows the shape that pictures have without their
     * fade: one that fades all around melts into the border, and one that fades towards a side takes the border with it.
     */
    private fun borderOf(project: StickerProject, timeUs: Long, picture: Bitmap, radius: Float): Bitmap {
        val w = picture.width
        val h = picture.height
        val mask = border?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8).also {
            border = it
            outline = Outline(w, h)
            alphaIn = ByteArray(w * h)
            alphaOut = ByteArray(w * h)
            alphaPart = ByteArray(w * h)
        }
        val outline = outline!!
        val fades = fadesAt(project, timeUs)
        if (fades.isEmpty()) {
            readAlpha(picture, alphaIn)
            outline.grow(alphaIn, radius, alphaOut)
            Masks.write(mask, alphaOut)
            return mask
        }
        fun draw(look: Look, shows: (String) -> Boolean) {
            val drawn = blank(part, picture).also { part = it }
            drawContent(project, timeUs, Canvas(drawn), w, h, look, shows)
            readAlpha(drawn, alphaIn)
        }
        val towardsSide = fades.filterValues { it.side != FadeSide.ALL }.keys
        draw(Look.SHAPE) { it !in towardsSide }
        outline.grow(alphaIn, radius, alphaOut)
        for (id in towardsSide) {
            draw(Look.SHAPE) { it == id }
            outline.grow(alphaIn, radius, alphaPart)
            draw(Look.FADE) { it == id }
            for (i in alphaOut.indices) {
                val opacity = (alphaPart[i].toInt() and 0xFF) * (alphaIn[i].toInt() and 0xFF) / 255
                if (opacity > (alphaOut[i].toInt() and 0xFF)) alphaOut[i] = opacity.toByte()
            }
        }
        if (towardsSide.isNotEmpty()) {
            // Under a picture that is vanishing, only what it lacks: otherwise it would turn white before disappearing.
            readAlpha(picture, alphaIn)
            for (i in alphaOut.indices) {
                val wanted = alphaOut[i].toInt() and 0xFF
                val present = alphaIn[i].toInt() and 0xFF
                alphaOut[i] = if (wanted <= present) 0 else ((wanted - present) * 255 / (255 - present)).toByte()
            }
        }
        Masks.write(mask, alphaOut)
        return mask
    }

    private fun fadesAt(project: StickerProject, timeUs: Long): Map<String, FadeSpec> = buildMap {
        Timeline.locate(project, timeUs)?.clip?.let { put(it.id, it.fade) }
        for (layer in Timeline.visibleLayers(project, timeUs)) if (layer is ImageLayer) put(layer.id, layer.fade)
    }.filterValues { it.amount > 0f }

    private fun readAlpha(picture: Bitmap, into: ByteArray) {
        val w = picture.width
        val alpha = picture.extractAlpha()
        val stride = alpha.rowBytes
        if (stride == w) {
            alpha.copyPixelsToBuffer(ByteBuffer.wrap(into))
        } else {
            val rows = ByteArray(stride * picture.height)
            alpha.copyPixelsToBuffer(ByteBuffer.wrap(rows))
            for (y in 0 until picture.height) rows.copyInto(into, y * w, y * stride, y * stride + w)
        }
        alpha.recycle()
    }

    private fun drawContent(
        project: StickerProject, timeUs: Long, canvas: Canvas, width: Int, height: Int,
        look: Look = Look.PICTURE, shows: (String) -> Boolean = { true },
    ) {
        val unit = width / project.canvas.width
        Timeline.locate(project, timeUs)?.let { if (shows(it.clip.id)) drawClip(project, it.clip, it.sourceUs, canvas, width, height, look) }
        val cycle = Timeline.cycleUs(project)
        for (layer in Timeline.visibleLayers(project, timeUs)) {
            if (!shows(layer.id)) continue
            val motion = MotionFrame.at(layer.motion, timeUs % cycle, cycle)
            val t = layer.transform
            canvas.save()
            canvas.translate(t.cx * width + motion.dx * unit, t.cy * height + motion.dy * unit)
            canvas.rotate(t.rotation + motion.rotation)
            val scale = unit * t.scale * motion.scale
            canvas.scale(if (t.flipH) -scale else scale, if (t.flipV) -scale else scale)
            drawLayer(project, layer, layer.opacity * motion.alpha, canvas, scale, look)
            canvas.restore()
        }
    }

    private fun drawClip(project: StickerProject, clip: VisualClip, sourceUs: Long, canvas: Canvas, width: Int, height: Int, look: Look) {
        val source = project.source(clip.sourceId) ?: return
        val size = Layout.clipSize(project, clip) ?: return
        val unit = width / project.canvas.width
        // Longest side the whole source needs so that the visible part is not enlarged.
        val drawn = max(size.width / clip.crop.width, size.height / clip.crop.height) * unit * clip.transform.scale
        val picture = frame
            ?: assets.clipPicture(project, clip, sourceUs, ceil(drawn).toInt().coerceIn(16, max(source.width, source.height).coerceAtLeast(16)))
            ?: return
        frame = picture
        val t = clip.transform
        canvas.save()
        canvas.translate(t.cx * width, t.cy * height)
        canvas.rotate(t.rotation)
        val scale = unit * t.scale
        canvas.scale(if (t.flipH) -scale else scale, if (t.flipV) -scale else scale)
        drawPicture(canvas, picture, clip.crop, size.width, size.height, clip.adjust, clip.opacity, clip.fade.seen(t), look)
        canvas.restore()
    }

    private fun drawPicture(
        canvas: Canvas, picture: Bitmap, crop: CropSpec, width: Float, height: Float, adjust: ColorAdjust, opacity: Float, fade: FadeSpec,
        look: Look = Look.PICTURE,
    ) {
        val area = RectF(-width / 2, -height / 2, width / 2, height / 2)
        val opacities = if (fade.amount <= 0f || look == Look.SHAPE) null else {
            val mask = fadeMask(picture, crop, width, height, fade)
            BitmapShader(mask, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(Matrix().apply { setRectToRect(RectF(0f, 0f, mask.width.toFloat(), mask.height.toFloat()), area, Matrix.ScaleToFit.FILL) })
            }
        }
        if (look == Look.FADE) {
            canvas.drawPaint(Paint(Paint.FILTER_BITMAP_FLAG).apply { shader = opacities })
            return
        }
        val shader = BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val kept = RectF(
            crop.left * picture.width, crop.top * picture.height, crop.right * picture.width, crop.bottom * picture.height,
        )
        shader.setLocalMatrix(Matrix().apply { setRectToRect(kept, area, Matrix.ScaleToFit.FILL) })
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.shader = if (opacities == null) shader else ComposeShader(shader, opacities, PorterDuff.Mode.DST_IN)
        paint.alpha = (opacity * 255).toInt()
        if (!adjust.isNeutral) paint.colorFilter = ColorMatrixColorFilter(matrixOf(adjust))
        when (crop.shape) {
            CropShape.RECTANGLE -> canvas.drawRect(area, paint)
            CropShape.ROUNDED -> (min(width, height) * 0.16f).let { canvas.drawRoundRect(area, it, it, paint) }
            CropShape.CIRCLE -> canvas.drawOval(area, paint)
        }
    }

    /** The fade is smooth, so it is calculated small and enlarged. */
    private fun fadeMask(picture: Bitmap, crop: CropSpec, width: Float, height: Float, fade: FadeSpec): Bitmap {
        val scale = FADE_SIDE / max(width, height)
        val w = max(8, (width * scale).roundToInt())
        val h = max(8, (height * scale).roundToInt())
        return fades.getOrPut(Fade(picture.generationId, crop, fade, w, h)) {
            val small = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(small)
            canvas.translate(w / 2f, h / 2f)
            drawPicture(canvas, picture, crop, w.toFloat(), h.toFloat(), ColorAdjust(), 1f, FadeSpec())
            val pixels = IntArray(w * h)
            small.getPixels(pixels, 0, w, 0, 0, w, h)
            val mask = EdgeFade.mask(ByteArray(pixels.size) { (pixels[it] ushr 24).toByte() }, w, h, fade)
            for (i in pixels.indices) pixels[i] = mask[i].toInt() shl 24
            small.setPixels(pixels, 0, w, 0, 0, w, h)
            small
        }
    }

    private data class Fade(val picture: Int, val crop: CropSpec, val fade: FadeSpec, val width: Int, val height: Int)

    /** A still picture is drawn many times with the same fade. */
    private val fades = object : LinkedHashMap<Fade, Bitmap>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Fade, Bitmap>) = size > 6
    }

    /** The side is chosen as the picture is seen, also when it is flipped. */
    private fun FadeSpec.seen(transform: Transform) = when {
        transform.flipH && side == FadeSide.LEFT -> copy(side = FadeSide.RIGHT)
        transform.flipH && side == FadeSide.RIGHT -> copy(side = FadeSide.LEFT)
        transform.flipV && side == FadeSide.TOP -> copy(side = FadeSide.BOTTOM)
        transform.flipV && side == FadeSide.BOTTOM -> copy(side = FadeSide.TOP)
        else -> this
    }

    private fun drawLayer(project: StickerProject, layer: Layer, opacity: Float, canvas: Canvas, scale: Float, look: Look) {
        if (opacity <= 0f) return
        // Layers made of several strokes become transparent as a whole, not piece by piece.
        val grouped = opacity < 1f && layer !is ImageLayer
        if (grouped) canvas.saveLayerAlpha(null, (opacity * 255).toInt())
        when (layer) {
            is TextLayer -> drawText(layer, canvas)
            is ShapeLayer -> drawShape(layer, canvas)
            is DrawingLayer -> drawStrokes(layer.strokes, canvas)
            is ImageLayer -> {
                val source = project.source(layer.sourceId)
                val size = Layout.layerSize(project, layer, assets::typeface)
                if (source != null) {
                    val side = ceil(max(size.width / layer.crop.width, size.height / layer.crop.height) * scale).toInt().coerceAtLeast(16)
                    assets.layerPicture(project, layer, side)?.let {
                        drawPicture(canvas, it, layer.crop, size.width, size.height, ColorAdjust(), opacity, layer.fade.seen(layer.transform), look)
                    }
                }
            }
        }
        if (grouped) canvas.restore()
    }

    private fun drawText(layer: TextLayer, canvas: Canvas) {
        val paint = Layout.textPaint(layer, assets.typeface(layer.font))
        val lines = layer.text.split('\n')
        val metrics = paint.fontMetrics
        val lineHeight = (metrics.descent - metrics.ascent) * Layout.LINE_SPACING
        val total = lineHeight * lines.size
        layer.boxColor?.let { color ->
            val size = Layout.textSize(layer, paint)
            val box = RectF(-size.width / 2, -size.height / 2, size.width / 2, size.height / 2)
            canvas.drawRoundRect(box, layer.size * 0.28f, layer.size * 0.28f, Paint(Paint.ANTI_ALIAS_FLAG).also { it.color = color })
        }
        var baseline = -total / 2 - metrics.ascent + (lineHeight - (metrics.descent - metrics.ascent)) / 2
        for (line in lines) {
            if (layer.strokeWidth > 0) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = layer.strokeWidth * 2
                paint.color = layer.strokeColor
                canvas.drawText(line, 0f, baseline, paint)
            }
            paint.style = Paint.Style.FILL
            paint.color = layer.color
            canvas.drawText(line, 0f, baseline, paint)
            baseline += lineHeight
        }
    }

    private fun drawShape(layer: ShapeLayer, canvas: Canvas) {
        val path = Shapes.path(layer.shape, layer.size)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        if (layer.strokeWidth > 0) {
            paint.style = Paint.Style.STROKE
            paint.strokeJoin = Paint.Join.ROUND
            paint.strokeWidth = layer.strokeWidth * 2
            paint.color = layer.strokeColor
            canvas.drawPath(path, paint)
        }
        paint.style = Paint.Style.FILL
        paint.color = layer.color
        canvas.drawPath(path, paint)
    }

    companion object {
        private const val FADE_SIDE = 256f
        private val clear = PorterDuffXfermode(PorterDuff.Mode.CLEAR)

        /** Also used by the drawing tool while the finger is still on the screen. */
        fun drawStrokes(strokes: List<StrokePath>, canvas: Canvas) {
            val erases = strokes.any { it.eraser }
            if (erases) canvas.saveLayer(null, null)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            for (stroke in strokes) {
                paint.xfermode = if (stroke.eraser) clear else null
                paint.color = stroke.color
                paint.strokeWidth = stroke.width
                canvas.drawPath(smooth(stroke.points), paint)
            }
            if (erases) canvas.restore()
        }

        private fun smooth(points: List<Float>): Path = Path().apply {
            if (points.size < 2) return@apply
            moveTo(points[0], points[1])
            // A single tap leaves a dot.
            if (points.size < 4) lineTo(points[0] + 0.01f, points[1])
            for (i in 2 until points.size - 1 step 2) {
                val x = points[i - 2]
                val y = points[i - 1]
                quadTo(x, y, (x + points[i]) / 2, (y + points[i + 1]) / 2)
            }
            if (points.size >= 4) lineTo(points[points.size - 2], points[points.size - 1])
        }

        private fun matrixOf(adjust: ColorAdjust): ColorMatrix {
            val matrix = ColorMatrix().apply { setSaturation((1f + adjust.saturation).coerceAtLeast(0f)) }
            val gain = if (adjust.contrast >= 0) 1f + adjust.contrast * 1.2f else 1f + adjust.contrast * 0.8f
            val offset = 127.5f * (1f - gain) + adjust.brightness * 110f
            matrix.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        gain, 0f, 0f, 0f, offset,
                        0f, gain, 0f, 0f, offset,
                        0f, 0f, gain, 0f, offset,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                ),
            )
            return matrix
        }
    }
}

data class Extent(val width: Float, val height: Float)

/** Sizes in canvas units, before applying each element's own scale. Shared with the editor to draw selections. */
object Layout {
    internal const val LINE_SPACING = 1.02f

    /** At scale 1 a clip fits whole inside the canvas. */
    fun clipSize(project: StickerProject, clip: VisualClip): Extent? {
        val source = project.source(clip.sourceId) ?: return null
        return fit(source.width * clip.crop.width, source.height * clip.crop.height, project.canvas.width, project.canvas.height)
    }

    /** Scale that makes a clip cover the canvas, leaving no empty bands. */
    fun fillScale(project: StickerProject, clip: VisualClip): Float {
        val size = clipSize(project, clip) ?: return 1f
        return max(project.canvas.width / size.width, project.canvas.height / size.height)
    }

    fun layerSize(project: StickerProject, layer: Layer, typeface: (StickerFont) -> Typeface): Extent = when (layer) {
        is TextLayer -> textSize(layer, textPaint(layer, typeface(layer.font)))
        is ShapeLayer -> Extent(layer.size + layer.strokeWidth * 2, layer.size + layer.strokeWidth * 2)
        is ImageLayer -> project.source(layer.sourceId)?.let {
            fit(it.width * layer.crop.width, it.height * layer.crop.height, project.canvas.width, project.canvas.height)
        } ?: Extent(100f, 100f)
        is DrawingLayer -> {
            var x = 8f
            var y = 8f
            for (stroke in layer.strokes) if (!stroke.eraser) {
                for (i in stroke.points.indices step 2) {
                    x = max(x, kotlin.math.abs(stroke.points[i]) + stroke.width / 2)
                    y = max(y, kotlin.math.abs(stroke.points[i + 1]) + stroke.width / 2)
                }
            }
            Extent(x * 2, y * 2)
        }
    }

    private fun fit(w: Float, h: Float, maxWidth: Float, maxHeight: Float): Extent? {
        if (w <= 0 || h <= 0) return null
        val scale = min(maxWidth / w, maxHeight / h)
        return Extent(w * scale, h * scale)
    }

    internal fun textPaint(layer: TextLayer, typeface: Typeface) = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        this.typeface = typeface
        textSize = layer.size
        textAlign = Paint.Align.CENTER
        strokeJoin = Paint.Join.ROUND
    }

    internal fun textSize(layer: TextLayer, paint: Paint): Extent {
        val metrics = paint.fontMetrics
        val lines = layer.text.split('\n')
        val padding = if (layer.boxColor != null) layer.size * 0.3f else layer.strokeWidth
        return Extent(
            lines.maxOf { paint.measureText(it) }.coerceAtLeast(layer.size * 0.4f) + padding * 2,
            (metrics.descent - metrics.ascent) * LINE_SPACING * lines.size + (if (layer.boxColor != null) padding * 0.6f else padding),
        )
    }

    /** Whether a point of the canvas (as fractions) is inside an element. [margin] is in canvas units. */
    fun contains(project: StickerProject, size: Extent, transform: Transform, x: Float, y: Float, margin: Float): Boolean {
        val dx = (x - transform.cx) * project.canvas.width
        val dy = (y - transform.cy) * project.canvas.height
        val angle = -transform.rotation * PI / 180
        val localX = dx * cos(angle) - dy * sin(angle)
        val localY = dx * sin(angle) + dy * cos(angle)
        return kotlin.math.abs(localX) <= size.width * transform.scale / 2 + margin &&
            kotlin.math.abs(localY) <= size.height * transform.scale / 2 + margin
    }
}

object Shapes {
    /** Shape centered at the origin, inside a square of the given size. */
    fun path(kind: ShapeKind, size: Float): Path {
        val r = size / 2
        val path = Path()
        when (kind) {
            ShapeKind.CIRCLE -> path.addCircle(0f, 0f, r, Path.Direction.CW)
            ShapeKind.SQUARE -> path.addRoundRect(RectF(-r, -r, r, r), r * 0.3f, r * 0.3f, Path.Direction.CW)
            ShapeKind.STAR -> star(path, 5, r, r * 0.5f)
            ShapeKind.BURST -> star(path, 12, r, r * 0.72f)
            ShapeKind.HEART -> {
                path.moveTo(0f, r * 0.88f)
                path.cubicTo(-r * 1.5f, -r * 0.1f, -r * 0.85f, -r * 1.15f, 0f, -r * 0.42f)
                path.cubicTo(r * 0.85f, -r * 1.15f, r * 1.5f, -r * 0.1f, 0f, r * 0.88f)
            }
            ShapeKind.BUBBLE -> {
                path.addRoundRect(RectF(-r, -r * 0.78f, r, r * 0.5f), r * 0.42f, r * 0.42f, Path.Direction.CW)
                val tail = Path().apply {
                    moveTo(-r * 0.55f, r * 0.35f)
                    lineTo(-r * 0.68f, r * 0.95f)
                    lineTo(-r * 0.02f, r * 0.42f)
                    close()
                }
                path.op(tail, Path.Op.UNION)
            }
            ShapeKind.ARROW -> {
                path.moveTo(r, 0f)
                path.lineTo(r * 0.12f, -r * 0.78f)
                path.lineTo(r * 0.12f, -r * 0.32f)
                path.lineTo(-r, -r * 0.32f)
                path.lineTo(-r, r * 0.32f)
                path.lineTo(r * 0.12f, r * 0.32f)
                path.lineTo(r * 0.12f, r * 0.78f)
            }
            ShapeKind.LIGHTNING -> {
                path.moveTo(r * 0.22f, -r)
                path.lineTo(-r * 0.62f, r * 0.14f)
                path.lineTo(-r * 0.06f, r * 0.14f)
                path.lineTo(-r * 0.24f, r)
                path.lineTo(r * 0.62f, -r * 0.24f)
                path.lineTo(r * 0.06f, -r * 0.24f)
            }
        }
        path.close()
        return path
    }

    private fun star(path: Path, points: Int, outer: Float, inner: Float) {
        for (i in 0 until points * 2) {
            val radius = if (i % 2 == 0) outer else inner
            val angle = PI * i / points - PI / 2
            val x = (radius * cos(angle)).toFloat()
            val y = (radius * sin(angle)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
    }
}
