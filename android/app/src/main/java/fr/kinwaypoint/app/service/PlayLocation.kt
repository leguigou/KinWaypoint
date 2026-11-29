package fr.kinwaypoint.app.service

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.Geofence
import org.json.JSONArray
import org.json.JSONObject

/**
 * Services de localisation de Google (Play Services), plus économes que le GPS brut :
 * - position « fusionnée » (Wi-Fi, antennes, capteurs, GPS seulement si besoin) ;
 * - géorepérage : Android prévient quand on SORT d'un lieu connu, sans que l'appli
 *   ait à mesurer quoi que ce soit en attendant ;
 * - activité (à pied, en voiture, immobile), déjà calculée par le téléphone pour tous.
 * Sans Play Services (rare), le suivi reste sur l'ancien fonctionnement (GPS + réseau).
 */
object PlayLocation {
    private const val TAG = "KinWaypoint"

    fun available(context: Context): Boolean = runCatching {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
    }.getOrDefault(false)

    private fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** Le géorepérage en arrière-plan exige la position « Toujours autoriser ». */
    fun canUseGeofences(context: Context): Boolean =
        available(context) && granted(context, Manifest.permission.ACCESS_FINE_LOCATION) &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || granted(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION))

    /** La reconnaissance d'activité exige l'autorisation « Activité physique » (Android 10+). */
    fun canUseActivity(context: Context): Boolean =
        available(context) && (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || granted(context, Manifest.permission.ACTIVITY_RECOGNITION))

    /** Les services Google remplissent l'intention : elle doit rester modifiable (Android 12+). */
    private val mutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0

    fun exitIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 21, Intent(context, PlaceExitReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag,
    )

    fun activityIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 22, Intent(context, ActivityReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag,
    )

    /** Transitions suivies : début / fin de voiture, début de marche / course / vélo, début d'immobilité. */
    fun transitions(): List<ActivityTransition> {
        fun t(type: Int, transition: Int) = ActivityTransition.Builder().setActivityType(type).setActivityTransition(transition).build()
        return listOf(
            t(DetectedActivity.IN_VEHICLE, ActivityTransition.ACTIVITY_TRANSITION_ENTER),
            t(DetectedActivity.IN_VEHICLE, ActivityTransition.ACTIVITY_TRANSITION_EXIT),
            t(DetectedActivity.WALKING, ActivityTransition.ACTIVITY_TRANSITION_ENTER),
            t(DetectedActivity.RUNNING, ActivityTransition.ACTIVITY_TRANSITION_ENTER),
            t(DetectedActivity.ON_BICYCLE, ActivityTransition.ACTIVITY_TRANSITION_ENTER),
            t(DetectedActivity.STILL, ActivityTransition.ACTIVITY_TRANSITION_ENTER),
        )
    }

    // --- Lieux connus, gardés sur le téléphone pour le géorepérage ---------------------

    /** Lieu connu (maison, école…) : centre, rayon, nom du Wi-Fi éventuel. */
    data class KnownPlace(val id: Long, val name: String, val latitude: Double, val longitude: Double, val radius: Double, val ssid: String?)

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("known_places", Context.MODE_PRIVATE)

    fun savePlaces(context: Context, places: List<KnownPlace>) {
        val json = JSONArray().apply {
            places.forEach { p ->
                put(JSONObject().put("id", p.id).put("name", p.name).put("lat", p.latitude).put("lon", p.longitude).put("r", p.radius).put("ssid", p.ssid ?: ""))
            }
        }
        prefs(context).edit().putString("places", json.toString()).putLong("at", System.currentTimeMillis()).apply()
    }

    fun placesSavedAt(context: Context): Long = prefs(context).getLong("at", 0L)

    fun knownPlaces(context: Context): List<KnownPlace> = runCatching {
        val array = JSONArray(prefs(context).getString("places", "[]"))
        (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            KnownPlace(o.getLong("id"), o.optString("name"), o.getDouble("lat"), o.getDouble("lon"), o.getDouble("r"), o.optString("ssid").ifBlank { null })
        }
    }.getOrDefault(emptyList())

    /** Zone de sortie autour d'un lieu : un peu plus large que le lieu, pour ne pas sortir au moindre écart. */
    fun exitGeofence(place: KnownPlace): Geofence = Geofence.Builder()
        .setRequestId("kw-place-${place.id}")
        .setCircularRegion(place.latitude, place.longitude, (maxOf(place.radius, 100.0) + 50.0).toFloat())
        .setExpirationDuration(Geofence.NEVER_EXPIRE)
        .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_EXIT)
        .build()

    internal fun log(message: String) = Log.i(TAG, message)
}

/** Android signale la sortie du lieu connu : le suivi se réveille. */
class PlaceExitReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val event = runCatching { GeofencingEvent.fromIntent(intent) }.getOrNull() ?: return
        if (event.hasError()) return
        if (event.geofenceTransition == Geofence.GEOFENCE_TRANSITION_EXIT) {
            PlayLocation.log("sortie du lieu connu (géorepérage)")
            DiagLog.add(context, "Android signale la sortie du lieu")
            TrackingService.leftPlace(context)
        }
    }
}

/** Changement d'activité reconnu par le téléphone (à pied, en voiture, immobile). */
class ActivityReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!ActivityTransitionResult.hasResult(intent)) return
        val result = ActivityTransitionResult.extractResult(intent) ?: return
        // Seul le dernier changement compte (les plus anciens sont dépassés).
        val last = result.transitionEvents.lastOrNull() ?: return
        TrackingService.activityChanged(context, last.activityType, last.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER)
    }
}
