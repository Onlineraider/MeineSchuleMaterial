package app.meineschule.expressive.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.*
import app.meineschule.expressive.MainActivity
import app.meineschule.expressive.MsdApp
import app.meineschule.expressive.net.LowData
import java.util.concurrent.TimeUnit

object UpdateNotifier {
    private const val CH = "updates"
    private fun post(ctx: Context, text: String, pi: PendingIntent) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        if (Build.VERSION.SDK_INT >= 26) ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CH, "App-Updates", NotificationManager.IMPORTANCE_LOW))
        NotificationManagerCompat.from(ctx).notify(42, NotificationCompat.Builder(ctx, CH).setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle("MeineSchule").setContentText(text).setContentIntent(pi).setAutoCancel(true).build())
    }
    fun available(ctx: Context, version: String) = post(ctx, "Update $version verfügbar – öffne Einstellungen → App-Updates", PendingIntent.getActivity(ctx, 6, Intent(ctx, MainActivity::class.java).putExtra("open", "settings").addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    fun ready(ctx: Context, pi: PendingIntent) = post(ctx, "Update heruntergeladen – tippen zum Installieren", pi)
}

/** Prüft regelmäßig auf Updates (nur im WLAN/ungemessenen Netz). Mit „Automatisch installieren“ wird geladen und installiert, sonst nur gemeldet. */
class UpdateWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        if (!Updater.enabled || LowData.on) return Result.success()
        val c = (applicationContext as MsdApp).container
        val info = Updater.runCheck(applicationContext) ?: return Result.success()
        if (c.prefs.notifiedUpdate == info.version && !(c.prefs.autoUpdate.value && Updater.canInstall(applicationContext))) return Result.success()
        if (c.prefs.autoUpdate.value && Updater.canInstall(applicationContext)) {
            if (c.prefs.autoUpdateTried == info.version) return Result.success()   // nicht endlos erneut versuchen
            c.prefs.autoUpdateTried = info.version
            Updater.downloadAndInstall(applicationContext, info)
        } else { c.prefs.notifiedUpdate = info.version; UpdateNotifier.available(applicationContext, info.version) }
        return Result.success()
    }
    companion object {
        fun schedule(ctx: Context, on: Boolean) {
            val wm = WorkManager.getInstance(ctx)
            if (!on || !Updater.enabled) { wm.cancelUniqueWork("update"); return }
            wm.enqueueUniquePeriodicWork("update", ExistingPeriodicWorkPolicy.UPDATE, PeriodicWorkRequestBuilder<UpdateWorker>(12, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build()).build())
        }
    }
}
