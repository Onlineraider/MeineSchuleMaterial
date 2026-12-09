package app.meineschule.expressive.data

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import app.meineschule.expressive.core.Dates
import app.meineschule.expressive.ui.screens.allDay
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Einseitige Synchronisation MeineSchule → Systemkalender. Es wird ein eigener, lokaler Kalender „MeineSchule“ angelegt (schreibgeschützt für andere Apps);
 * Termine werden über ihre Server-ID zugeordnet, neu angelegt, geändert oder entfernt. Änderungen im Systemkalender wirken nie zurück.
 */
object CalendarSync {
    const val ACCOUNT = "MeineSchule"
    private const val PKG = "app.meineschule.expressive"
    val permissions = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
    fun has(ctx: Context) = permissions.all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }

    private fun adapter(u: Uri) = u.buildUpon().appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(Calendars.ACCOUNT_NAME, ACCOUNT).appendQueryParameter(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL).build()

    private fun calendarId(ctx: Context, create: Boolean): Long? {
        ctx.contentResolver.query(Calendars.CONTENT_URI, arrayOf(Calendars._ID), "${Calendars.ACCOUNT_NAME}=? AND ${Calendars.ACCOUNT_TYPE}=?", arrayOf(ACCOUNT, CalendarContract.ACCOUNT_TYPE_LOCAL), null)?.use { if (it.moveToFirst()) return it.getLong(0) }
        if (!create) return null
        val v = ContentValues().apply {
            put(Calendars.ACCOUNT_NAME, ACCOUNT); put(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL); put(Calendars.NAME, "meineschule"); put(Calendars.CALENDAR_DISPLAY_NAME, "MeineSchule")
            put(Calendars.CALENDAR_COLOR, 0xFF5B6CFF.toInt()); put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_READ); put(Calendars.OWNER_ACCOUNT, ACCOUNT)
            put(Calendars.VISIBLE, 1); put(Calendars.SYNC_EVENTS, 1); put(Calendars.CALENDAR_TIME_ZONE, ZoneId.systemDefault().id)
        }
        return ctx.contentResolver.insert(adapter(Calendars.CONTENT_URI), v)?.let { ContentUris.parseId(it) }
    }

    private class Row(val id: Long, val title: String?, val start: Long, val end: Long?, val desc: String?, val loc: String?, val allDay: Boolean)

    private fun values(e: CalendarEvent, calId: Long?, local: Boolean = true): ContentValues? {
        val s = Dates.parse(e.start) ?: return null
        val last = Dates.date(e.end)?.takeIf { !it.isBefore(s.toLocalDate()) } ?: s.toLocalDate()
        val v = ContentValues()
        if (calId != null) { v.put(Events.CALENDAR_ID, calId); v.put(Events.CUSTOM_APP_PACKAGE, PKG); v.put(Events.CUSTOM_APP_URI, e.id); if (local) v.put(Events._SYNC_ID, e.id) }
        v.put(Events.TITLE, e.title); v.put(Events.DESCRIPTION, listOfNotNull(e.text?.takeIf { it.isNotBlank() }, e.creator?.let { "Eingetragen von $it" }).joinToString("\n\n").ifBlank { null }); v.put(Events.EVENT_LOCATION, e.location)
        if (e.allDay) {   // Ganztägig: UTC-Mitternacht, Ende exklusiv
            v.put(Events.ALL_DAY, 1); v.put(Events.EVENT_TIMEZONE, "UTC")
            v.put(Events.DTSTART, s.toLocalDate().atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()); v.put(Events.DTEND, last.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
        } else {
            val zone = ZoneId.systemDefault(); val st = s.atZone(zone).toInstant().toEpochMilli()
            val en = Dates.parse(e.end)?.takeIf { it.isAfter(s) }?.atZone(zone)?.toInstant()?.toEpochMilli() ?: (st + 3_600_000)
            v.put(Events.ALL_DAY, 0); v.put(Events.EVENT_TIMEZONE, zone.id); v.put(Events.DTSTART, st); v.put(Events.DTEND, en)
        }
        return v
    }

    class Target(val id: Long, val name: String, val account: String)
    /** Beschreibbare Kalender des Geräts (z. B. das Google-Konto) – ohne den eigenen MeineSchule-Kalender. */
    fun targets(ctx: Context): List<Target> = buildList {
        if (!has(ctx)) return@buildList
        ctx.contentResolver.query(Calendars.CONTENT_URI, arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME, Calendars.ACCOUNT_TYPE), "${Calendars.CALENDAR_ACCESS_LEVEL}>=?", arrayOf(Calendars.CAL_ACCESS_CONTRIBUTOR.toString()), "${Calendars.ACCOUNT_NAME}, ${Calendars.CALENDAR_DISPLAY_NAME}")?.use { c ->
            while (c.moveToNext()) if (!(c.getString(2) == ACCOUNT && c.getString(3) == CalendarContract.ACCOUNT_TYPE_LOCAL)) add(Target(c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty()))
        }
    }
    private fun targetId(ctx: Context): Long = (ctx.applicationContext as app.meineschule.expressive.MsdApp).container.prefs.calTarget.value

    /** Gleicht den Ziel-Kalender (eigener Kalender „MeineSchule“ oder ein gewählter Gerätekalender) mit [events] ab. Rückgabe: Anzahl der Termine. */
    fun sync(ctx: Context, events: List<CalendarEvent>): Int {
        val cr = ctx.contentResolver; val chosen = targetId(ctx).takeIf { it > 0 && targets(ctx).any { t -> t.id == it } }
        val local = chosen == null; val calId = chosen ?: calendarId(ctx, true) ?: error("Systemkalender nicht verfügbar")
        fun uri(u: Uri) = if (local) adapter(u) else u
        val existing = HashMap<String, Row>()
        val sel = "${Events.CALENDAR_ID}=?" + if (local) "" else " AND ${Events.CUSTOM_APP_PACKAGE}=?"
        cr.query(uri(Events.CONTENT_URI), arrayOf(Events._ID, Events.CUSTOM_APP_URI, Events.TITLE, Events.DTSTART, Events.DTEND, Events.DESCRIPTION, Events.EVENT_LOCATION, Events.ALL_DAY, Events._SYNC_ID), sel, if (local) arrayOf(calId.toString()) else arrayOf(calId.toString(), PKG), null)?.use { c ->
            while (c.moveToNext()) { val sid = c.getString(1) ?: c.getString(8) ?: continue; existing[sid] = Row(c.getLong(0), c.getString(2), c.getLong(3), if (c.isNull(4)) null else c.getLong(4), c.getString(5), c.getString(6), c.getInt(7) == 1) }
        }
        val ops = ArrayList<ContentProviderOperation>(); val seen = HashSet<String>()
        for (e in events) { if (e.id.isBlank() || !seen.add(e.id)) continue
            val v = values(e, null, local) ?: continue; val old = existing[e.id]
            if (old == null) ops += ContentProviderOperation.newInsert(uri(Events.CONTENT_URI)).withValues(values(e, calId, local)!!).build()
            else if (old.title != v.getAsString(Events.TITLE) || old.start != v.getAsLong(Events.DTSTART) || old.end != v.getAsLong(Events.DTEND) || old.desc != v.getAsString(Events.DESCRIPTION) || old.loc != v.getAsString(Events.EVENT_LOCATION) || old.allDay != (v.getAsInteger(Events.ALL_DAY) == 1))
                ops += ContentProviderOperation.newUpdate(uri(ContentUris.withAppendedId(Events.CONTENT_URI, old.id))).withValues(v).build()
        }
        existing.filterKeys { it !in seen }.values.forEach { ops += ContentProviderOperation.newDelete(uri(ContentUris.withAppendedId(Events.CONTENT_URI, it.id))).build() }
        ops.chunked(100).forEach { cr.applyBatch(CalendarContract.AUTHORITY, ArrayList(it)) }
        return seen.size
    }

    /** Entfernt alle von MeineSchule angelegten Termine (im Zielkalender) bzw. den eigenen Kalender samt Terminen. */
    fun remove(ctx: Context, target: Long = targetId(ctx)) {
        if (!has(ctx)) return
        runCatching {
            if (target > 0) ctx.contentResolver.delete(Events.CONTENT_URI, "${Events.CALENDAR_ID}=? AND ${Events.CUSTOM_APP_PACKAGE}=?", arrayOf(target.toString(), PKG))
            calendarId(ctx, false)?.let { ctx.contentResolver.delete(adapter(ContentUris.withAppendedId(Calendars.CONTENT_URI, it)), null, null) }
        }
    }
}
