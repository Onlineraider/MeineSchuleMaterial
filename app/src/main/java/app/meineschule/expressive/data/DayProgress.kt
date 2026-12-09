package app.meineschule.expressive.data

enum class SegKind { Lesson, Cancelled, Free, Break }
/** Abschnitt des Tages in Minuten seit Mitternacht. */
data class Seg(val kind: SegKind, val label: String, val from: Int, val to: Int, val room: String? = null, val teacher: String? = null, val note: String? = null) {
    val len get() = to - from
    /** „Raum 204“-artige Kurzinfo für Anzeigen. */
    val roomText get() = room?.let { "Raum $it" }
}

sealed interface DayState {
    data class Before(val minutesToStart: Int, val first: Seg) : DayState
    /** [done] 0..1 im aktuellen Abschnitt, [left] verbleibende Minuten (aufgerundet), [next] der folgende Abschnitt. */
    data class Running(val seg: Seg, val index: Int, val done: Float, val left: Int, val next: Seg?) : DayState
    data object Finished : DayState
}

/**
 * Tagesverlauf aus Stundenplan + Stundenzeiten: Jede Stunde läuft ab ihrem erkannten Beginn für die Stundenlänge.
 * Beginnt danach nicht sofort die nächste, ist die Lücke eine Pause; leere Slots mitten am Tag sind Freistunden.
 */
class DayProgress(val segs: List<Seg>) {
    val start get() = segs.first().from
    val end get() = segs.last().to
    val total get() = end - start

    fun at(nowMin: Double): DayState {
        if (nowMin < start) return DayState.Before(Math.ceil(start - nowMin).toInt(), segs.first())
        val i = segs.indexOfFirst { nowMin < it.to }
        if (i < 0) return DayState.Finished
        val s = segs[i]
        return DayState.Running(s, i, ((nowMin - s.from) / s.len).toFloat().coerceIn(0f, 1f), Math.ceil(s.to - nowMin).toInt().coerceAtLeast(1), segs.getOrNull(i + 1))
    }

    private fun clean(x: String?) = x.orEmpty().replace(Regex("[;|\\n]"), " ")
    fun serialize() = segs.joinToString(";") { s -> "${s.kind.ordinal}|${s.from}|${s.to}|${clean(s.room)}|${clean(s.teacher)}|${clean(s.note)}|${clean(s.label)}" }

    companion object {
        fun parse(s: String?): DayProgress? = runCatching {
            s?.split(';')?.filter { it.isNotBlank() }?.map { p -> val f = p.split('|', limit = 7); Seg(SegKind.entries[f[0].toInt()], f[6], f[1].toInt(), f[2].toInt(), f[3].ifEmpty { null }, f[4].ifEmpty { null }, f[5].ifEmpty { null }) }?.takeIf { it.isNotEmpty() }?.let { DayProgress(it) }
        }.getOrNull()

        fun build(day: ScheduleDay?, times: List<TimeRange>): DayProgress? {
            val lessons = day?.activeSlots?.mapNotNull { s ->
                val t = (s.time ?: times.getOrNull(s.index))?.minutes() ?: return@mapNotNull null
                if (t.second <= t.first) return@mapNotNull null
                val live = s.entries.filter { !it.cancelled }
                when {
                    live.isNotEmpty() -> {
                        val e0 = live.first(); fun ex(l: LessonEntry, k: String) = l.extra.firstOrNull { it.first == k }?.second
                        fun diff(k: String) = e0.diffs.firstOrNull { it.first.contains(k, true) }
                        val tDiff = diff("lehr") ?: diff("teach"); val rDiff = diff("raum") ?: diff("room")
                        val notes = listOfNotNull(tDiff?.let { "Vertretung: ${it.third.ifBlank { it.second }}" + if (it.second.isNotBlank() && it.third.isNotBlank()) " (statt ${it.second})" else "" },
                            rDiff?.let { "Raumwechsel: ${it.third.ifBlank { it.second }}" + if (it.second.isNotBlank() && it.third.isNotBlank()) " (statt ${it.second})" else "" }, if (tDiff == null && rDiff == null && e0.changed) (e0.reason ?: "Änderung") else null)
                        Seg(SegKind.Lesson, live.joinToString(" / ") { it.subject }.take(40), t.first, t.second, room = live.mapNotNull { ex(it, "Raum") }.distinct().joinToString("/").ifEmpty { null },
                            teacher = live.mapNotNull { ex(it, "Lehrer") }.distinct().joinToString(", ").ifEmpty { null }, note = notes.joinToString(" · ").ifEmpty { null })
                    }
                    s.entries.isNotEmpty() -> Seg(SegKind.Cancelled, s.entries.first().subject, t.first, t.second)
                    else -> Seg(SegKind.Free, "Freistunde", t.first, t.second)
                }
            }?.sortedBy { it.from }.orEmpty()
            if (lessons.isEmpty()) return null
            val out = ArrayList<Seg>()
            for (l in lessons) {
                val prev = out.lastOrNull()
                if (prev != null) { if (l.from > prev.to) out += Seg(SegKind.Break, "Pause", prev.to, l.from); if (l.from < prev.to) { if (l.to <= prev.to) continue; out += l.copy(from = prev.to); continue } }
                out += l
            }
            return DayProgress(out)
        }
    }
}
