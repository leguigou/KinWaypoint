package fr.kinwaypoint.app.service

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * « Un parent a vu ton alerte » : quand un parent ouvre ou acquitte un SOS, son appli
 * pose l'attribut kwSosAck ({"at": ms, "by": "prénom"}) sur l'appareil de l'enfant ;
 * le téléphone de l'enfant le lit (RemoteActions) et le montre sous le bouton SOS.
 * Sans accusé 5 puis 10 min après le SOS, le téléphone relance l'alerte (SMS + SOS).
 */
object SosAck {
    private const val PREFS = "sos_ack"

    data class Ack(val at: Long, val by: String)

    private val ack = MutableStateFlow<Ack?>(null)
    private val sosAt = MutableStateFlow(0L)
    @Volatile private var loaded = false

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun load(context: Context) {
        if (loaded) return
        loaded = true
        val p = prefs(context)
        sosAt.value = p.getLong("sosAt", 0L)
        ack.value = p.getLong("ackAt", 0L).takeIf { it > 0 }?.let { Ack(it, p.getString("ackBy", "").orEmpty()) }
    }

    /** SOS déclenché maintenant : un accusé plus ancien ne compte plus. */
    fun markSos(context: Context, at: Long = System.currentTimeMillis()) {
        load(context)
        prefs(context).edit().putLong("sosAt", at).apply()
        sosAt.value = at
    }

    /** Attribut kwSosAck lu sur le serveur (JSON), gardé s'il est plus récent. */
    fun receive(context: Context, json: String) {
        load(context)
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return
        val at = o.optLong("at", 0L)
        if (at <= (ack.value?.at ?: 0L)) return
        val by = o.optString("by").ifBlank { "Un parent" }
        prefs(context).edit().putLong("ackAt", at).putString("ackBy", by).apply()
        ack.value = Ack(at, by)
        DiagLog.add(context, "SOS vu par $by")
    }

    /** Accusé reçu pour le dernier SOS (null sinon). */
    fun forLastSos(context: Context): Ack? {
        load(context)
        val a = ack.value ?: return null
        return a.takeIf { sosAt.value > 0 && it.at >= sosAt.value }
    }

    fun ackFlow(context: Context): StateFlow<Ack?> { load(context); return ack.asStateFlow() }
    fun sosFlow(context: Context): StateFlow<Long> { load(context); return sosAt.asStateFlow() }
}
