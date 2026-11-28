package fr.kinwaypoint.app.service

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Mise en sommeil d'un téléphone dont le membre est désactivé par un parent
 * (attribut kwHidden de son appareil, lu par RemoteActions).
 *
 * En sommeil, le service de suivi ne tourne plus : ni position, ni pas, ni
 * alertes. Seul le chien de garde (toutes les 15 min environ, selon Android) et
 * un réveil Firebase viennent relire kwHidden pour savoir s'il a été réactivé.
 *
 * Exception : le bouton SOS marche toujours. Un SOS réveille le téléphone, qui
 * ignore ensuite kwHidden pendant SOS_GRACE_MS pour que le suivi après l'alerte
 * (positions fraîches, SMS de suivi) aille au bout.
 *
 * Stocké dans des SharedPreferences (lecture synchrone au démarrage du service,
 * qui doit décider en quelques millisecondes s'il reste au premier plan).
 */
object Sleep {
    private const val PREFS = "sleep"
    private const val KEY_ASLEEP = "asleep"
    private const val KEY_SOS_AT = "sosAt"
    private const val SOS_GRACE_MS = 2 * 3600 * 1000L

    private val state = MutableStateFlow<Boolean?>(null)

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isAsleep(context: Context): Boolean =
        state.value ?: prefs(context).getBoolean(KEY_ASLEEP, false).also { state.value = it }

    /** Pour l'interface (bandeau « en sommeil » sur l'accueil de l'enfant). */
    fun flow(context: Context): StateFlow<Boolean?> {
        isAsleep(context)
        return state.asStateFlow()
    }

    /** Nouvelle liaison ou changement de mode : le téléphone repart éveillé. */
    fun reset(context: Context) {
        prefs(context).edit().clear().apply()
        state.value = false
    }

    fun set(context: Context, asleep: Boolean) {
        prefs(context).edit().putBoolean(KEY_ASLEEP, asleep).apply()
        state.value = asleep
    }

    /** SOS pressé : réveil immédiat, kwHidden ignoré pendant 2 h. */
    fun wakeForSos(context: Context) {
        prefs(context).edit().putBoolean(KEY_ASLEEP, false).putLong(KEY_SOS_AT, System.currentTimeMillis()).apply()
        state.value = false
    }

    fun sosRecently(context: Context): Boolean =
        System.currentTimeMillis() - prefs(context).getLong(KEY_SOS_AT, 0L) in 0..SOS_GRACE_MS
}
