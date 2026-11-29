package fr.kinwaypoint.app.net

import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Envoi des positions sur l'endpoint d'ingestion Traccar (protocole OsmAnd).
 * POST de formulaire : Traccar accepte aussi bien les paramètres en query que
 * dans le corps, et le POST évite de mettre la charge utile dans les logs proxy.
 */
class TrackerClient {

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /**
     * Envoie une position. Renvoie le corps de la réponse : Traccar y place les
     * commandes en attente pour cet appareil (ex. « ring » pour faire sonner).
     *
     * @param notificationToken jeton Firebase du téléphone, à transmettre une fois :
     *   Traccar l'enregistre sur l'appareil pour pouvoir le réveiller à distance.
     */
    fun send(
        serverUrl: String,
        deviceId: String,
        fix: LocationFix,
        notificationToken: String? = null,
        /** Dernier déverrouillage du téléphone (ms), lu au moment de l'envoi : toujours la valeur la plus récente. */
        lastUnlockAt: Long? = null,
        /**
         * État du téléphone lu au moment de l'envoi : version de l'appli et réglages
         * manquants (« bg », « bat », « notif », « loc »), pour que les parents voient à
         * distance un téléphone mal réglé. Rien de personnel.
         */
        health: PhoneHealth? = null,
    ): Result<String> = runCatching {
        val body = FormBody.Builder()
            .add("id", deviceId)
            .add("timestamp", (fix.time / 1000L).toString())
            .add("lat", String.format(Locale.US, "%.6f", fix.latitude))
            .add("lon", String.format(Locale.US, "%.6f", fix.longitude))
            .add("accuracy", String.format(Locale.US, "%.1f", fix.accuracy))
            .add("altitude", String.format(Locale.US, "%.1f", fix.altitude))
            // OsmAnd / Traccar attendent la vitesse en nœuds (Android la donne en m/s).
            .add("speed", String.format(Locale.US, "%.2f", fix.speed * 1.943844))
            .add("bearing", String.format(Locale.US, "%.1f", fix.bearing))
            .add("batt", fix.battery.toString())
            .add("charge", fix.charging.toString())
            .apply {
                // Traccar et les modèles de notification attendent « sos » en minuscules
                // (Position.ALARM_SOS) ; « SOS » ne correspondait à aucune règle.
                fix.alarm?.let { add("alarm", if (it.equals("sos", ignoreCase = true)) "sos" else it) }
                fix.fixAgeSeconds?.let { add("fixAge", it.toString()) }
                fix.ringer?.let { add("ringer", it) }
                // « ssid » et non « wifi » : « wifi » est réservé par le protocole OsmAnd
                // (liste de bornes) et un nom de réseau y fait échouer la position.
                fix.wifi?.let { add("ssid", it) }
                notificationToken?.let { add("notificationToken", it) }
                fix.steps?.let { add("steps", it.toString()) }
                fix.activity?.let { add("activity", it) }
                fix.kmh?.let { add("kmh", String.format(Locale.US, "%.1f", it)) }
                // Wi-Fi activé ou coupé (« wifiOn » : pas un nom réservé du protocole OsmAnd).
                fix.wifiOn?.let { add("wifiOn", it.toString()) }
                // Dernier déverrouillage (secondes ; « unlock » n'est pas réservé par le protocole OsmAnd).
                lastUnlockAt?.takeIf { it > 0 }?.let { add("unlock", (it / 1000L).toString()) }
                // Économie d'énergie active (« eco » : pas un nom réservé du protocole OsmAnd).
                if (fix.eco) add("eco", "true")
                // « appv » / « health » : pas des noms réservés du protocole OsmAnd.
                health?.let {
                    add("appv", it.versionName)
                    add("appc", it.versionCode.toString())
                    add("health", it.problems.joinToString("+").ifBlank { "ok" })
                }
            }
            .build()

        val request = Request.Builder()
            .url(serverUrl)
            .post(body)
            .build()

        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                // 4xx (hors délai dépassé / trop de requêtes) : le serveur a lu la position
                // et la refuse. Tout le reste (5xx, proxy, coupure) est passager.
                val code = response.code
                if (code in 400..499 && code != 408 && code != 429) throw RejectedException(code)
                error("HTTP $code")
            }
            response.body?.string().orEmpty().trim()
        }
    }
}

/** Position refusée par le serveur lui-même (erreur 4xx), pas une panne passagère. */
class RejectedException(val code: Int) : Exception("HTTP $code")

/** Version de l'appli et réglages manquants du téléphone, envoyés avec chaque position. */
data class PhoneHealth(val versionName: String, val versionCode: Int, val problems: List<String>)
