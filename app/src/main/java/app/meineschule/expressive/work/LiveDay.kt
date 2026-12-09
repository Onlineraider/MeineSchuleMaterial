package app.meineschule.expressive.work

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.*
import app.meineschule.expressive.MainActivity
import app.meineschule.expressive.MsdApp
import app.meineschule.expressive.core.Dates
import app.meineschule.expressive.data.*
import app.meineschule.expressive.net.LowData
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/**
 * Live-Aktivität für den Schultag: eine fortlaufende Benachrichtigung mit Tagesfortschritt, unterteilt in Stunden und Pausen.
 * Android 16+ (API 36): „Live-Update“ mit [Notification.ProgressStyle] (Segmente = Stunden/Pausen, Statuschip mit Restzeit); ältere Versionen: normale Fortschrittsbenachrichtigung.
 * Aktualisiert wird per Wecker jede Minute – nur zwischen 15 Min. vor der ersten Stunde und dem Schulende, aus einem lokal gespeicherten Tages-Schnappschuss (kein Netz nötig).
 */
object LiveDay {
    private const val CH = "liveday"; private const val ID = 4711; private const val ACT = "app.meineschule.expressive.LIVE_TICK"
    private const val LEAD = 15

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("liveday", Context.MODE_PRIVATE)
    fun enabled(ctx: Context) = (ctx.applicationContext as MsdApp).container.prefs.liveDay.value

    fun save(ctx: Context, date: LocalDate, dp: DayProgress) {
        val ser = dp.serialize(); val p = prefs(ctx)
        if (p.getString("date", null) == date.toString() && p.getString("segs", null) == ser) return
        p.edit().putString("date", date.toString()).putString("segs", ser).apply()
        tick(ctx)
    }

    fun setEnabled(ctx: Context, on: Boolean) {
        val wm = WorkManager.getInstance(ctx)
        if (!on) { wm.cancelUniqueWork("liveday"); cancelAlarm(ctx); nm(ctx).cancel(ID); return }
        wm.enqueueUniquePeriodicWork("liveday", ExistingPeriodicWorkPolicy.UPDATE, PeriodicWorkRequestBuilder<LiveDayWorker>(3, TimeUnit.HOURS).setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
        tick(ctx)
    }

    private fun nm(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)
    private fun alarmIntent(ctx: Context) = PendingIntent.getBroadcast(ctx, 0, Intent(ctx, LiveDayReceiver::class.java).setAction(ACT), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private fun cancelAlarm(ctx: Context) { ctx.getSystemService(AlarmManager::class.java).cancel(alarmIntent(ctx)) }
    private fun alarmAt(ctx: Context, atMillis: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java); val pi = alarmIntent(ctx)
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
    }
    private fun millisAtMinute(min: Int): Long = LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).plusMinutes(min.toLong()).toInstant().toEpochMilli()

    /** Zustand berechnen, Benachrichtigung setzen/entfernen und den nächsten Wecker stellen. */
    fun tick(ctx: Context) {
        runCatching {
            if (!enabled(ctx)) { nm(ctx).cancel(ID); cancelAlarm(ctx); return }
            val p = prefs(ctx); val dp = DayProgress.parse(p.getString("segs", null))
            if (dp == null || p.getString("date", null) != LocalDate.now().toString()) { nm(ctx).cancel(ID); return }
            val now = Dates.minutesNow()
            when (val st = dp.at(now)) {
                is DayState.Finished -> { nm(ctx).cancel(ID); cancelAlarm(ctx) }
                is DayState.Before -> if (st.minutesToStart > LEAD) { nm(ctx).cancel(ID); alarmAt(ctx, millisAtMinute(dp.start - LEAD)) } else { post(ctx, dp, st, now); alarmAt(ctx, System.currentTimeMillis() + 60_000) }
                is DayState.Running -> { post(ctx, dp, st, now); alarmAt(ctx, System.currentTimeMillis() + 60_000) }
            }
        }
    }

    private fun hm(min: Int) = "%02d:%02d".format(min / 60, min % 60)
    private fun color(k: SegKind) = when (k) { SegKind.Lesson -> 0xFF5B6CFF.toInt(); SegKind.Cancelled -> 0xFFD9534F.toInt(); SegKind.Free -> 0xFF4DB6AC.toInt(); SegKind.Break -> 0xFFB0B7C3.toInt() }

