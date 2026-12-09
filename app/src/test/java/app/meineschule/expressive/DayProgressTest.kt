package app.meineschule.expressive

import app.meineschule.expressive.data.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class DayProgressTest {
    private fun e(s: String, c: Boolean = false) = LessonEntry(s, c, false, emptyList(), null)
    private val times = listOf("08:00" to "08:45", "08:45" to "09:30", "09:50" to "10:35", "10:35" to "11:20").map { TimeRange(it.first, it.second) }
    private val day = ScheduleDay(LocalDate.of(2026, 12, 8), listOf(Slot(0, listOf(e("Ma"))), Slot(1, listOf(e("De"))), Slot(2, emptyList()), Slot(3, listOf(e("En", true)))))
    private val dp = DayProgress.build(day, times)!!

    @Test fun segments() {
        // Ma, De, Pause (09:30–09:50), Freistunde, Entfall
        assertEquals(listOf(SegKind.Lesson, SegKind.Lesson, SegKind.Break, SegKind.Free, SegKind.Cancelled), dp.segs.map { it.kind })
        assertEquals(8 * 60, dp.start); assertEquals(11 * 60 + 20, dp.end)
    }
    @Test fun states() {
        assertTrue(dp.at(7 * 60.0 + 30) is DayState.Before)
        val r = dp.at(8 * 60.0 + 15) as DayState.Running; assertEquals("Ma", r.seg.label); assertEquals(30, r.left)
        val b = dp.at(9 * 60.0 + 40) as DayState.Running; assertEquals(SegKind.Break, b.seg.kind); assertEquals("Freistunde", b.next?.label)
        assertTrue(dp.at(12 * 60.0) is DayState.Finished)
    }
    @Test fun roundTrip() { assertEquals(dp.segs, DayProgress.parse(dp.serialize())!!.segs) }
    @Test fun noTimesNoPlan() { assertNull(DayProgress.build(day, emptyList())) }
    @Test fun roomAndSubstitution() {
        val ent = LessonEntry("Ma", false, true, listOf("Lehrer" to "Müller", "Raum" to "204"), "Vertretung", listOf(Triple("Lehrer", "Schmidt", "Müller")))
        val d = DayProgress.build(ScheduleDay(java.time.LocalDate.of(2026, 12, 8), listOf(Slot(0, listOf(ent)))), times)!!
        val s0 = d.segs.first(); assertEquals("204", s0.room); assertEquals("Müller", s0.teacher); assertEquals("Vertretung: Müller (statt Schmidt)", s0.note)
        assertEquals(s0, DayProgress.parse(d.serialize())!!.segs.first())
    }
}
