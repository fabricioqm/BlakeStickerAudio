package dev.blakestickeraudio

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.blakestickeraudio.model.ProjectMode
import dev.blakestickeraudio.ui.editor.EditorViewModel
import dev.blakestickeraudio.ui.importer.Picked
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Stickers that are started and not finished do not pile up, and none is lost without the user saying so. */
@RunWith(AndroidJUnit4::class)
class UnfinishedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val graph = context.graph
    private val projects = graph.projects
    private val store = ViewModelStore()
    private val made = ArrayList<String>()
    private val picture = File(context.cacheDir, "unfinished.png").apply {
        outputStream().use { Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @After fun delete() {
        instrumentation.runOnMainSync { store.clear() }
        runBlocking { made.forEach { projects.delete(it) } }
        picture.delete()
    }

    private fun start(vararg files: File): String = runBlocking { graph.factory.create(ProjectMode.STATIC, files.map { Picked(Uri.fromFile(it)) }).project.id }.also { made += it }

    private fun open(id: String): EditorViewModel {
        lateinit var editor: EditorViewModel
        instrumentation.runOnMainSync { editor = EditorViewModel(graph, context, id).also { store.put(id, it) } }
        waitUntil { editor.project != null && editor.busy == null && editor.prepared > 0 }
        return editor
    }

    private fun leave(how: (then: () -> Unit) -> Unit) {
        var left = false
        instrumentation.runOnMainSync { how { left = true } }
        waitUntil { left }
        instrumentation.runOnMainSync { store.clear() }
    }

    private fun waitUntil(condition: () -> Boolean) {
        val limit = System.currentTimeMillis() + 8_000
        while (!condition()) {
            check(System.currentTimeMillis() < limit) { "No terminó a tiempo" }
            Thread.sleep(20)
        }
    }

    private fun listed(id: String) = runBlocking { projects.projects.first().any { it.id == id } }
    private fun files(id: String) = listOf(File(context.filesDir, "projects/$id"), File(context.cacheDir, "work/$id")).filter { it.exists() }

    @Test fun discardingLeavesNothing() {
        val id = start(picture)
        val editor = open(id)
        assertTrue(editor.mustAsk)
        instrumentation.runOnMainSync { editor.edit { it.copy(name = "Otro") } }
        leave(editor::discard)
        waitUntil { !listed(id) && files(id).isEmpty() }
        // Nothing that was still pending brings it back.
        Thread.sleep(1_200)
        assertFalse(listed(id))
        assertEquals(emptyList(), files(id))
        assertFalse(runBlocking { projects.isUndecided(id) })
    }

    @Test fun whatIsKeptIsNotAskedAboutAgain() {
        val id = start(picture)
        leave(open(id)::leave)
        waitUntil { !runBlocking { projects.isUndecided(id) } }
        assertTrue(listed(id))
        assertFalse(open(id).mustAsk)
        assertTrue(runBlocking { projects.leftHalfway() }.none { it.id == id })
    }

    @Test fun withTheEditorClosedByAndroidItIsAskedLater() {
        val withPicture = start(picture)
        val empty = start()
        val finished = start(picture)
        runBlocking { projects.save(projects.load(finished)!!.copy(stickerId = "sticker")) }
        val asked = runBlocking { projects.leftHalfway() }.map { it.id }
        assertTrue(withPicture in asked && finished !in asked && empty !in asked)
        assertFalse(listed(empty), "an empty one is not worth asking about")
        assertTrue(listed(finished) && listed(withPicture))
        // Until the user answers.
        assertTrue(withPicture in runBlocking { projects.leftHalfway() }.map { it.id })
        runBlocking { projects.decided(withPicture) }
        assertTrue(runBlocking { projects.leftHalfway() }.none { it.id == withPicture })
    }
}
