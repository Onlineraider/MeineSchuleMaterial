package app.meineschule.expressive.work

import android.content.Context
import androidx.work.*
import app.meineschule.expressive.MsdApp
import app.meineschule.expressive.data.CalendarSync
import app.meineschule.expressive.net.LowData
import java.util.concurrent.TimeUnit

/** Gleicht den Systemkalender regelmäßig mit dem MeineSchule-Kalender ab (alle 6 Stunden, nicht im Datensparmodus). */
class CalendarSyncWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as MsdApp).container
        if (!c.prefs.calSync.value || !CalendarSync.has(applicationContext) || LowData.on) return Result.success()
        if (!c.auth.isSignedIn && !c.auth.restore()) return Result.success()
        return try {
            if (c.api.school == null) c.api.school = c.prefs.school.value ?: c.auth.savedSchool
            if (c.api.school == null) return Result.success()
            val n = CalendarSync.sync(applicationContext, c.repos.calendar.index()); c.prefs.calSyncInfo = "${System.currentTimeMillis()}|$n"
            Result.success()
        } catch (e: SecurityException) { Result.success() } catch (e: Exception) { Result.retry() }
    }
    companion object {
        fun schedule(ctx: Context, on: Boolean) {
            val wm = WorkManager.getInstance(ctx)
            if (!on) { wm.cancelUniqueWork("calsync"); return }
            wm.enqueueUniquePeriodicWork("calsync", ExistingPeriodicWorkPolicy.UPDATE, PeriodicWorkRequestBuilder<CalendarSyncWorker>(6, TimeUnit.HOURS).setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
        }
    }
}
