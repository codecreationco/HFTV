package com.hftv.tv

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.hftv.tv.data.Catalog
import com.hftv.tv.data.EmbyClient
import com.hftv.tv.data.Lists
import com.hftv.tv.data.SessionStore
import com.hftv.tv.data.Shelves
import com.hftv.tv.data.Versions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okio.Path.Companion.toPath
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HftvApp : Application(), SingletonImageLoader.Factory {
    lateinit var session: SessionStore
        private set
    lateinit var emby: EmbyClient
        private set
    lateinit var versions: Versions
        private set
    lateinit var shelves: Shelves
        private set
    lateinit var lists: Lists
        private set
    lateinit var catalog: Catalog
        private set

    /** Outlives screens: used for the final "stopped" report after the player closes. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        instance = this
        CrashLog.install(this)
        session = SessionStore(this)
        emby = EmbyClient(session)
        versions = Versions(this, emby)
        lists = Lists(emby)
        shelves = Shelves(this, emby, lists)
        catalog = Catalog(this, emby, session, appScope)
    }

    /** 15% of an ordinary app's share, not of the large one the player gets. */
    private val imageMemory by lazy {
        (getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).memoryClass * 1024L * 1024 * 15 / 100
    }

    // The box has 2 GB RAM: small memory cache, small images.
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { emby.http })) }
            .memoryCache { MemoryCache.Builder().maxSizeBytes(imageMemory).build() }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(cacheDir, "img").absolutePath.toPath())
                    .maxSizeBytes(150L * 1024 * 1024)
                    .build()
            }
            .build()

    companion object {
        lateinit var instance: HftvApp
            private set
    }
}

/** Saves the last crash to a file so the next launch can show it on screen (no adb on the box). */
object CrashLog {
    private const val FILE = "last_crash.txt"

    fun install(context: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                File(context.filesDir, FILE).writeText(
                    "$time  HFTV ${BuildConfig.VERSION_NAME}\n\n" + error.stackTraceToString().take(8000)
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }

    fun read(context: Context): String? = File(context.filesDir, FILE).takeIf { it.exists() }?.readText()

    fun clear(context: Context) {
        File(context.filesDir, FILE).delete()
    }
}
