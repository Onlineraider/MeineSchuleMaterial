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

    private fun values(e: CalendarEvent, calId: Long?): ContentValues? {
        val s = Dates.parse(e.start) ?: return null
        val last = Dates.date(e.end)?.takeIf { !it.isBefore(s.toLocalDate()) } ?: s.toLocalDate()
        val v = ContentValues()
        if (calId != null) { v.put(Events.CALENDAR_ID, calId); v.put(Events._SYNC_ID, e.id) }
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

    /** Gleicht den MeineSchule-Kalender mit [events] ab. Rückgabe: Anzahl der Termine im Systemkalender. */
    fun sync(ctx: Context, events: List<CalendarEvent>): Int {
        val cr = ctx.contentResolver; val calId = calendarId(ctx, true) ?: error("Systemkalender nicht verfügbar")
        val existing = HashMap<String, Row>()
        cr.query(adapter(Events.CONTENT_URI), arrayOf(Events._ID, Events._SYNC_ID, Events.TITLE, Events.DTSTART, Events.DTEND, Events.DESCRIPTION, Events.EVENT_LOCATION, Events.ALL_DAY), "${Events.CALENDAR_ID}=?", arrayOf(calId.toString()), null)?.use { c ->
            while (c.moveToNext()) { val sid = c.getString(1) ?: continue; existing[sid] = Row(c.getLong(0), c.getString(2), c.getLong(3), if (c.isNull(4)) null else c.getLong(4), c.getString(5), c.getString(6), c.getInt(7) == 1) }
        }
        val ops = ArrayList<ContentProviderOperation>(); val seen = HashSet<String>()
        for (e in events) { if (e.id.isBlank() || !seen.add(e.id)) continue
            val v = values(e, null) ?: continue; val old = existing[e.id]
            if (old == null) ops += ContentProviderOperation.newInsert(adapter(Events.CONTENT_URI)).withValues(values(e, calId)!!).build()
            else if (old.title != v.getAsString(Events.TITLE) || old.start != v.getAsLong(Events.DTSTART) || old.end != v.getAsLong(Events.DTEND) || old.desc != v.getAsString(Events.DESCRIPTION) || old.loc != v.getAsString(Events.EVENT_LOCATION) || old.allDay != (v.getAsInteger(Events.ALL_DAY) == 1))
                ops += ContentProviderOperation.newUpdate(adapter(ContentUris.withAppendedId(Events.CONTENT_URI, old.id))).withValues(v).build()
        }
        existing.filterKeys { it !in seen }.values.forEach { ops += ContentProviderOperation.newDelete(adapter(ContentUris.withAppendedId(Events.CONTENT_URI, it.id))).build() }
        ops.chunked(100).forEach { cr.applyBatch(CalendarContract.AUTHORITY, ArrayList(it)) }
        return seen.size
    }

    /** Entfernt den MeineSchule-Kalender samt Terminen aus dem Systemkalender. */
    fun remove(ctx: Context) { if (!has(ctx)) return; runCatching { calendarId(ctx, false)?.let { ctx.contentResolver.delete(adapter(ContentUris.withAppendedId(Calendars.CONTENT_URI, it)), null, null) } } }
}
