package dev.blakestickeraudio

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.gif.AnimatedImageDecoder
import coil3.request.crossfade
import dev.blakestickeraudio.data.AppDatabase
import dev.blakestickeraudio.data.GalleryRepository
import dev.blakestickeraudio.data.ProjectRepository
import dev.blakestickeraudio.data.SettingsRepository
import dev.blakestickeraudio.data.StickerLibrary
import dev.blakestickeraudio.data.WhatsApp
import dev.blakestickeraudio.ui.importer.GalleryThumbnailFetcher
import dev.blakestickeraudio.ui.importer.ProjectFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class App : Application(), SingletonImageLoader.Factory {
    override fun onCreate() {
        super.onCreate()
        graph.scope.launch { graph.projects.deleteLeftovers() }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .components {
            add(GalleryThumbnailFetcher.Key())
            add(GalleryThumbnailFetcher.Factory())
            add(AnimatedImageDecoder.Factory())
        }
        .crossfade(150)
        // Everything shown is already on the phone: a second copy on disk would only waste space.
        .diskCache(null)
        .build()
}

/** The app's long-lived objects, created the first time they are needed. */
class Graph private constructor(context: Context) {
    /** For work that must finish even if its screen closes, such as saving. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val database = AppDatabase.open(context)
    val settings = SettingsRepository(context)
    val projects = ProjectRepository(context, database.projects(), settings)
    val library = StickerLibrary(context, database.library())
    val gallery = GalleryRepository(context)
    val whatsApp = WhatsApp(context)
    val factory = ProjectFactory(projects, settings)

    companion object {
        @Volatile private var instance: Graph? = null

        /** WhatsApp can start the app through its provider, before the application object is ready. */
        fun of(context: Context): Graph = instance ?: synchronized(this) {
            instance ?: Graph(context.applicationContext ?: context).also { instance = it }
        }
    }
}

val Context.graph: Graph get() = Graph.of(this)
