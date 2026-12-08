package app.meineschule.expressive

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade

class MsdApp : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer; private set

    override fun onCreate() {
        super.onCreate()
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { java.io.File(filesDir, "last_crash.txt").writeText("${java.util.Date()}\nThread: ${t.name}\nFreier Heap: ${Runtime.getRuntime().let { (it.maxMemory() - (it.totalMemory() - it.freeMemory())) / 1048576 }} MB\n\n" + android.util.Log.getStackTraceString(e)) }
            old?.uncaughtException(t, e)
        }
        container = AppContainer(this)
        if (container.prefs.dataGuard.value && app.meineschule.expressive.net.DataGuardVpn.permissionIntent(this) == null) runCatching { app.meineschule.expressive.net.DataGuardVpn.start(this) }
        app.meineschule.expressive.work.Notifier.ensureChannel(this)
        app.meineschule.expressive.update.UpdateWorker.schedule(this, true)
        if (container.prefs.calSync.value) app.meineschule.expressive.work.CalendarSyncWorker.schedule(this, true)
        if (container.prefs.liveDay.value) app.meineschule.expressive.work.LiveDay.setEnabled(this, true)
    }

    /** Coil lädt Bilder über denselben OkHttp-Client → Bearer wird automatisch (nur für die eigene Origin) gesetzt. */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context).diskCache { coil3.disk.DiskCache.Builder().directory(okio.Path.Companion.run { java.io.File(context.cacheDir, "img").absolutePath.toPath() }).maxSizeBytes(64L * 1024 * 1024).build() }.components { add(OkHttpNetworkFetcherFactory(callFactory = { container.authedClient })) }.memoryCache { coil3.memory.MemoryCache.Builder().maxSizePercent(context, 0.25).build() }.crossfade(true).build()
}
