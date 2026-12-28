package dev.blakestickeraudio.model

/** Names of the files and elements of a project. They become names of files, so nothing in them can lead to another folder. */
val SafeName = Regex("[A-Za-z0-9_-]{1,64}")
val SafeFileName = Regex("""[A-Za-z0-9_-]{1,64}\.[A-Za-z0-9]{1,8}""")

/** More than anyone puts in a sticker, and little enough for any phone. */
private const val MAX_ELEMENTS = 300
private const val MAX_POINTS = 1_000_000
private const val MAX_CUTS = 5_000

/** A day: no source is longer. */
private const val MAX_SOURCE_US = 24 * 3_600_000_000L

/**
 * A project that came from outside, with every value inside what the editor itself can produce. Projects made with the
 * app do not change.
 *
 * @throws IllegalArgumentException if it is not one the app could have made
 */
fun StickerProject.checked(): StickerProject {
    val points = layers.filterIsInstance<DrawingLayer>().sumOf { layer -> layer.strokes.sumOf { it.points.size } }
    require(listOf(sources, clips, layers, audio).all { it.size <= MAX_ELEMENTS } && points <= MAX_POINTS) { "El proyecto es demasiado grande" }
    val ids = clips.map { it.id } + layers.map { it.id } + audio.map { it.id }
    val files = sources.map { it.fileName } + clips.flatMap { listOfNotNull(it.maskFile, it.frameMasksFile) } + layers.mapNotNull { (it as? ImageLayer)?.maskFile }
    require(
        (ids + sources.map { it.id }).all(SafeName::matches) && files.all(SafeFileName::matches) &&
            ids.toSet().size == ids.size && sources.distinctBy { it.id }.size == sources.size &&
            // Only pictures are checked as such: no other file can be used as one.
            layers.filterIsInstance<ImageLayer>().all { layer -> source(layer.sourceId)?.let { it.kind == SourceKind.IMAGE } != false },
    ) { "El proyecto está dañado" }
    val known = sources.map {
        it.copy(
            displayName = it.displayName.printable().take(200), mimeType = it.mimeType.take(100),
            // Only a picture has no duration.
            durationUs = it.durationUs.coerceIn(if (it.kind == SourceKind.IMAGE) 0 else 1, MAX_SOURCE_US),
            width = it.width.coerceIn(0, 100_000), height = it.height.coerceIn(0, 100_000), frames = it.frames.coerceIn(0, 100_000),
        )
    }
    return copy(
        name = name.printable().take(WhatsAppRules.MAX_NAME).ifBlank { "Proyecto importado" },
        sources = known,
        clips = clips.map { clip -> clip.checked(known.firstOrNull { it.id == clip.sourceId }) },
        layers = layers.map { it.checked() },
        audio = audio.map { it.checked() },
        outline = outline.copy(width = outline.width.coerceIn(0f, 60f)),
        fps = fps.coerceIn(1, 60),
        export = export.copy(quality = export.quality.coerceIn(1, 100), videoSize = export.videoSize.coerceIn(240, 1080), videoFps = export.videoFps.coerceIn(1, 60)),
        editor = editor.copy(playheadUs = editor.playheadUs.coerceIn(0, StickerProject.MAX_DURATION_US)),
    )
}

private fun VisualClip.checked(source: MediaSource?): VisualClip {
    val end = when (source?.kind) {
        null, SourceKind.IMAGE, SourceKind.AUDIO -> StickerProject.MAX_DURATION_US
        else -> source.durationUs
    }
    val from = inUs.coerceIn(0, end - 1)
    val to = outUs.coerceIn(from + 1, minOf(end, from + StickerProject.MAX_DURATION_US))
    // Preparing a video takes room and time: never more of it than the chosen part needs.
    val ready = TimeRange(windowInUs, windowOutUs)
    val most = source?.takeIf { it.kind != SourceKind.IMAGE }?.partToPrepare(from, to) ?: TimeRange(0, end)
    val fits = ready.startUs in 0..from && ready.endUs in to..end && ready.lengthUs <= maxOf(most.lengthUs, StickerProject.MAX_DURATION_US)
    val window = if (fits) ready else most
    return copy(
        windowInUs = window.startUs, windowOutUs = window.endUs, inUs = from, outUs = to,
        masksInUs = if (fits || frameMasksFile == null) masksInUs else masksInUs ?: windowInUs,
        masksOutUs = if (fits || frameMasksFile == null) masksOutUs else masksOutUs ?: windowOutUs,
        speed = speed.coerceIn(0.1f, 10f),
        cuts = if (cuts.isEmpty()) cuts else cuts.take(MAX_CUTS).filter { it.startUs >= 0 && it.endUs > it.startUs }.fold(emptyList(), Timeline::addCut),
        transform = transform.checked(), crop = crop.checked(), opacity = opacity.coerceIn(0f, 1f), fade = fade.checked(),
        adjust = ColorAdjust(adjust.brightness.coerceIn(-1f, 1f), adjust.contrast.coerceIn(-1f, 1f), adjust.saturation.coerceIn(-1f, 1f)),
        cutout = cutout.copy(strength = cutout.strength.coerceIn(0f, 1f), edge = cutout.edge.coerceIn(-20f, 20f), softness = cutout.softness.coerceIn(0f, 60f)),
    )
}

private fun AudioClip.checked(): AudioClip {
    val from = inUs.coerceIn(0, MAX_SOURCE_US)
    val longest = StickerProject.MAX_DURATION_US
    return copy(
        inUs = from, outUs = outUs.coerceIn(from + 1, from + longest), startUs = startUs.coerceIn(0, longest),
        volume = volume.coerceIn(0f, 4f), speed = speed.coerceIn(0.1f, 10f), fadeInUs = fadeInUs.coerceIn(0, longest), fadeOutUs = fadeOutUs.coerceIn(0, longest),
    )
}

private fun Layer.checked(): Layer {
    val from = startUs.coerceIn(0, StickerProject.MAX_DURATION_US)
    val placed = withTransform(transform.checked()).withTiming(from, endUs?.coerceAtLeast(from)).withOpacity(opacity.coerceIn(0f, 1f))
    return when (placed) {
        is TextLayer -> placed.copy(text = placed.text.take(2_000), size = placed.size.coerceIn(1f, 600f), strokeWidth = placed.strokeWidth.coerceIn(0f, 100f))
        is ImageLayer -> placed.copy(crop = placed.crop.checked(), fade = placed.fade.checked())
        is ShapeLayer -> placed.copy(size = placed.size.coerceIn(1f, 2_000f), strokeWidth = placed.strokeWidth.coerceIn(0f, 100f))
        is DrawingLayer -> placed.copy(strokes = placed.strokes.map { it.copy(width = it.width.coerceIn(0.1f, 300f)) })
    }
}

private fun Transform.checked() = copy(cx = cx.coerceIn(-10f, 10f), cy = cy.coerceIn(-10f, 10f), scale = scale.coerceIn(0.01f, 20f), rotation = rotation % 360f)
private fun FadeSpec.checked() = copy(amount = amount.coerceIn(0f, 1f))

private fun CropSpec.checked(): CropSpec =
    if (left >= 0f && top >= 0f && right <= 1f && bottom <= 1f && width >= 0.01f && height >= 0.01f) this else CropSpec(shape = shape)

/** Text from outside without line breaks nor invisible characters that change how what is around it is read. */
fun String.printable(): String = filterNot { it.isISOControl() || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' || it == '\u200E' || it == '\u200F' }
