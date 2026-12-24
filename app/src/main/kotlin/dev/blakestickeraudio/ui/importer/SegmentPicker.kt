package dev.blakestickeraudio.ui.importer

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.compose.PlayerSurface
import dev.blakestickeraudio.design.MainButton
import dev.blakestickeraudio.design.Studio
import dev.blakestickeraudio.design.TopBar
import dev.blakestickeraudio.model.StickerProject
import dev.blakestickeraudio.ui.preciseTime
import dev.blakestickeraudio.ui.shortTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.abs

private const val MIN_US = 200_000L

/** Chooses which part of a long video will be edited. The original is kept whole and the part can be changed later. */
@OptIn(UnstableApi::class)
@Composable
fun SegmentPicker(choice: Choice, onCancel: () -> Unit, onDone: (Long, Long) -> Unit, initialFrom: Long = 0, initialTo: Long = 0) {
    val context = LocalContext.current
    val totalUs = choice.durationMs * 1000
    var from by remember { mutableLongStateOf(initialFrom) }
    var to by remember { mutableLongStateOf(if (initialTo > initialFrom) initialTo else minOf(totalUs, 10_000_000L)) }
    var head by remember { mutableLongStateOf(from) }
    var ratio by remember { mutableFloatStateOf(1f) }
    val player = remember {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(choice.uri))
            setSeekParameters(SeekParameters.CLOSEST_SYNC)
            repeatMode = Player.REPEAT_MODE_OFF
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width > 0 && size.height > 0) ratio = size.width * size.pixelWidthHeightRatio / size.height
            }
        }
        player.addListener(listener)
        onDispose { player.release() }
    }
    LaunchedEffect(player) {
        while (isActive) {
            head = player.currentPosition * 1000
            // Repeats the chosen part while playing.
            if (player.isPlaying && head >= to || player.playbackState == Player.STATE_ENDED) player.seekTo(from / 1000)
            delay(33)
        }
    }
    val thumbnails = remember { mutableStateListOf<Bitmap>() }
    LaunchedEffect(choice.uri) {
        withContext(Dispatchers.IO) {
            runCatching {
                MediaMetadataRetriever().use { retriever ->
                    retriever.setDataSource(context, choice.uri)
                    for (i in 0 until STRIP) {
                        if (!isActive) break
                        val time = totalUs * (2 * i + 1) / (2 * STRIP)
                        retriever.getScaledFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 160, 160)?.let {
                            withContext(Dispatchers.Main) { thumbnails += it }
                        }
                    }
                }
            }
        }
    }
    BackHandler(onBack = onCancel)

    Column(Modifier.fillMaxSize().background(Studio.Background).clickable(enabled = false) {}) {
        TopBar("Elige el tramo", subtitle = "El video original se conserva completo", onBack = onCancel)
        Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp), Alignment.Center) {
            PlayerSurface(
                player,
                Modifier.aspectRatio(ratio.coerceIn(0.3f, 3f)).clip(MaterialTheme.shapes.medium).clickable {
                    player.playWhenReady = !player.playWhenReady
                }.semantics { contentDescription = "Reproducir o pausar" },
            )
        }
        Column(Modifier.background(Studio.Surface).navigationBarsPadding().padding(Studio.Edge), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                Text(preciseTime(from), style = MaterialTheme.typography.titleMedium)
                Text("${preciseTime(to - from)} s", style = MaterialTheme.typography.titleMedium, color = Studio.VioletBright)
                Text(preciseTime(to), style = MaterialTheme.typography.titleMedium)
            }
            Canvas(
                Modifier.fillMaxWidth().height(62.dp).semantics { contentDescription = "Tramo elegido, arrastra los extremos" }.pointerInput(totalUs) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        fun timeAt(x: Float) = (x / size.width * totalUs).toLong().coerceIn(0, totalUs)
                        fun xAt(time: Long) = time.toFloat() / totalUs * size.width
                        val reach = 28.dp.toPx()
                        val toFrom = abs(down.position.x - xAt(from))
                        val toTo = abs(down.position.x - xAt(to))
                        val handle = when {
                            minOf(toFrom, toTo) > reach -> 0
                            toFrom < toTo -> -1
                            else -> 1
                        }
                        val grabbed = timeAt(down.position.x) - from
                        val length = to - from
                        player.playWhenReady = false
                        fun move(x: Float) {
                            val time = timeAt(x)
                            when (handle) {
                                -1 -> {
                                    from = time.coerceAtMost(to - MIN_US).coerceAtLeast(0)
                                    if (to - from > StickerProject.MAX_DURATION_US) to = from + StickerProject.MAX_DURATION_US
                                    player.seekTo(from / 1000)
                                }
                                1 -> {
                                    to = time.coerceAtLeast(from + MIN_US)
                                    if (to - from > StickerProject.MAX_DURATION_US) from = to - StickerProject.MAX_DURATION_US
                                    player.seekTo(to / 1000)
                                }
                                else -> {
                                    // The middle moves the whole part.
                                    val start = if (grabbed in 0..length) time - grabbed else time - length / 2
                                    from = start.coerceIn(0, totalUs - length)
                                    to = from + length
                                    player.seekTo(from / 1000)
                                }
                            }
                        }
                        horizontalDrag(down.id) {
                            it.consume()
                            move(it.position.x)
                        }
                        player.seekTo(from / 1000)
                        player.playWhenReady = true
                    }
                },
            ) {
                val radius = CornerRadius(10.dp.toPx())
                drawRoundRect(Studio.SurfaceHigh, cornerRadius = radius)
                val each = size.width / STRIP
                thumbnails.forEachIndexed { i, bitmap ->
                    val image = bitmap.asImageBitmap()
                    // Center crop of every frame.
                    val crop = minOf(image.width.toFloat() / each, image.height / size.height)
                    val w = (each * crop).toInt().coerceAtLeast(1)
                    val h = (size.height * crop).toInt().coerceAtLeast(1)
                    drawImage(
                        image, IntOffset((image.width - w) / 2, (image.height - h) / 2), IntSize(w, h),
                        IntOffset((i * each).toInt(), 0), IntSize(each.toInt() + 1, size.height.toInt()),
                    )
                }
                val a = from.toFloat() / totalUs * size.width
                val b = to.toFloat() / totalUs * size.width
                drawRect(Studio.Background.copy(alpha = 0.72f), size = Size(a, size.height))
                drawRect(Studio.Background.copy(alpha = 0.72f), Offset(b, 0f), Size(size.width - b, size.height))
                drawRoundRect(Studio.VioletBright, Offset(a, 0f), Size((b - a).coerceAtLeast(4f), size.height), radius, Stroke(3.dp.toPx()))
                for (x in listOf(a, b)) {
                    drawRoundRect(Studio.VioletBright, Offset(x - 6.dp.toPx(), 12.dp.toPx()), Size(12.dp.toPx(), size.height - 24.dp.toPx()), CornerRadius(6.dp.toPx()))
                    drawRoundRect(Studio.Background, Offset(x - 1.dp.toPx(), 24.dp.toPx()), Size(2.dp.toPx(), size.height - 48.dp.toPx()), CornerRadius(1.dp.toPx()))
                }
                val x = head.toFloat() / totalUs * size.width
                if (x in a..b) drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
            }
            Text(
                "Un sticker de WhatsApp dura hasta 10 s. Para video con sonido puedes usar hasta ${shortTime(StickerProject.MAX_DURATION_US / 1000)}.",
                style = MaterialTheme.typography.bodySmall, color = Studio.TextFaint,
            )
            MainButton("Usar este tramo", { onDone(from, to) }, Modifier.fillMaxWidth())
        }
    }
}

private const val STRIP = 9
