package dev.blakestickeraudio.ui.importer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dev.blakestickeraudio.Graph
import dev.blakestickeraudio.data.NewSticker
import dev.blakestickeraudio.data.Pack
import dev.blakestickeraudio.media.ProjectExporter
import dev.blakestickeraudio.model.SteadyProgress
import dev.blakestickeraudio.model.WhatsAppRules
import dev.blakestickeraudio.ui.readable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.Executors

/**
 * Turns each picture or GIF into a finished sticker, exactly as it is. Every one keeps its own project, so it can be edited
 * afterwards.
 */
class StickerBatch(private val graph: Graph, private val context: Context) {
    /**
     * @param failures why some of the files could not be used
     * @param shortened how many were longer than what WhatsApp admits, and were cut
     */
    class Result(val stickers: List<String>, val failures: List<String>, val shortened: Int)

    /**
     * @param index the file it is working on
     * @param whole progress of all of them, from 0 to 1, or [SteadyProgress.UNKNOWN]
     * @param attempt how many times it has tried to make this one fit in WhatsApp
     */
    class Step(val index: Int, val whole: Float, val attempt: Int)

    /**
     * Stickers follow the order of [picks]. If it is cancelled, nothing is left of the ones already made.
     *
     * @param pack where to put them, or null to leave them loose in the library
     * @param finished they already were stickers, of this app or another
     * @param smooth see [ProjectFactory.create]
     */
    suspend fun create(picks: List<Picked>, pack: Pack?, finished: Boolean = false, smooth: Boolean? = null, onStep: (Step) -> Unit = {}): Result {
        val projects = ArrayList<String>()
        val stickers = ArrayList<String>()
        val failures = ArrayList<String>()
        var shortened = 0
        val thread = Executors.newSingleThreadExecutor { Thread(it, "batch") }.asCoroutineDispatcher()
        try {
            picks.forEachIndexed { index, pick ->
                var attempt = 0
                var reached = index / picks.size.toFloat()
                /** With several files, the ones already done are always known. */
                fun report(own: Float) {
                    if (own >= 0) reached = maxOf(reached, (index + own) / picks.size)
                    onStep(Step(index, if (own < 0 && picks.size == 1) SteadyProgress.UNKNOWN else reached, attempt))
                }
                report(if (picks.size == 1) SteadyProgress.UNKNOWN else 0f)
                try {
                    val project = graph.factory.create(null, listOf(pick), pack, finished, smooth).project
                    projects += project.id
                    val image = withContext(thread) {
                        val workspace = graph.projects.workspace(project.id)
                        val steady = SteadyProgress(::report)
                        workspace.prepare(project, steady.stage(0.2f))
                        ProjectExporter(context, workspace).sticker(project, project.export, { attempt = it }, steady.stage(1f))
                    }
                    if (!image.fits) throw IOException("Pesa más de lo que admite WhatsApp")
                    // Not halfway: a sticker saved but not counted could not be removed.
                    val sticker = withContext(NonCancellable) {
                        graph.library.save(NewSticker(project.name, image.webp, projectId = project.id)).also { stickers += it.id }
                    }
                    if (project.sources.any { it.durationUs > WhatsAppRules.MAX_ANIMATION_MS * 1000L }) shortened++
                    // Without it only the picture in the list of projects is missing, until it is edited.
                    runCatching { withContext(Dispatchers.Default) { thumbnail(image.webp) }?.let { graph.projects.saveThumbnail(project.id, it) } }
                    graph.projects.save(project.copy(stickerId = sticker.id))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failures += e.readable("No se pudo abrir un archivo")
                    // Its project was left without a sticker.
                    if (projects.size > stickers.size) graph.projects.delete(projects.removeAt(projects.lastIndex))
                }
            }
            if (stickers.isEmpty()) throw IOException(failures.firstOrNull() ?: "No se pudo crear ningún sticker")
            // All at once: for WhatsApp it is a single change.
            if (pack != null) graph.library.addToPack(pack.id, stickers)
            return Result(stickers, failures, shortened)
        } catch (e: Throwable) {
            withContext(NonCancellable) {
                graph.library.delete(stickers)
                projects.forEach { graph.projects.delete(it) }
            }
            throw e
        } finally {
            thread.close()
        }
    }

    private fun thumbnail(webp: ByteArray): Bitmap? =
        BitmapFactory.decodeByteArray(webp, 0, webp.size)?.let { Bitmap.createScaledBitmap(it, THUMBNAIL_SIDE, THUMBNAIL_SIDE, true) }

    private companion object {
        const val THUMBNAIL_SIDE = 256
    }
}
