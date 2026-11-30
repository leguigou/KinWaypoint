package fr.kinwaypoint.app.net

import org.json.JSONArray
import org.json.JSONObject

/**
 * Plages horaires de suivi, réglées par un parent pour chaque membre (attribut
 * kwSchedule de l'appareil), comme des réveils : jours + heure de début + heure de fin.
 *
 * - PAUSE (ex. la nuit) : GPS coupé, aucun envoi automatique ; seulement un signe de
 *   vie léger (dernière position connue, sans mesure) pour que le serveur n'annonce
 *   pas « pas de nouvelles ». SOS, « bien là » et actualisation demandée par un
 *   parent marchent toujours.
 * - ECO (ex. heures d'école) : économie d'énergie forcée (réseau seul, envois espacés).
 * - ACTIVE « Vigilance » (ex. pause de midi, sortie d'école) : suivi renforcé, pas de
 *   veille dans un lieu, une position par minute à pied, 5 min au plus à l'arrêt.
 *
 * En dehors des plages : suivi normal. Chevauchement : pause > vigilance > économie
 * (une plage Midi en vigilance perce la plage École en économie).
 */
enum class SlotMode(val key: String) {
    PAUSE("pause"),
    ECO("eco"),
    ACTIVE("active"),
    ;

    companion object {
        fun of(key: String?): SlotMode? = entries.firstOrNull { it.key == key }
    }
}

/** Une plage : jours (1 = lundi … 7 = dimanche), début et fin en minutes depuis minuit. */
data class TrackingSlot(val days: Set<Int>, val fromMinutes: Int, val toMinutes: Int, val mode: SlotMode) {
    /** Fin ≤ début : la plage passe minuit (commence les jours choisis, finit le lendemain). */
    val overnight: Boolean get() = toMinutes <= fromMinutes

    fun activeAt(day: Int, minute: Int): Boolean {
        if (days.isEmpty()) return false
        if (fromMinutes == toMinutes) return day in days // toute la journée
        if (!overnight) return day in days && minute >= fromMinutes && minute < toMinutes
        val previous = if (day == 1) 7 else day - 1
        return (day in days && minute >= fromMinutes) || (previous in days && minute < toMinutes)
    }
}

object TrackingSchedule {

    fun parse(json: String?): List<TrackingSlot> = runCatching {
        if (json.isNullOrBlank()) return emptyList()
        val array = JSONArray(json)
        (0 until array.length()).mapNotNull { i ->
            val o = array.getJSONObject(i)
            val mode = SlotMode.of(o.optString("mode")) ?: return@mapNotNull null
            val days = o.optJSONArray("days")?.let { d -> (0 until d.length()).map { d.getInt(it) }.filter { it in 1..7 }.toSet() }.orEmpty()
            val from = o.optInt("from", -1)
            val to = o.optInt("to", -1)
            if (from !in 0 until 1440 || to !in 0 until 1440 || days.isEmpty()) return@mapNotNull null
            TrackingSlot(days, from, to, mode)
        }
    }.getOrDefault(emptyList())

    fun toJson(slots: List<TrackingSlot>): String = JSONArray().apply {
        slots.forEach { s ->
            put(
                JSONObject()
                    .put("mode", s.mode.key)
                    .put("days", JSONArray(s.days.sorted()))
                    .put("from", s.fromMinutes)
                    .put("to", s.toMinutes),
            )
        }
    }.toString()

    /** Mode en cours (null = suivi normal). Pause > vigilance > économie. */
    fun modeAt(slots: List<TrackingSlot>, day: Int, minute: Int): SlotMode? {
        val active = slots.filter { it.activeAt(day, minute) }.map { it.mode }
        return when {
            SlotMode.PAUSE in active -> SlotMode.PAUSE
            SlotMode.ACTIVE in active -> SlotMode.ACTIVE
            SlotMode.ECO in active -> SlotMode.ECO
            else -> null
        }
    }

    /**
     * Minutes avant le prochain changement de mode (max. 7 jours), ou null si le mode ne
     * change jamais. Sert au réveil programmé du téléphone et à « reprend à 07:00 ».
     */
    fun minutesUntilChange(slots: List<TrackingSlot>, day: Int, minute: Int): Int? {
        if (slots.isEmpty()) return null
        val now = modeAt(slots, day, minute)
        var d = day
        var m = minute
        for (step in 1..7 * 1440) {
            m++
            if (m == 1440) { m = 0; d = if (d == 7) 1 else d + 1 }
            if (modeAt(slots, d, m) != now) return step
        }
        return null
    }
}
