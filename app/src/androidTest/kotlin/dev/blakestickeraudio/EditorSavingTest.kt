package dev.blakestickeraudio

import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.blakestickeraudio.model.ProjectMode
import dev.blakestickeraudio.ui.editor.EditorViewModel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** The editor and the export screen write the same project: neither may undo what the other saved. */
@RunWith(AndroidJUnit4::class)
class EditorSavingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val projects = context.graph.projects
    private val store = ViewModelStore()
    private lateinit var id: String
    private lateinit var editor: EditorViewModel

    @Before fun open() {
        id = runBlocking { projects.create(ProjectMode.STATIC, "Prueba").id }
        instrumentation.runOnMainSync { editor = EditorViewModel(context.graph, context, id).also { store.put("editor", it) } }
        waitUntil { editor.project != null }
    }

    @After fun delete() {
        runBlocking { projects.delete(id) }
    }

    private fun onMain(work: () -> Unit) = instrumentation.runOnMainSync(work)

    private fun waitUntil(condition: () -> Boolean) {
        val limit = System.currentTimeMillis() + 5_000
        while (!condition()) {
            check(System.currentTimeMillis() < limit) { "No terminó a tiempo" }
            Thread.sleep(20)
        }
    }

    private fun stored() = runBlocking { assertNotNull(projects.load(id)) }

    @Test fun closingTheEditorKeepsWhatTheExportSaved() {
        var saved = false
        onMain { editor.saveNow { saved = true } }
        waitUntil { saved }
        // Exporting links the project to its sticker while the editor waits behind.
        runBlocking { projects.save(stored().copy(stickerId = "sticker", fps = 24)) }
        onMain { store.clear() }
        Thread.sleep(700)
        assertEquals("sticker", stored().stickerId)
        assertEquals(24, stored().fps)
    }

    @Test fun closingTheEditorSavesPendingEdits() {
        onMain {
            editor.edit { it.copy(fps = 8) }
            store.clear()
        }
        waitUntil { stored().fps == 8 }
    }
}