    private fun post(ctx: Context, dp: DayProgress, st: DayState, now: Double) {
        if (Build.VERSION.SDK_INT >= 26) nm(ctx).createNotificationChannel(NotificationChannel(CH, "Schultag (Live)", NotificationManager.IMPORTANCE_LOW))
        fun roomOf(x: Seg?) = x?.room?.let { "R $it" }
        val (title, text, chip) = when (st) {
            is DayState.Before -> Triple("Schulbeginn in ${st.minutesToStart} Min.", "${st.first.label}${roomOf(st.first)?.let { ", $it" } ?: ""} um ${hm(st.first.from)}", "${st.minutesToStart} Min")
            is DayState.Running -> {
                val s = st.seg; val nx = st.next
                val title = when (s.kind) { SegKind.Break -> "Pause"; SegKind.Cancelled -> "Entfall: ${s.label}"; else -> listOfNotNull(s.label, roomOf(s)).joinToString(" · ") } + " · noch ${st.left} Min."
                // Zeile 2: Vertretung/Raumwechsel hat Vorrang, sonst Lehrkraft; dann die nächste Stunde mit Raum
                val now = if (s.kind == SegKind.Lesson) (s.note ?: s.teacher) else null
                val after = nx?.let { n -> val target = if (n.kind == SegKind.Break) st.next.let { _ -> dp.segs.getOrNull(st.index + 2) } else n
                    if (n.kind == SegKind.Break && s.kind != SegKind.Break) "danach Pause (${n.len} Min.)" + (target?.let { t -> ", dann ${t.label}${roomOf(t)?.let { r -> " $r" } ?: ""}" } ?: "")
                    else "danach ${n.label}${roomOf(n)?.let { r -> ", $r" } ?: ""}" + (n.note?.let { " – $it" } ?: "") } ?: "letzte Stunde"
                Triple(title, listOfNotNull("bis ${hm(s.to)}", now, after).joinToString(" · "), "${st.left} Min")
            }
            else -> return
        }
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val progress = (now - dp.start).toInt().coerceIn(0, dp.total)
        val n: Notification = if (Build.VERSION.SDK_INT >= 36) modern(ctx, dp, title, text, chip, progress, open) else
            NotificationCompat.Builder(ctx, CH).setSmallIcon(android.R.drawable.ic_menu_agenda).setContentTitle(title).setContentText(text).setProgress(dp.total, progress, false)
                .setOngoing(true).setOnlyAlertOnce(true).setSilent(true).setContentIntent(open).setCategory(NotificationCompat.CATEGORY_PROGRESS).build()
        runCatching { nm(ctx).notify(ID, n) }
    }

    @androidx.annotation.RequiresApi(36)
    private fun modern(ctx: Context, dp: DayProgress, title: String, text: String, chip: String, progress: Int, open: PendingIntent): Notification {
        val style = Notification.ProgressStyle().setStyledByProgress(true)
            .setProgressSegments(dp.segs.map { Notification.ProgressStyle.Segment(it.len).setColor(color(it.kind)) })
            .setProgress(progress)
        return Notification.Builder(ctx, CH).setSmallIcon(android.R.drawable.ic_menu_agenda).setContentTitle(title).setContentText(text).setStyle(style)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open).setCategory(Notification.CATEGORY_PROGRESS)
            .setShortCriticalText(chip).setRequestPromotedOngoing(true).build()
    }
}

class LiveDayReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) { LiveDay.tick(ctx) }   // Wecker, Neustart, App-Update, Zeitumstellung
}

/** Holt (mit Netz) alle paar Stunden den heutigen Plan, damit die Live-Aktivität auch ohne App-Start funktioniert. */
class LiveDayWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as MsdApp).container
        if (!c.prefs.liveDay.value || LowData.on) return Result.success()
        if (!c.auth.isSignedIn && !c.auth.restore()) return Result.success()
        return try {
            if (c.api.school == null) c.api.school = c.prefs.school.value ?: c.auth.savedSchool
            if (c.api.school == null) return Result.success()
            val d = LocalDate.now(); val st = c.repos.school.index().students.firstOrNull() ?: return Result.success()
            val sched = c.repos.schedule(d, st.id)
            DayProgress.build(sched.days.firstOrNull { it.date == d }, c.prefs.effectiveTimes(sched.startTimes))?.let { LiveDay.save(applicationContext, d, it) }
            Result.success()
        } catch (e: Exception) { Result.retry() }
    }
}
