package fr.kinwaypoint.app

import fr.kinwaypoint.app.net.SlotMode
import fr.kinwaypoint.app.net.TrackingSchedule
import fr.kinwaypoint.app.net.TrackingSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrackingScheduleTest {

    private val everyDay = (1..7).toSet()
    private val night = TrackingSlot(everyDay, 22 * 60, 7 * 60, SlotMode.PAUSE)
    private val school = TrackingSlot((1..5).toSet(), 8 * 60 + 30, 16 * 60 + 30, SlotMode.ECO)

    @Test
    fun nightPassesMidnight() {
        // Dimanche 23 h, puis lundi 3 h (fin d'une plage commencée dimanche), puis lundi 7 h pile.
        assertEquals(SlotMode.PAUSE, TrackingSchedule.modeAt(listOf(night), 7, 23 * 60))
        assertEquals(SlotMode.PAUSE, TrackingSchedule.modeAt(listOf(night), 1, 3 * 60))
        assertNull(TrackingSchedule.modeAt(listOf(night), 1, 7 * 60))
        assertNull(TrackingSchedule.modeAt(listOf(night), 3, 21 * 60 + 59))
    }

    @Test
    fun overnightOnlyFromChosenDays() {
        // Vendredi et samedi soir seulement : dimanche 2 h oui (plage de samedi), lundi 2 h non.
        val weekend = TrackingSlot(setOf(5, 6), 23 * 60, 9 * 60, SlotMode.PAUSE)
        assertEquals(SlotMode.PAUSE, TrackingSchedule.modeAt(listOf(weekend), 7, 2 * 60))
        assertNull(TrackingSchedule.modeAt(listOf(weekend), 1, 2 * 60))
    }

    @Test
    fun schoolOnWeekdaysOnly() {
        assertEquals(SlotMode.ECO, TrackingSchedule.modeAt(listOf(school), 3, 10 * 60))
        assertNull(TrackingSchedule.modeAt(listOf(school), 6, 10 * 60))
        assertNull(TrackingSchedule.modeAt(listOf(school), 3, 16 * 60 + 30))
    }

    @Test
    fun pauseWinsOverEco() {
        val allDayEco = TrackingSlot(everyDay, 0, 0, SlotMode.ECO)
        assertEquals(SlotMode.PAUSE, TrackingSchedule.modeAt(listOf(allDayEco, night), 2, 23 * 60))
        assertEquals(SlotMode.ECO, TrackingSchedule.modeAt(listOf(allDayEco, night), 2, 12 * 60))
    }

    @Test
    fun lunchVigilanceBeatsSchoolEco() {
        // Midi en vigilance (lun-ven 12 h - 14 h) perce l'École en économie ; la pause reste prioritaire.
        val lunch = TrackingSlot((1..5).toSet(), 12 * 60, 14 * 60, SlotMode.ACTIVE)
        assertEquals(SlotMode.ACTIVE, TrackingSchedule.modeAt(listOf(school, lunch), 2, 12 * 60 + 30))
        assertEquals(SlotMode.ECO, TrackingSchedule.modeAt(listOf(school, lunch), 2, 14 * 60 + 30))
        assertEquals(SlotMode.PAUSE, TrackingSchedule.modeAt(listOf(lunch, TrackingSlot((1..7).toSet(), 0, 0, SlotMode.PAUSE)), 2, 13 * 60))
    }

    @Test
    fun nextChange() {
        // Lundi 6 h 50 en pause : reprise dans 10 min ; mardi 21 h : pause dans 60 min.
        assertEquals(10, TrackingSchedule.minutesUntilChange(listOf(night), 1, 6 * 60 + 50))
        assertEquals(60, TrackingSchedule.minutesUntilChange(listOf(night), 2, 21 * 60))
        assertNull(TrackingSchedule.minutesUntilChange(emptyList(), 2, 21 * 60))
    }

    @Test
    fun jsonRoundTrip() {
        val slots = listOf(night, school)
        assertEquals(slots, TrackingSchedule.parse(TrackingSchedule.toJson(slots)))
        // Entrées invalides ignorées, jamais d'erreur.
        assertEquals(emptyList<TrackingSlot>(), TrackingSchedule.parse("pas du json"))
        assertEquals(emptyList<TrackingSlot>(), TrackingSchedule.parse("""[{"mode":"x","days":[1],"from":0,"to":60}]"""))
    }
}
