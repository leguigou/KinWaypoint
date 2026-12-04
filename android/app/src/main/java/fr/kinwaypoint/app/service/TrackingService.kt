package fr.kinwaypoint.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import fr.kinwaypoint.app.MainActivity
import fr.kinwaypoint.app.R
import fr.kinwaypoint.app.data.FixQueue
import fr.kinwaypoint.app.data.SettingsRepository
import fr.kinwaypoint.app.data.TrackingConfig
import fr.kinwaypoint.app.net.LocationFix
import fr.kinwaypoint.app.net.TrackerClient
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first

/**
 * Service de premier plan qui lit la position et la pousse sur le serveur.
 * Le type `location` est obligatoire depuis Android 10 : sans lui, le système
 * coupe le service dès que l'écran s'éteint.
 *
 * Principes :
 * - GPS et réseau sont écoutés tous les deux, mais **une seule** position part
 *   par intervalle : la meilleure des deux (plus de doublons ni de « sauts »).
 * - Toute position passe par une file persistante : sans réseau, rien n'est
 *   perdu, l'historique repart au retour de la connexion.
 * - Le SOS part immédiatement avec la dernière position connue, puis la
 *   prochaine mesure fraîche est envoyée sans attendre l'intervalle.
 * - Fréquence adaptative : « à l'arrêt » → GPS coupé, une position toutes les
 *   10 min via Wi-Fi / réseau mobile. On s'y met dès que le podomètre ne compte
 *   plus de pas ET que le téléphone ne bouge plus (accéléromètre) depuis 3 min,
 *   même si le GPS « tremble » ; sinon après 5 min au même endroit selon le GPS.
 *   On en sort aux premiers pas, au capteur « mouvement significatif » ou sur un
 *   déplacement vu par le réseau : le GPS repart aussitôt. Sans Play Services.
 */
class TrackingService : Service(), LocationListener {

    companion object {
        const val ACTION_START = "fr.kinwaypoint.app.action.START"
        const val ACTION_SOS = "fr.kinwaypoint.app.action.SOS"
        /** Les cadences ont changé (réglées par un parent) : on les recharge. */
        const val ACTION_RELOAD = "fr.kinwaypoint.app.action.RELOAD"
        /** Un parent demande une position tout de suite (réveil Firebase). */
        const val ACTION_PING = "fr.kinwaypoint.app.action.PING"
        /** L'enfant signale « je suis bien arrivé·e ». */
        const val ACTION_CHECKIN = "fr.kinwaypoint.app.action.CHECKIN"
        /** Notification balayée par l'utilisateur : on la réaffiche (le suivi continue). */
        const val ACTION_LEFT_PLACE = "fr.kinwaypoint.app.action.LEFT_PLACE"
        const val ACTION_ACTIVITY = "fr.kinwaypoint.app.action.ACTIVITY"
        private const val EXTRA_ACTIVITY = "activity"
        private const val EXTRA_ENTER = "enter"
        /** En veille dans un lieu connu : un contrôle léger (réseau) toutes les 30 min. */
        private const val PARK_CHECK_MS = 30 * 60 * 1000L
        /** Localisation du téléphone éteinte : un signe de vie toutes les 15 min (batterie, pas, état). */
        private const val LOCATION_OFF_BEAT_MS = 15 * 60 * 1000L
        /** Notification balayée par l'utilisateur : on la laisse disparaître (plus de réaffichage). */
        const val ACTION_RESHOW = "fr.kinwaypoint.app.action.RESHOW"
        // Nouveau canal « discret » : l'importance d'un canal existant ne peut plus être
        // changée par l'appli, d'où un nouvel identifiant (l'ancien est supprimé).
        private const val CHANNEL_ID = "tracking_quiet"
        private const val OLD_CHANNEL_ID = "tracking"
        private const val NOTIFICATION_ID = 42
        private const val TAG = "KinWaypoint"
        private const val TWO_MINUTES = 2 * 60 * 1000L
        private const val MAX_RETRY_DELAY_MS = 5 * 60 * 1000L

        /** Durée sans déplacement (selon le GPS) avant de passer en mode « à l'arrêt ». */
        private const val STILL_AFTER_MS = 5 * 60 * 1000L
        /** Aucun pas et téléphone immobile depuis ce temps → « à l'arrêt », sans attendre le GPS. */
        private const val CALM_STILL_MS = 3 * 60 * 1000L
        /** Pas comptés depuis la mise « à l'arrêt » qui suffisent à en sortir. */
        /** Pas nécessaires pour quitter « à l'arrêt » : quelques pas dans la maison ne suffisent pas. */
        private const val STEPS_TO_WAKE = 40
        /** Écart d'accélération (m/s²) sur quelques secondes au-delà duquel le téléphone bouge. */
        private const val SHAKE_THRESHOLD = 0.6f
        /** Cadence d'envoi à l'arrêt (sert aussi de signe de vie pour les parents). */
        private const val STILL_INTERVAL_MS = 10 * 60 * 1000L
        /** Suivi rapproché après un mouvement détecté : une position toutes les 15 s… */
        private const val BOOST_INTERVAL_MS = 15_000L
        /** Mesures rapprochées après un départ, le temps de savoir si c'est à pied ou en voiture. */
        private const val PROBE_MS = 2 * 60 * 1000L
        /** Pause programmée : un signe de vie au plus toutes les 45 min (sans mesure). */
        private const val HEARTBEAT_MS = 45 * 60 * 1000L
        /** Envois groupés : au plus un réveil de la puce réseau par minute (hors alerte). */
        private const val BATCH_MS = 60 * 1000L
        /** Sans vitesse de voiture depuis 3 min (feu, bouchon, parking) : plus « en voiture ». */
        private const val VEHICLE_GRACE_MS = 3 * 60 * 1000L
        /** Au-delà de cette marge d'erreur (m), une position est « grossière » (antennes, Wi-Fi lointain). */
        private const val COARSE_ACCURACY_M = 100f
        /** Une position précise sert de référence pendant 6 h au plus. */
        private const val RELIABLE_MAX_AGE_MS = 6 * 3600 * 1000L
        /** … pendant 5 min après la dernière preuve de mouvement (pas ou vitesse). */
        private const val BOOST_DURATION_MS = 5 * 60 * 1000L

        /** Rayon dans lequel on considère l'appareil immobile (m), selon la précision. */
        internal fun stillRadius(accuracy: Float) = 75f + accuracy.coerceIn(0f, 150f)

        /** Distance à partir de laquelle on sort du mode « à l'arrêt » (m). */
        internal fun moveRadius(accuracy: Float) = 200f + accuracy.coerceIn(0f, 300f)

        fun start(context: Context) {
            // En sommeil (membre désactivé) : rien ne démarre, sauf un SOS (voir sos()).
            if (Sleep.isAsleep(context)) return
            val intent = Intent(context, TrackingService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun sos(context: Context) {
            val intent = Intent(context, TrackingService::class.java).setAction(ACTION_SOS)
            ContextCompat.startForegroundService(context, intent)
        }

        /**
         * Réveil à distance : envoie une position immédiatement. La réponse du
         * serveur contient les commandes en attente (ex. « ring »).
         */
        fun ping(context: Context) = deliver(context, ACTION_PING)

        fun reload(context: Context) = deliver(context, ACTION_RELOAD)

        fun checkIn(context: Context) = deliver(context, ACTION_CHECKIN)

        /** Android signale la sortie du lieu connu où le téléphone était en veille. */
        fun leftPlace(context: Context) = deliver(context, ACTION_LEFT_PLACE)

        /** Activité reconnue par le téléphone (DetectedActivity), début ou fin. */
        fun activityChanged(context: Context, type: Int, enter: Boolean) =
            deliver(context, ACTION_ACTIVITY) { putExtra(EXTRA_ACTIVITY, type).putExtra(EXTRA_ENTER, enter) }

        private fun deliver(context: Context, action: String, extras: Intent.() -> Unit = {}) {
            if (Sleep.isAsleep(context)) return
            val intent = Intent(context, TrackingService::class.java).setAction(action).apply(extras)
            // Service déjà au premier plan : simple startService (autorisé depuis l'arrière-plan).
            runCatching {
                if (TrackingStatus.state.value.running) context.startService(intent)
                else ContextCompat.startForegroundService(context, intent)
            }.onFailure { Log.w(TAG, "réveil du suivi impossible", it) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, TrackingService::class.java))
        }

        /**
         * Choix entre deux mesures (algorithme recommandé par la doc Android) :
         * une mesure nettement plus récente gagne, sinon la plus précise.
         */
        internal fun isBetter(candidate: Location, current: Location?): Boolean {
            if (current == null) return true
            val timeDelta = candidate.time - current.time
            if (timeDelta > TWO_MINUTES) return true
            if (timeDelta < -TWO_MINUTES) return false
            val isNewer = timeDelta > 0

            val accuracyDelta = candidate.accuracy - current.accuracy
            val moreAccurate = accuracyDelta < 0
            val lessAccurate = accuracyDelta > 0
            val muchLessAccurate = accuracyDelta > 200
            val sameProvider = candidate.provider == current.provider

            return when {
                moreAccurate -> true
                isNewer && !lessAccurate -> true
                isNewer && !muchLessAccurate && sameProvider -> true
                else -> false
            }
        }
    }

    // Une erreur imprévue dans un envoi est journalisée, elle ne doit jamais tuer le suivi.
    private val errors = CoroutineExceptionHandler { _, e -> Log.e(TAG, "erreur dans le suivi", e) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + errors)
    private val client = TrackerClient()
    private lateinit var queue: FixQueue
    private lateinit var locationManager: LocationManager
    private var connectivity: ConnectivityManager? = null

    @Volatile private var config: TrackingConfig? = null
    @Volatile private var intervalMs: Long = 60_000L
    /** Cadences en mouvement et à l'arrêt (réglables par les parents). */
    @Volatile private var movingMs: Long = BOOST_INTERVAL_MS
    @Volatile private var stillMs: Long = STILL_INTERVAL_MS
    @Volatile private var started = false

    // Sélection des positions (thread principal uniquement).
    private var best: Location? = null
    private var lastQueuedElapsed = 0L
    private var lastQueuedFixTime = 0L
    private var sendNextImmediately = false
    @Volatile private var sosWaitingForFix = false
    /** « Bien là » demandé sans aucune position connue : il part avec la première mesure. */
    @Volatile private var checkInWaitingForFix = false
    /** SOS envoyé sans position fraîche : heure après laquelle une mesure déclenche le 2e SMS (0 = aucun). */
    @Volatile private var smsFollowUpAfter = 0L

    // Fréquence adaptative (thread principal uniquement).
    private var still = false
    /** À l'arrêt, on renvoie cette position (la dernière avant l'arrêt) au lieu du bruit GPS. */
    private var snapTo: Location? = null
    /** Point précédent, pour détecter un déplacement entre deux mesures espacées. */
    private var lastSpeedFix: Location? = null
    private var lastQueuedLocation: Location? = null
    /** Dernière position précise (≤ COARSE_ACCURACY_M) : référence contre les fausses sorties de zone. */
    private var lastReliable: Location? = null
    private var anchor: Location? = null
    private var anchorSinceElapsed = 0L
    private var sensorManager: SensorManager? = null
    private var motionSensor: Sensor? = null
    private val motionListener = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) {
            // En veille dans un lieu : bouger dans la maison ne relance rien (c'est la sortie qui compte).
            if (parkedAt != null) {
                motionSensor?.let { sensor -> runCatching { sensorManager?.requestTriggerSensor(this, sensor) } }
                return
            }
            note("mouvement détecté par le capteur")
            if (still) enterMoving()
        }
    }

    // Indices d'immobilité : derniers pas et dernier mouvement du téléphone.
    private var accelerometer: Sensor? = null
    private var accelWatching = false
    private var accelSinceElapsed = 0L
    private var lastShakeElapsed = 0L
    private var lastStepElapsed = 0L
    private var lastStepTotal = -1L
    private var stepsAtStill = -1L
    private var bucketStart = 0L
    private var bucketMin = Float.MAX_VALUE
    private var bucketMax = -Float.MAX_VALUE
    private val accelListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val (x, y, z) = Triple(event.values[0], event.values[1], event.values[2])
            val magnitude = kotlin.math.sqrt(x * x + y * y + z * z)
            val now = SystemClock.elapsedRealtime()
            bucketMin = minOf(bucketMin, magnitude)
            bucketMax = maxOf(bucketMax, magnitude)
            // Par tranches de 5 s : posé sur une table, l'écart reste sous 0,1 m/s².
            if (now - bucketStart >= 5_000) {
                if (bucketMax - bucketMin > SHAKE_THRESHOLD) lastShakeElapsed = now
                bucketStart = now
                bucketMin = Float.MAX_VALUE
                bucketMax = -Float.MAX_VALUE
            }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    /** Accéléromètre écouté seulement hors mode « à l'arrêt » (là, le capteur de mouvement suffit). */
    private fun watchPhoneMotion(on: Boolean) {
        // Activité reconnue par Android (marche, voiture, immobile) : l'accéléromètre est inutile.
        if (on && activityActive) return
        val sensor = accelerometer ?: return
        if (on == accelWatching) return
        accelWatching = on
        if (on) {
            accelSinceElapsed = SystemClock.elapsedRealtime()
            lastShakeElapsed = 0L
            bucketStart = accelSinceElapsed
            // Mesures groupées par lots de 10 s : le processeur n'est pas réveillé à chaque mesure.
            runCatching { sensorManager?.registerListener(accelListener, sensor, SensorManager.SENSOR_DELAY_NORMAL, 10_000_000) }
        } else {
            runCatching { sensorManager?.unregisterListener(accelListener) }
        }
    }

    // Podomètre et analyse du mouvement.
    private lateinit var stepCounter: fr.kinwaypoint.app.motion.StepCounter
    private val analyzer = fr.kinwaypoint.app.motion.MotionAnalyzer()
    private var boostUntilElapsed = 0L
    private var boosting = false

    /** En voiture (vitesse > 15 km/h), avec 3 min de tolérance (feux, bouchons). */
    private var inVehicle = false
    private var lastVehicleElapsed = 0L
    /** Juste après un mouvement : 2 min de mesures rapprochées pour savoir si c'est à pied ou en voiture. */
    private var probeUntilElapsed = 0L
    /** Téléphone branché : la batterie n'est plus un souci, le suivi peut être bien plus serré. */
    @Volatile private var pluggedIn = false

    /**
     * Intervalle effectif selon la situation (réglages des parents = bornes) :
     * - à l'arrêt : cadence « à l'arrêt » (moitié si branché, 2 min au moins) ;
     * - en voiture : cadence « en déplacement », 1 min au plus ; 10 s si branché ;
     * - tout juste en mouvement : mesures rapprochées 2 min pour reconnaître la voiture ;
     * - à pied : cadence normale, 5 min au plus ; 1 min si branché ;
     * - sinon : cadence normale (2 min au plus si branché).
     */
    // --- Économie d'énergie ---------------------------------------------------------
    /** Connecté au Wi-Fi d'une box (non facturé au volume) : téléphone à ~50 m de la box, en lieu sûr. */
    @Volatile private var onBoxWifi = false
    /** Dernier niveau de batterie lu (%), comparé au seuil choisi par les parents. */
    @Volatile private var lastBatteryLevel = 100
    private val mainHandler = android.os.Handler(Looper.getMainLooper())
    /** Économie « box » : sur le Wi-Fi d'une box, et pas en voiture (Wi-Fi de bord). */
    private val ecoWifi: Boolean get() = (onBoxWifi || boxWifiNow()) && !inVehicle

    /**
     * Relecture directe du réseau actuel (en plus de l'écoute du réseau) : si un
     * changement de réseau a été manqué, l'économie se met quand même en place.
     */
    private fun boxWifiNow(): Boolean = runCatching {
        val manager = getSystemService(ConnectivityManager::class.java)
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return@runCatching false
        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) &&
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }.getOrDefault(false)
    /** Économie « batterie » : sous le seuil réglé par les parents (0 = jamais). */
    private val ecoBattery: Boolean get() = (config?.saverBelow ?: 0).let { t -> t > 0 && lastBatteryLevel in 1..t }
    /** Économie « plage horaire » (ex. heures d'école), réglée par un parent. */
    private val ecoSchedule: Boolean get() = scheduleMode() == fr.kinwaypoint.app.net.SlotMode.ECO
    /** Économie d'énergie : jamais quand le téléphone est branché. */
    private val eco: Boolean get() = !pluggedIn && (ecoWifi || ecoBattery || ecoSchedule)

    // --- Localisation de Google : position fusionnée, veille dans un lieu, activité ------

    /** Client de position « fusionnée » (null sans Play Services : ancien fonctionnement). */
    private val fused by lazy {
        if (PlayLocation.available(this)) com.google.android.gms.location.LocationServices.getFusedLocationProviderClient(this) else null
    }
    /** Repasse définitivement au GPS brut si la position fusionnée échoue sur ce téléphone. */
    @Volatile private var useFused = true
    private val fusedPrecise = com.google.android.gms.location.LocationListener { onLocationChanged(it) }
    private val fusedLight = com.google.android.gms.location.LocationListener { onLocationChanged(it) }

    /**
     * Demandes de position fusionnée, calquées sur l'ancien choix GPS / réseau :
     * précise à la cadence du moment en déplacement (plus une légère chaque minute pour
     * repérer un départ en voiture), légère (Wi-Fi / antennes) à l'arrêt et en économie.
     */
    @SuppressLint("MissingPermission")
    private fun registerFused(): Boolean {
        val client = fused ?: return false
        val interval = currentIntervalMs
        val balanced = com.google.android.gms.location.Priority.PRIORITY_BALANCED_POWER_ACCURACY
        val high = com.google.android.gms.location.Priority.PRIORITY_HIGH_ACCURACY
        fun request(priority: Int, every: Long) = com.google.android.gms.location.LocationRequest.Builder(priority, every).build()
        val requests = when {
            eco && !inVehicle -> listOf(fusedLight to request(balanced, interval))
            still -> listOf(fusedLight to request(balanced, interval))
            else -> buildList {
                add(fusedPrecise to request(high, interval))
                if (!eco && interval > 60_000L) add(fusedLight to request(balanced, 60_000L))
            }
        }
        return try {
            requests.forEach { (listener, r) ->
                client.requestLocationUpdates(r, listener, Looper.getMainLooper()).addOnFailureListener { e ->
                    Log.w(TAG, "position fusionnée indisponible : retour au GPS", e)
                    useFused = false
                    mainHandler.post { registerLocation() }
                }
            }
            true
        } catch (e: SecurityException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "position fusionnée impossible : retour au GPS", e)
            useFused = false
            false
        }
    }

    /** Lieu connu où le téléphone est en veille (Android surveille la sortie), ou null. */
    @Volatile private var parkedAt: PlayLocation.KnownPlace? = null
    private var lastParkCheckElapsed = 0L

    private fun distanceTo(location: Location, place: PlayLocation.KnownPlace): Float {
        val result = FloatArray(1)
        Location.distanceBetween(location.latitude, location.longitude, place.latitude, place.longitude, result)
        return result[0]
    }

    /**
     * Immobile dans un lieu connu (Wi-Fi du lieu, ou position bien à l'intérieur) : plus
     * aucune mesure, Android prévient à la sortie. Un contrôle léger toutes les 30 min
     * vérifie quand même qu'on y est toujours (et fait un signe de vie).
     */
    @SuppressLint("MissingPermission")
    private fun maybePark() {
        // Plage « Vigilance » : pas de veille dans le lieu (une sortie doit se voir tout de suite).
        if (parkedAt != null || paused || watchful || !still || !PlayLocation.canUseGeofences(this)) return
        val here = best ?: lastQueuedLocation ?: return
        val ssid = readWifiName()
        val place = PlayLocation.knownPlaces(this).firstOrNull { p ->
            (p.ssid != null && ssid != null && p.ssid.equals(ssid, ignoreCase = true)) ||
                (here.accuracy <= maxOf(100.0, p.radius) && distanceTo(here, p) <= p.radius)
        } ?: return
        val request = com.google.android.gms.location.GeofencingRequest.Builder()
            .setInitialTrigger(0) // déjà dedans : seule la sortie compte
            .addGeofence(PlayLocation.exitGeofence(place))
            .build()
        try {
            com.google.android.gms.location.LocationServices.getGeofencingClient(this)
                .addGeofences(request, PlayLocation.exitIntent(this))
                .addOnSuccessListener {
                    mainHandler.post {
                        if (still && parkedAt == null && !paused) {
                            parkedAt = place
                            lastParkCheckElapsed = SystemClock.elapsedRealtime()
                            note("veille à « ${place.name} » jusqu'à la sortie")
                            TrackingStatus.update { it.copy(parkedAt = place.name) }
                            registerLocation()
                        }
                    }
                }
                .addOnFailureListener { Log.w(TAG, "veille dans le lieu impossible", it) }
        } catch (e: SecurityException) {
            Log.w(TAG, "veille dans le lieu refusée", e)
        }
    }

    /** Sortie du lieu (ou demande de position, SOS, voiture…) : le suivi normal reprend. */
    private fun unpark(reason: String) {
        if (parkedAt == null) return
        parkedAt = null
        runCatching { com.google.android.gms.location.LocationServices.getGeofencingClient(this).removeGeofences(PlayLocation.exitIntent(this)) }
        note("fin de la veille dans le lieu ($reason)")
        TrackingStatus.update { it.copy(parkedAt = null) }
        enterMoving()
        registerLocation()
    }

    /** Contrôle léger en veille : position réseau ; hors du lieu → réveil, sinon signe de vie. */
    @SuppressLint("MissingPermission")
    private fun checkParked() {
        lastParkCheckElapsed = SystemClock.elapsedRealtime()
        val client = fused ?: return
        try {
            client.getCurrentLocation(com.google.android.gms.location.Priority.PRIORITY_BALANCED_POWER_ACCURACY, null)
                .addOnSuccessListener { location ->
                    mainHandler.post {
                        val place = parkedAt ?: return@post
                        if (location != null && distanceTo(location, place) > maxOf(place.radius, 100.0) + 50.0 + location.accuracy) {
                            unpark("contrôle : hors du lieu")
                        } else {
                            // Toujours là : la position d'arrêt repart avec l'heure actuelle (pas le bruit réseau).
                            (snapTo ?: lastQueuedLocation ?: location)?.let { enqueue(Location(it).apply { time = System.currentTimeMillis() }, alarm = null) }
                        }
                    }
                }
        } catch (e: SecurityException) {
            Log.w(TAG, "contrôle en veille refusé", e)
        }
    }

    /** Reconnaissance d'activité active : remplace l'accéléromètre. */
    @Volatile private var activityActive = false
    /** En voiture d'après Android (en plus de la vitesse mesurée). */
    @Volatile private var vehicleActivity = false

    @SuppressLint("MissingPermission")
    private fun startActivityUpdates() {
        if (activityActive || !PlayLocation.canUseActivity(this)) return
        try {
            com.google.android.gms.location.ActivityRecognition.getClient(this)
                .requestActivityTransitionUpdates(
                    com.google.android.gms.location.ActivityTransitionRequest(PlayLocation.transitions()),
                    PlayLocation.activityIntent(this),
                )
                .addOnSuccessListener {
                    mainHandler.post {
                        activityActive = true
                        watchPhoneMotion(false)
                        note("activité reconnue par Android : accéléromètre coupé")
                    }
                }
                .addOnFailureListener { Log.w(TAG, "reconnaissance d'activité indisponible", it) }
        } catch (e: SecurityException) {
            Log.w(TAG, "reconnaissance d'activité refusée", e)
        }
    }

    /** Début / fin d'une activité reconnue par Android. */
    private fun onActivity(type: Int, enter: Boolean) {
        when (type) {
            com.google.android.gms.location.DetectedActivity.IN_VEHICLE -> {
                vehicleActivity = enter
                if (enter) unpark("en voiture")
                if (!paused) updateVehicle(enter)
            }
            com.google.android.gms.location.DetectedActivity.WALKING,
            com.google.android.gms.location.DetectedActivity.RUNNING,
            com.google.android.gms.location.DetectedActivity.ON_BICYCLE -> {
                // Marcher dans la maison ne compte pas : en veille, seule la sortie du lieu réveille.
                if (enter && parkedAt == null && !paused) {
                    if (still) enterMoving()
                    movementDetected()
                }
            }
            com.google.android.gms.location.DetectedActivity.STILL -> {
                if (enter && !inVehicle && !still && !paused) {
                    note("immobile d'après Android")
                    enterStill()
                }
            }
        }
    }

    // --- Plages horaires (pause la nuit, économie à l'école…) ------------------------

    @Volatile private var slots: List<fr.kinwaypoint.app.net.TrackingSlot> = emptyList()
    /** Dérogation à la pause (horloge système) : actualisation demandée, « bien là » (2 min), SOS (2 h). */
    @Volatile private var pauseOverrideUntil = 0L
    private var scheduleJob: Job? = null
    private var pausedApplied = false
    private var watchfulApplied = false

    private fun scheduleMode(): fr.kinwaypoint.app.net.SlotMode? {
        if (slots.isEmpty()) return null
        val now = java.time.LocalDateTime.now()
        return fr.kinwaypoint.app.net.TrackingSchedule.modeAt(slots, now.dayOfWeek.value, now.hour * 60 + now.minute)
    }

    /** En pause programmée maintenant (hors dérogation). */
    private val paused: Boolean
        get() = scheduleMode() == fr.kinwaypoint.app.net.SlotMode.PAUSE && SystemClock.elapsedRealtime() >= pauseOverrideUntil

    /** Lève la pause quelques instants (ou 2 h pour un SOS) et relance les mesures. */
    private fun overridePause(durationMs: Long) {
        pauseOverrideUntil = maxOf(pauseOverrideUntil, SystemClock.elapsedRealtime() + durationMs)
        if (pausedApplied) applySchedule()
    }

    /**
     * Applique la plage horaire en cours. Pause : plus aucune demande de position ni
     * capteur de mouvement (le podomètre, puce dédiée quasi gratuite, continue).
     */
    private fun applySchedule() {
        val now = paused
        val minutes = java.time.LocalDateTime.now().let { fr.kinwaypoint.app.net.TrackingSchedule.minutesUntilChange(slots, it.dayOfWeek.value, it.hour * 60 + it.minute) }
        TrackingStatus.update {
            it.copy(paused = now, pauseUntil = if (now && minutes != null) System.currentTimeMillis() + minutes * 60_000L else null)
        }
        // Début de vigilance : réveil de la veille dans le lieu et cadence resserrée.
        val vigilant = watchful
        if (vigilant != watchfulApplied) {
            watchfulApplied = vigilant
            note(if (vigilant) "plage vigilance : suivi renforcé" else "fin de la plage vigilance")
            TrackingStatus.update { it.copy(watchful = vigilant) }
            if (vigilant) unpark("plage vigilance")
            if (started) registerLocation()
        }
        if (now != pausedApplied) {
            pausedApplied = now
            note(if (now) "pause programmée : suivi en veille" else "fin de la pause programmée")
            if (now) watchPhoneMotion(false) else if (!still && !eco) watchPhoneMotion(true)
            if (started) registerLocation()
        }
        updateEco()
        scheduleBoundaryAlarm(minutes)
    }

    /**
     * Réveil à la prochaine borne de plage (ex. 7 h) : Android peut retarder une simple
     * attente quand le téléphone dort ; une alarme « même en veille » le réveille.
     */
    private fun scheduleBoundaryAlarm(minutes: Int?) {
        val alarms = getSystemService(android.app.AlarmManager::class.java) ?: return
        val intent = PendingIntent.getService(
            this, 7, Intent(this, TrackingService::class.java).setAction(ACTION_RELOAD),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        if (minutes == null) {
            alarms.cancel(intent)
            return
        }
        runCatching {
            alarms.setAndAllowWhileIdle(
                android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + minutes * 60_000L + 5_000L,
                intent,
            )
        }
    }

    /**
     * Toutes les minutes : changement de plage, et pendant une pause, un signe de vie
     * toutes les 45 min (dernière position connue, AUCUNE mesure) pour que le serveur ne
     * déclare pas le téléphone muet (« pas de nouvelles »).
     */
    private fun startScheduleWatch() {
        scheduleJob?.cancel()
        scheduleJob = scope.launch {
            while (true) {
                withContext(Dispatchers.Main) {
                    applySchedule()
                    if (paused && SystemClock.elapsedRealtime() - lastQueuedElapsed > HEARTBEAT_MS) {
                        lastKnownLocation()?.let { enqueue(it, alarm = null) }
                    }
                    if (!paused) locationOffBeat()
                    if (!paused && parkedAt != null && SystemClock.elapsedRealtime() - lastParkCheckElapsed >= PARK_CHECK_MS) {
                        checkParked()
                    }
                }
                delay(60_000)
            }
        }
    }
    private var locationOffNoted = false

    /**
     * Interrupteur « Localisation » du téléphone éteint : plus AUCUNE position (GPS,
     * réseau et Google compris), donc plus rien ne partait, ni batterie ni pas, et la
     * carte des parents restait figée sur « Hors ligne ». Toutes les 15 min, on envoie
     * la dernière position connue horodatée maintenant, avec son âge réel (fixAge) :
     * la batterie, les pas et l'état du téléphone (health « loc ») arrivent, et l'appli
     * parent affiche l'âge réel de la position et le bandeau « Localisation éteinte ».
     */
    private fun locationOffBeat() {
        val off = !androidx.core.location.LocationManagerCompat.isLocationEnabled(locationManager)
        if (off != locationOffNoted) {
            locationOffNoted = off
            note(if (off) "localisation du téléphone éteinte" else "localisation du téléphone rallumée")
        }
        if (!off || SystemClock.elapsedRealtime() - lastQueuedElapsed < LOCATION_OFF_BEAT_MS) return
        val known = listOfNotNull(lastQueuedLocation, best, lastKnownLocation(), savedLocation()).maxByOrNull { it.time }
        if (known == null) {
            note("localisation éteinte et aucune position connue : rien à envoyer")
            lastQueuedElapsed = SystemClock.elapsedRealtime() // pas de note chaque minute
            return
        }
        note("signe de vie (localisation éteinte)")
        enqueue(known, alarm = null, sosNow = System.currentTimeMillis())
    }

    /** Dernière position envoyée, gardée sur le téléphone (Android n'en rend plus quand la localisation est éteinte). */
    private val lastPrefs by lazy { getSharedPreferences("last_fix", Context.MODE_PRIVATE) }

    private fun savedLocation(): Location? {
        val time = lastPrefs.getLong("time", 0L).takeIf { it > 0 } ?: return null
        return Location("saved").apply {
            latitude = Double.fromBits(lastPrefs.getLong("lat", 0L))
            longitude = Double.fromBits(lastPrefs.getLong("lon", 0L))
            accuracy = lastPrefs.getFloat("acc", 0f)
            this.time = time
        }
    }

    private var ecoApplied = false

    /**
     * Applique le mode économie s'il change : accéléromètre coupé, GPS remplacé
     * par la position réseau (Wi-Fi / antennes), intervalles allongés. Le
     * podomètre (puce dédiée, quasi gratuit) et le capteur de mouvement
     * significatif restent actifs pour repérer un vrai départ.
     */
    private fun updateEco() {
        val now = eco
        if (now == ecoApplied) return
        ecoApplied = now
        note(if (now) "économie d'énergie (${when { ecoSchedule -> "plage horaire"; ecoWifi -> "Wi-Fi d'une box"; else -> "batterie faible" }})" else "fin de l'économie d'énergie")
        TrackingStatus.update {
            it.copy(eco = now, ecoReason = when { !now -> null; ecoSchedule -> "schedule"; ecoWifi -> "wifi"; else -> "battery" })
        }
        if (now) watchPhoneMotion(false) else if (!still && !paused) watchPhoneMotion(!eco)
        if (started) registerLocation()
    }

    /** Plage « Vigilance » (ex. 12 h - 14 h) : position chaque minute à pied, 5 min au plus à l'arrêt. */
    private val watchful: Boolean get() = scheduleMode() == fr.kinwaypoint.app.net.SlotMode.ACTIVE

    private val currentIntervalMs: Long
        get() = baseIntervalMs.let { base ->
            when {
                !watchful -> base
                inVehicle -> base
                still -> minOf(base, 5 * 60_000L)
                else -> minOf(base, 60_000L)
            }
        }

    private val baseIntervalMs: Long
        get() {
            val now = SystemClock.elapsedRealtime()
            // Économie : intervalles nettement allongés (le GPS est déjà remplacé par le réseau).
            if (eco) return when {
                still -> maxOf(intervalMs, stillMs, 30 * 60_000L)
                inVehicle -> maxOf(minOf(movingMs, 60_000L), 120_000L)
                now < probeUntilElapsed -> 30_000L
                boosting -> maxOf(intervalMs, 10 * 60_000L)
                else -> maxOf(intervalMs, 15 * 60_000L)
            }
            return when {
                still -> maxOf(intervalMs, stillMs).let { if (pluggedIn) maxOf(it / 2, 120_000L) else it }
                inVehicle -> if (pluggedIn) minOf(movingMs, 10_000L) else minOf(movingMs, 60_000L)
                now < probeUntilElapsed -> minOf(intervalMs, movingMs, 15_000L)
                boosting -> if (pluggedIn) minOf(intervalMs, 60_000L) else minOf(intervalMs, 300_000L)
                else -> if (pluggedIn) minOf(intervalMs, 120_000L) else intervalMs
            }
        }

    /** Vitesse de voiture mesurée : cadence voiture ; plus de signe depuis 3 min : on en sort. */
    private fun updateVehicle(isVehicle: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (isVehicle) lastVehicleElapsed = now
        val next = isVehicle || (inVehicle && now - lastVehicleElapsed < VEHICLE_GRACE_MS)
        if (next != inVehicle) {
            inVehicle = next
            note(if (next) "en voiture : suivi serré" else "plus en voiture")
            registerLocation()
            updateEco()
        }
    }

    /**
     * Mouvement détecté (pas réguliers ou vitesse) : on sort du mode « à l'arrêt »
     * et on resserre le suivi pendant 5 min pour mesurer la vitesse.
     */
    private fun movementDetected() {
        // Pause programmée ou veille dans un lieu : un mouvement sur place ne relance rien.
        if (paused || parkedAt != null) return
        val now = SystemClock.elapsedRealtime()
        boostUntilElapsed = now + BOOST_DURATION_MS
        // Nouveau mouvement : 2 min de mesures rapprochées pour mesurer la vitesse.
        if (!inVehicle && !boosting && now >= probeUntilElapsed) {
            probeUntilElapsed = now + PROBE_MS
            registerLocation()
        }
        if (still) enterMoving()
        if (!boosting && intervalMs > movingMs) {
            boosting = true
            note("mouvement : suivi rapproché (15 s) pendant 5 min")
            TrackingStatus.update { it.copy(boosting = true) }
            registerLocation()
        }
    }

    /** Fin de la phase de mesure : on repasse à la cadence de la situation (voiture ou marche). */
    private fun checkProbeEnded() {
        if (probeUntilElapsed != 0L && SystemClock.elapsedRealtime() >= probeUntilElapsed) {
            probeUntilElapsed = 0L
            registerLocation()
        }
    }

    private fun checkBoostExpired() {
        if (boosting && SystemClock.elapsedRealtime() > boostUntilElapsed) {
            boosting = false
            note("fin du suivi rapproché")
            TrackingStatus.update { it.copy(boosting = false) }
            registerLocation()
        }
    }

    private var stepsStarted = false

    /** Podomètre : autorisation « activité physique » requise depuis Android 10. */
    private fun startStepsIfAllowed() {
        if (stepsStarted) return
        val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED
        if (!allowed) return
        stepsStarted = stepCounter.start()
        if (!stepsStarted) note("pas de podomètre sur ce téléphone")
        // Pas du jour connus tout de suite (écran enfant), sans attendre le prochain pas.
        stepCounter.stepsToday?.let { today -> TrackingStatus.update { it.copy(steps = today) } }
    }

    private fun onSteps(today: Int, total: Long) {
        val now = System.currentTimeMillis()
        analyzer.addSteps(now, total)
        TrackingStatus.update { it.copy(steps = today) }
        if (lastStepTotal in 0 until total) lastStepElapsed = SystemClock.elapsedRealtime()
        lastStepTotal = total
        // Sur le Wi-Fi de la box : les pas dans la maison ne comptent pas ; c'est la
        // perte du Wi-Fi qui signale un départ (sans réveiller le GPS pour rien).
        if (ecoWifi || parkedAt != null) return
        // « À l'arrêt » et la personne se remet à marcher : on repart tout de suite.
        if (still && stepsAtStill >= 0 && total - stepsAtStill >= STEPS_TO_WAKE) {
            note("pas détectés : fin du mode à l'arrêt")
            enterMoving()
        }
        // Plus de 40 pas / min : la personne marche.
        if (analyzer.cadence(now) >= 40) movementDetected()
    }

    // --- Envois groupés --------------------------------------------------------------
    private var batchJob: Job? = null
    @Volatile private var lastFlushElapsed = 0L

    /**
     * Envoie tout de suite si c'est urgent ou si rien n'est parti depuis une minute (premier
     * point après un arrêt, cadences lentes) ; sinon un seul envoi groupé au bout de la minute.
     */
    private fun flushSoon(urgent: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (urgent || now - lastFlushElapsed >= BATCH_MS) {
            batchJob?.cancel()
            batchJob = null
            lastFlushElapsed = now
            flush()
            return
        }
        if (batchJob?.isActive == true) return
        batchJob = scope.launch {
            delay(BATCH_MS - (now - lastFlushElapsed))
            lastFlushElapsed = SystemClock.elapsedRealtime()
            flush()
        }
    }

    // Envoi : une seule boucle à la fois, relancée si besoin.
    private val flushLock = Mutex()
    @Volatile private var flushRequested = false
    private var retryJob: Job? = null
    private var retryDelayMs = 30_000L

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            flush()
        }

        // Wi-Fi d'une box (non facturé au volume) = lieu sûr : économie d'énergie.
        override fun onCapabilitiesChanged(network: Network, caps: android.net.NetworkCapabilities) {
            val box = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) &&
                caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            if (box != onBoxWifi) {
                onBoxWifi = box
                mainHandler.post { updateEco() }
            }
        }

        // Wi-Fi perdu (on s'éloigne de la box) : retour au suivi normal aussitôt.
        override fun onLost(network: Network) {
            // En veille reconnue par le Wi-Fi du lieu : Wi-Fi perdu = on s'en va peut-être.
            if (parkedAt?.ssid != null) mainHandler.post { unpark("Wi-Fi du lieu perdu") }
            if (onBoxWifi) {
                onBoxWifi = false
                mainHandler.post { updateEco() }
            }
        }
    }

    /** Branché / débranché : la cadence s'adapte aussitôt. */
    /**
     * Déverrouillage du téléphone (écran de verrouillage passé) : l'heure est
     * gardée et part avec la position suivante. Les parents voient « Déverrouillé
     * il y a … » ; l'enfant le sait (indiqué sur son écran d'accueil).
     */
    private val unlockReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            getSharedPreferences("unlock", Context.MODE_PRIVATE).edit().putLong("at", System.currentTimeMillis()).apply()
        }
    }

    /**
     * Réglages du téléphone qui empêchent un suivi fiable, lus au moment de l'envoi :
     * bg = localisation pas en « Toujours », bat = optimisation de la batterie active,
     * notif = notifications coupées, loc = localisation du téléphone éteinte.
     */
    private fun phoneHealth(): fr.kinwaypoint.app.net.PhoneHealth {
        val problems = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                ContextCompat.checkSelfPermission(this@TrackingService, Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED
            ) add("bg")
            val power = getSystemService(android.os.PowerManager::class.java)
            if (power != null && !power.isIgnoringBatteryOptimizations(packageName)) add("bat")
            if (!androidx.core.app.NotificationManagerCompat.from(this@TrackingService).areNotificationsEnabled()) add("notif")
            if (!androidx.core.location.LocationManagerCompat.isLocationEnabled(locationManager)) add("loc")
            // « Activité physique » : podomètre, marche / voiture reconnues (moins de GPS pour rien).
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                ContextCompat.checkSelfPermission(this@TrackingService, Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED
            ) add("act")
        }
        return fr.kinwaypoint.app.net.PhoneHealth(fr.kinwaypoint.app.BuildConfig.VERSION_NAME, fr.kinwaypoint.app.BuildConfig.VERSION_CODE, problems)
    }

    /** Message du suivi : journal Android + journal du téléphone (lisible derrière le PIN). */
    private fun note(message: String) {
        Log.i(TAG, message)
        DiagLog.add(this, message)
    }

    private fun lastUnlockAt(): Long? =
        getSharedPreferences("unlock", Context.MODE_PRIVATE).getLong("at", 0L).takeIf { it > 0 }

    private val powerReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val plugged = intent.action == Intent.ACTION_POWER_CONNECTED
            if (plugged != pluggedIn) {
                pluggedIn = plugged
                note(if (plugged) "branché : suivi plus serré" else "débranché : cadence normale")
                if (started) registerLocation()
                updateEco()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        pluggedIn = runCatching { readBattery().second }.getOrDefault(false)
        runCatching {
            ContextCompat.registerReceiver(
                this,
                powerReceiver,
                IntentFilter().apply {
                    addAction(Intent.ACTION_POWER_CONNECTED)
                    addAction(Intent.ACTION_POWER_DISCONNECTED)
                },
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
        // ACTION_USER_PRESENT n'est reçu que par un récepteur déclaré dans le code (pas le manifeste).
        runCatching {
            ContextCompat.registerReceiver(
                this,
                unlockReceiver,
                IntentFilter(Intent.ACTION_USER_PRESENT),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
        fr.kinwaypoint.app.CrashReport.install(this)
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        queue = FixQueue.get(this)
        sensorManager = getSystemService(SensorManager::class.java)
        motionSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)
        accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        stepCounter = fr.kinwaypoint.app.motion.StepCounter(this) { today, total -> onSteps(today, total) }
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!hasFineLocation()) {
            Log.w(TAG, "permission de localisation absente, arrêt du service")
            stopSelf()
            return START_NOT_STICKY
        }

        // Notification balayée : on la laisse partie (avant, elle revenait aussitôt et
        // encombrait le volet). Le suivi continue ; elle réapparaît au prochain démarrage.
        if (intent?.action == ACTION_RESHOW) {
            dismissed = true
            return START_STICKY
        }
        // Déjà au premier plan et notification balayée : un réveil (position demandée,
        // réglage reçu, « bien là ») ne la refait pas apparaître. Ces demandes arrivent par
        // startService (service déjà lancé), sans obligation de repasser au premier plan.
        val quietWake = started && dismissed &&
            intent?.action in setOf(ACTION_PING, ACTION_RELOAD, ACTION_CHECKIN, ACTION_LEFT_PLACE, ACTION_ACTIVITY)
        if (!quietWake) try {
            val notification = buildNotification(notificationText)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.e(TAG, "démarrage au premier plan refusé", e)
            stopSelf()
            return START_NOT_STICKY
        }

        // Membre désactivé : le téléphone dort (redémarrage d'Android, démarrage au boot…).
        // Un SOS le réveille toujours.
        if (intent?.action == ACTION_SOS) {
            Sleep.wakeForSos(this)
        } else if (Sleep.isAsleep(this)) {
            note("téléphone en sommeil (membre désactivé) : suivi non démarré")
            androidx.core.app.ServiceCompat.stopForeground(this, androidx.core.app.ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        TrackingStatus.update { it.copy(running = true) }
        if (runningSince == 0L) runningSince = System.currentTimeMillis()

        if (!started) {
            started = true
            startTracking()
        } else {
            // Autorisation « activité physique » accordée après coup : le podomètre démarre.
            startStepsIfAllowed()
            if (!activityActive) startActivityUpdates()
        }

        when (intent?.action) {
            ACTION_RELOAD -> scope.launch {
                applyCadence(SettingsRepository(applicationContext).snapshot())
                withContext(Dispatchers.Main) { registerLocation(); applySchedule() }
            }
            ACTION_SOS -> triggerSos()
            ACTION_PING -> sendNow(alarm = null)
            ACTION_CHECKIN -> sendNow(alarm = "general")
            ACTION_LEFT_PLACE -> unpark("sortie du lieu")
            ACTION_ACTIVITY -> onActivity(intent.getIntExtra(EXTRA_ACTIVITY, -1), intent.getBooleanExtra(EXTRA_ENTER, false))
        }
        return START_STICKY
    }

    /** Cadences : normale, en mouvement, à l'arrêt (bornées pour rester raisonnables). */
    private fun applyCadence(cfg: fr.kinwaypoint.app.data.TrackingConfig) {
        config = cfg
        intervalMs = cfg.intervalSeconds.coerceIn(15, 3600) * 1000L
        movingMs = cfg.movingSeconds.coerceIn(5, 300) * 1000L
        stillMs = cfg.stillSeconds.coerceIn(120, 3600) * 1000L
        slots = fr.kinwaypoint.app.net.TrackingSchedule.parse(cfg.schedule)
        note("cadences : ${intervalMs / 1000} s / en mouvement ${movingMs / 1000} s / à l'arrêt ${stillMs / 1000} s")
    }

    private fun startTracking() {
        scope.launch {
            val repository = SettingsRepository(applicationContext)
            repository.migrateDefaults()
            val cfg = repository.snapshot()
            config = cfg
            applyCadence(cfg)
            refreshQueueStatus()
            // Mises à jour : tâche Android planifiée (aussi relancée ici après une mise à jour du téléphone).
            runCatching { fr.kinwaypoint.app.ui.scheduleUpdateChecks(applicationContext) }
            // Chien de garde : relance le suivi s'il est arrêté par Android ou depuis le volet des notifications.
            runCatching { TrackingWatchdog.schedule(applicationContext) }
            withContext(Dispatchers.Main) {
                registerLocation()
                registerNetwork()
                startStepsIfAllowed()
                watchPhoneMotion(!eco && !paused)
                startActivityUpdates()
                startScheduleWatch()
            }
            flush()
        }
    }

    /**
     * En mouvement : GPS + réseau à l'intervalle réglé.
     * À l'arrêt : réseau seul toutes les 10 min (GPS seulement s'il n'y a pas
     * de localisation réseau), plus le capteur de mouvement significatif.
     */
    @SuppressLint("MissingPermission") // vérifiée dans onStartCommand, SecurityException rattrapée
    private fun registerLocation() {
        try {
            runCatching { locationManager.removeUpdates(this) }
            fused?.let { f -> runCatching { f.removeLocationUpdates(fusedPrecise); f.removeLocationUpdates(fusedLight) } }
            // Pause programmée (ex. la nuit) : aucune demande de position.
            if (paused) return
            // En veille dans un lieu connu : Android surveille la sortie, aucune mesure ici.
            if (parkedAt != null) return
            // Position « fusionnée » de Google (plus économe) ; sinon GPS + réseau comme avant.
            if (useFused && registerFused()) {
                if (best == null) lastKnownLocation()?.let { onLocationChanged(it) }
                return
            }

            val enabled = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .filter { runCatching { locationManager.isProviderEnabled(it) }.getOrDefault(false) }

            val providers = when {
                eco && !inVehicle && LocationManager.NETWORK_PROVIDER in enabled -> listOf(LocationManager.NETWORK_PROVIDER)
                !still -> enabled
                LocationManager.NETWORK_PROVIDER in enabled -> listOf(LocationManager.NETWORK_PROVIDER)
                else -> enabled
            }

            if (providers.isEmpty()) {
                Log.w(TAG, "aucun fournisseur de position actif")
            }

            providers.forEach { provider ->
                // Réseau (Wi-Fi, antennes, peu gourmand) : au moins chaque minute hors arrêt,
                // pour repérer un départ en voiture sans attendre la prochaine mesure GPS.
                val every = if (provider == LocationManager.NETWORK_PROVIDER && !still && !eco) minOf(currentIntervalMs, 60_000L) else currentIntervalMs
                locationManager.requestLocationUpdates(provider, every, 0f, this, Looper.getMainLooper())
            }

            // Une dernière position connue permet d'afficher quelque chose tout de suite.
            if (best == null) lastKnownLocation()?.let { onLocationChanged(it) }
        } catch (e: SecurityException) {
            Log.e(TAG, "permission refusée pendant l'enregistrement", e)
            stopSelf()
        }
    }

    private fun registerNetwork() {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return
        runCatching { manager.registerDefaultNetworkCallback(networkCallback) }
            .onSuccess { connectivity = manager }
            .onFailure { Log.w(TAG, "suivi du réseau indisponible", it) }
    }

    @SuppressLint("MissingPermission")
    private fun lastKnownLocation(): Location? =
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .mapNotNull { runCatching { locationManager.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }

    // --- Sélection : une seule position par intervalle -----------------------

    override fun onLocationChanged(location: Location) {
        if (paused) return
        if (isBetter(location, best)) best = location
        // SOS avec une position absente ou ancienne : 2e SMS dès la première mesure fraîche.
        if (smsFollowUpAfter != 0L && location.time > smsFollowUpAfter) {
            smsFollowUpAfter = 0L
            val battery = runCatching { readBattery().first }.getOrNull()
            scope.launch { SosSms.send(applicationContext, location, battery, followUp = true) }
        }
        val candidate = best ?: return

        TrackingStatus.update { it.copy(accuracy = candidate.accuracy) }

        // Vitesse lissée : au-delà de 5 km/h, la personne se déplace.
        val nowMs = System.currentTimeMillis()
        analyzer.addFix(fr.kinwaypoint.app.motion.MotionAnalyzer.Fix(location.time, location.latitude, location.longitude, location.accuracy))
        val kmh = analyzer.speedKmh(nowMs)
        TrackingStatus.update { it.copy(kmh = kmh, activity = analyzer.activity(nowMs).code) }
        // Avec un point toutes les 5 min, l'analyse sur 2 min n'a pas assez de mesures :
        // on compare aussi au point précédent (déplacement net, au-delà du bruit GPS).
        val movedSincePrevious = lastSpeedFix?.let { prev ->
            val seconds = (location.time - prev.time) / 1000.0
            val meters = location.distanceTo(prev)
            val noise = maxOf(40f, maxOf(prev.accuracy, location.accuracy) * 2.5f)
            seconds in 20.0..900.0 && meters > noise && meters / seconds * 3.6 > 5
        } == true
        lastSpeedFix = location
        if ((kmh != null && kmh > 5) || movedSincePrevious) movementDetected() else checkBoostExpired()
        // Voiture seulement sur une mesure précise (GPS, ≤ 50 m) : à l'arrêt, les positions
        // réseau (± 100 m et plus) « sautent » d'une antenne à l'autre et donnaient une fausse
        // vitesse de voiture à la maison… ce qui coupait l'économie d'énergie et rallumait le GPS.
        updateVehicle((kmh != null && kmh > fr.kinwaypoint.app.motion.MotionAnalyzer.VEHICLE_KMH && location.accuracy <= 50f) || vehicleActivity)
        checkProbeEnded()

        updateMotion(location)

        if (sosWaitingForFix) {
            sosWaitingForFix = false
            sendNextImmediately = false
            enqueue(candidate, alarm = "SOS")
            return
        }
        if (checkInWaitingForFix) {
            checkInWaitingForFix = false
            sendNextImmediately = false
            enqueue(candidate, alarm = "general", sosNow = System.currentTimeMillis())
            return
        }

        val now = SystemClock.elapsedRealtime()
        val interval = currentIntervalMs
        val tolerance = maxOf(5_000L, interval / 10)
        val due = sendNextImmediately || lastQueuedElapsed == 0L || now - lastQueuedElapsed >= interval - tolerance
        if (!due) return
        if (candidate.time <= lastQueuedFixTime) return // déjà envoyée, rien de neuf

        sendNextImmediately = false
        // À l'arrêt : même position à chaque envoi (heure, batterie… à jour). Le
        // tremblement GPS ne crée ni faux trajet, ni faux kilomètres, ni fausse
        // alerte de proximité. Un vrai départ fait sortir du mode « à l'arrêt » avant.
        val toSend = snapTo?.takeIf { still }?.let { anchor ->
            Location(anchor).apply {
                time = candidate.time
                elapsedRealtimeNanos = candidate.elapsedRealtimeNanos
                speed = 0f
            }
        } ?: candidate
        enqueue(guardCoarse(toSend), alarm = null)
    }

    /**
     * GPS coupé puis rallumé, ou intérieur sans GPS : Android ne donne plus qu'une
     * position grossière (antennes, ±500 m à 2 km), souvent décalée. Envoyée
     * telle quelle, elle « sortait » la personne de sa zone (maison, école) puis
     * l'y faisait « rentrer » au retour du GPS : fausses alertes.
     *
     * Si la position grossière reste compatible avec la dernière position précise
     * (distance ≤ somme des deux marges d'erreur), rien ne prouve un déplacement :
     * on renvoie les coordonnées précises, avec la précision réelle (grossière).
     * Une position grossière clairement ailleurs passe telle quelle : vrai départ.
     */
    private fun guardCoarse(location: Location): Location {
        val precise = !location.hasAccuracy() || location.accuracy <= COARSE_ACCURACY_M
        val reference = lastReliable?.takeIf { location.time - it.time in 0..RELIABLE_MAX_AGE_MS }
        if (precise) {
            lastReliable = location
            return location
        }
        if (reference == null) return location
        val compatible = location.distanceTo(reference) <= location.accuracy + reference.accuracy
        if (!compatible) return location
        note("position grossière (±${location.accuracy.toInt()} m) compatible avec la dernière précise : coordonnées conservées")
        return Location(reference).apply {
            time = location.time
            elapsedRealtimeNanos = location.elapsedRealtimeNanos
            accuracy = location.accuracy
            speed = 0f
        }
    }

    // --- Fréquence adaptative ------------------------------------------------

    /** Met à jour l'état mouvement / arrêt à partir de chaque mesure reçue. */
    private fun updateMotion(location: Location) {
        // Inutile si l'intervalle réglé est déjà aussi long que celui « à l'arrêt ».
        if (intervalMs >= stillMs) return
        // Mouvement détecté récemment (pas, vitesse, voiture) : on ne passe pas « à l'arrêt ».
        if (boosting || inVehicle) return
        val now = SystemClock.elapsedRealtime()
        val ref = anchor

        if (still) {
            if (ref != null && location.distanceTo(ref) > moveRadius(location.accuracy)) {
                note("déplacement détecté par le réseau")
                enterMoving()
            }
            return
        }

        // Indices du téléphone : ni pas ni mouvement depuis 3 min → à l'arrêt, sans
        // attendre le GPS (dont la position « tremble » même immobile).
        if (accelWatching && now - accelSinceElapsed >= CALM_STILL_MS) {
            val lastSign = maxOf(lastShakeElapsed, lastStepElapsed)
            if (now - lastSign >= CALM_STILL_MS) {
                note("aucun pas et téléphone immobile depuis 3 min")
                enterStill()
                return
            }
        }

        if (ref == null || location.distanceTo(ref) > stillRadius(location.accuracy)) {
            anchor = location
            anchorSinceElapsed = now
        } else if (now - anchorSinceElapsed >= STILL_AFTER_MS) {
            enterStill()
        }
    }

    private fun enterStill() {
        if (still) return
        still = true
        snapTo = lastQueuedLocation ?: best
        stepsAtStill = lastStepTotal
        watchPhoneMotion(false)
        note("immobile : passage en mode économie")
        TrackingStatus.update { it.copy(still = true) }
        registerLocation()
        motionSensor?.let { sensor ->
            runCatching { sensorManager?.requestTriggerSensor(motionListener, sensor) }
        }
        // Immobile dans un lieu connu (maison, école…) : veille jusqu'à la sortie.
        maybePark()
    }

    private fun enterMoving() {
        val wasStill = still
        still = false
        anchor = null
        anchorSinceElapsed = SystemClock.elapsedRealtime()
        motionSensor?.let { sensor -> runCatching { sensorManager?.cancelTriggerSensor(motionListener, sensor) } }
        stepsAtStill = -1L
        snapTo = null
        watchPhoneMotion(!eco)
        TrackingStatus.update { it.copy(still = false) }
        if (wasStill) {
            note("en mouvement : retour au GPS")
            sendNextImmediately = true
            registerLocation()
        }
    }

    // Jusqu'à Android 10, ces méthodes sont abstraites dans LocationListener :
    // sans implémentation explicite, l'appli plante quand le GPS est (dés)activé.
    override fun onProviderEnabled(provider: String) = Unit

    override fun onProviderDisabled(provider: String) = Unit

    @Deprecated("Requis jusqu'à Android 10")
    @Suppress("DEPRECATION")
    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) = Unit

    private fun enqueue(location: Location, alarm: String?, sosNow: Long? = null) {
        lastQueuedElapsed = SystemClock.elapsedRealtime()
        if (sosNow == null) lastQueuedFixTime = location.time
        if (alarm == null && sosNow == null && !still) lastQueuedLocation = location
        if (sosNow == null && location.time > lastPrefs.getLong("time", 0L)) {
            lastPrefs.edit()
                .putLong("lat", location.latitude.toRawBits())
                .putLong("lon", location.longitude.toRawBits())
                .putFloat("acc", location.accuracy)
                .putLong("time", location.time)
                .apply()
        }

        val (battery, charging) = readBattery()
        // Niveau du moment AVANT de décider de l'économie (avant : celui de la mesure précédente).
        lastBatteryLevel = battery
        updateEco()
        // Batterie faible : une seule alerte sous 15 % ; réarmée après recharge (≥ 25 % ou en charge).
        var alarm = alarm
        if (charging || battery >= 25) pushPrefs.edit().putBoolean("lowBatterySent", false).apply()
        if (alarm == null && !charging && battery in 1..15 && !pushPrefs.getBoolean("lowBatterySent", false)) {
            alarm = "lowBattery"
            pushPrefs.edit().putBoolean("lowBatterySent", true).apply()
        }
        val fixTime = if (location.time > 0L) location.time else System.currentTimeMillis()
        val fix = LocationFix(
            latitude = location.latitude,
            longitude = location.longitude,
            accuracy = location.accuracy,
            altitude = location.altitude,
            speed = location.speed,
            bearing = location.bearing,
            // Le SOS est horodaté « maintenant » : le serveur le traite comme la
            // position la plus récente, et l'âge réel de la mesure part à côté.
            time = sosNow ?: fixTime,
            battery = battery,
            charging = charging,
            alarm = alarm,
            fixAgeSeconds = sosNow?.let { ((it - fixTime) / 1000L).coerceAtLeast(0L) },
            ringer = readRinger(),
            steps = stepCounter.stepsToday.also { today ->
                // Minuit passé sans un pas : l'écran repasse à 0 (le capteur ne dit rien tant qu'on ne marche pas).
                if (today != null) TrackingStatus.update { it.copy(steps = today) }
            },
            activity = analyzer.activity(System.currentTimeMillis()).code,
            kmh = analyzer.speedKmh(System.currentTimeMillis())?.let { Math.round(it * 10) / 10.0 },
            wifi = readWifiName(),
            wifiOn = runCatching {
                (applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager).isWifiEnabled
            }.getOrNull(),
            eco = eco,
        )
        lastBatteryLevel = battery
        updateEco()

        TrackingStatus.update { it.copy(battery = battery) }
        scope.launch {
            queue.add(fix)
            refreshQueueStatus()
            // Alerte (SOS, bien là, batterie) ou position demandée : tout de suite. Sinon, envois
            // regroupés : la puce réseau, très gourmande, se réveille une fois par minute au plus.
            flushSoon(urgent = alarm != null || sosNow != null)
        }
    }

    /**
     * Envoie tout de suite la dernière position connue (horodatée maintenant),
     * puis la prochaine mesure fraîche sans attendre l'intervalle.
     * alarm = "general" : « je suis bien arrivé·e ».
     */
    private fun sendNow(alarm: String?) {
        // Actualisation demandée par un parent ou « bien là » : la pause est levée 2 min,
        // et la veille dans un lieu aussi (une vraie mesure fraîche part).
        overridePause(2 * 60_000L)
        unpark("position demandée")
        if (still) enterMoving()
        sendNextImmediately = true
        if (alarm == "general") {
            // « Bien là » : gardé dans la file (jamais jeté) et marqué « en attente » à l'écran
            // tant que le serveur ne l'a pas reçu (pas de réseau, pas encore de position…).
            note("« bien là » demandé")
            TrackingStatus.update { it.copy(checkInPending = true, checkInDeliveredAt = null) }
        }
        val known = best ?: lastKnownLocation()
        if (known != null) {
            enqueue(known, alarm = alarm, sosNow = System.currentTimeMillis())
        } else {
            // Aucune position connue : le « bien là » partira avec la première mesure.
            if (alarm == "general") checkInWaitingForFix = true
            flush()
        }
    }

    // --- SOS ------------------------------------------------------------------

    private fun triggerSos() {
        // Un SOS lève toute pause programmée pendant 2 h, et la veille dans un lieu.
        overridePause(2 * 3600_000L)
        unpark("SOS")
        val now = System.currentTimeMillis()
        TrackingStatus.update { it.copy(sosPending = true, sosDeliveredAt = null) }
        SosAck.markSos(this, now)
        note("SOS déclenché")
        startSosEscalation(now)

        // Un SOS rallume le GPS pour obtenir au plus vite une position fraîche.
        enterMoving()
        val known = best ?: lastKnownLocation()
        // SMS aux parents (réseau téléphonique seul) ; si la position est absente ou
        // ancienne, un 2e SMS part avec la première mesure fraîche.
        val battery = runCatching { readBattery().first }.getOrNull()
        scope.launch { SosSms.send(applicationContext, known, battery) }
        smsFollowUpAfter = if (known == null || now - known.time > 2 * 60_000L) now else 0L
        if (known != null) {
            enqueue(known, alarm = "SOS", sosNow = now)
            // Puis la prochaine mesure fraîche part sans attendre l'intervalle.
            sendNextImmediately = true
        } else {
            // Aucune position du tout : l'alerte partira avec la première mesure.
            sosWaitingForFix = true
        }
        notify("Alerte SOS en cours d'envoi…")
    }

    /**
     * Relance du SOS si aucun parent ne l'a vu : 5 puis 10 min après, nouveau SMS
     * (« RAPPEL ») et nouvelle alerte SOS au serveur (nouvelle notification chez les
     * parents). S'arrête dès qu'un parent l'a vu (kwSosAck relu juste avant).
     */
    private var sosEscalation: Job? = null

    private fun startSosEscalation(sosAt: Long) {
        sosEscalation?.cancel()
        sosEscalation = scope.launch {
            for (round in 1..2) {
                delay(5 * 60_000L)
                runCatching { RemoteActions.check(applicationContext, force = true) }
                if (SosAck.forLastSos(applicationContext) != null) return@launch
                withContext(Dispatchers.Main) {
                    note("SOS sans réponse depuis ${round * 5} min : relance")
                    val known = best ?: lastKnownLocation()
                    val battery = runCatching { readBattery().first }.getOrNull()
                    scope.launch { SosSms.send(applicationContext, known, battery, reminder = true) }
                    if (known != null) enqueue(known, alarm = "SOS", sosNow = System.currentTimeMillis())
                }
            }
        }
    }

    // --- Envoi ----------------------------------------------------------------

    private fun flush() {
        scope.launch {
            if (!flushLock.tryLock()) {
                flushRequested = true
                return@launch
            }
            try {
                do {
                    flushRequested = false
                    drain()
                } while (flushRequested)
            } finally {
                flushLock.unlock()
            }
        }
    }

    private suspend fun drain() {
        val cfg = config ?: return
        while (true) {
            val batch = queue.peek(50)
            if (batch.isEmpty()) break

            for (entry in batch) {
                val token = pushTokenToSend()
                val result = client.send(cfg.serverUrl, cfg.deviceId, entry.fix, token, lastUnlockAt(), phoneHealth())
                if (result.isFailure) {
                    // Garde-fou : une position REFUSÉE par le serveur (4xx) 10 fois de suite est
                    // écartée, sinon elle bloquerait toute la file. Une panne du serveur (5xx,
                    // redémarrage, proxy) n'écarte jamais rien, et une alerte (SOS, bien arrivé)
                    // n'est jamais jetée : elle partira quand le serveur répondra.
                    val rejected = result.exceptionOrNull() is fr.kinwaypoint.app.net.RejectedException
                    if (rejected && entry.id == lastFailedId) failedCount++ else if (rejected) { lastFailedId = entry.id; failedCount = 1 }
                    if (rejected && entry.fix.alarm == null && failedCount >= 10) {
                        Log.w(TAG, "position ${entry.id} refusée 10 fois : écartée")
                        queue.remove(entry.id)
                        failedCount = 0
                        continue
                    }
                    onSendFailure(result.exceptionOrNull())
                    return
                }
                failedCount = 0
                token?.let { markPushTokenSent(it) }
                queue.remove(entry.id)
                onSendSuccess(entry.fix)
                handleServerCommands(result.getOrNull().orEmpty())
            }
        }
        retryJob?.cancel()
        retryDelayMs = 30_000L
    }

    private var lastFailedId = -1L
    private var failedCount = 0

    // --- Commandes à distance -----------------------------------------------------

    private val pushPrefs by lazy { getSharedPreferences("push", Context.MODE_PRIVATE) }

    /** Jeton Firebase à transmettre au serveur s'il ne l'a pas encore été (sinon null). */
    private suspend fun pushTokenToSend(): String? {
        val token = SettingsRepository(applicationContext).pushToken.first() ?: return null
        return token.takeIf { pushPrefs.getString("sent", null) != it }
    }

    private fun markPushTokenSent(token: String) {
        pushPrefs.edit().putString("sent", token).apply()
    }

    /** Traccar renvoie les commandes en attente dans la réponse : « ring » = faire sonner. */
    private fun handleServerCommands(body: String) {
        if (body.isBlank()) return
        val lines = body.lines().map { it.trim() }
        // « ringStop » après « ring » dans la même réponse : l'arrêt l'emporte.
        if (lines.any { it.equals("ringStop", ignoreCase = true) }) {
            note("commande reçue : arrêter la sonnerie")
            RingAlarm.stop(applicationContext)
        } else if (lines.any { it.equals("ring", ignoreCase = true) }) {
            note("commande reçue : faire sonner")
            RingAlarm.start(applicationContext)
        }
        // Écoute en direct demandée par un parent (toujours visible sur ce téléphone).
        body.lines().firstNotNullOfOrNull { fr.kinwaypoint.app.net.AudioRelay.parse(it) }?.let { request ->
            note("commande reçue : écoute en direct")
            ListenService.request(applicationContext, request.room, request.secret)
        }
    }

    private fun onSendSuccess(fix: LocationFix) {
        if (TrackingStatus.state.value.lastOk == false) note("envoi rétabli")
        // Secours si le réveil Firebase n'est pas arrivé : demandes relues (au plus une fois par minute).
        scope.launch { runCatching { RemoteActions.check(applicationContext) } }
        val now = System.currentTimeMillis()
        val pending = queue.hasPendingAlarm() || sosWaitingForFix
        TrackingStatus.update {
            it.copy(
                lastSentAt = now,
                lastOk = true,
                lastError = null,
                queued = queue.size(),
                sosPending = pending,
                // Seul un SOS compte ici (avant : « bien là » ou batterie faible affichaient « SOS reçu »).
                sosDeliveredAt = if (fix.alarm.equals("SOS", ignoreCase = true)) now else it.sosDeliveredAt,
                checkInPending = if (fix.alarm == "general") checkInWaitingForFix || queue.hasPending("general") else it.checkInPending,
                checkInDeliveredAt = if (fix.alarm == "general") now else it.checkInDeliveredAt,
            )
        }
        if (fix.alarm == "general") note("« bien là » reçu par le serveur")
        // Texte stable (sans pourcentage) : la notification n'est plus redessinée à chaque envoi.
        notify(if (fix.alarm.equals("SOS", ignoreCase = true)) "Alerte SOS reçue par le serveur" else "Position partagée avec ta famille")
    }

    private fun onSendFailure(error: Throwable?) {
        val message = error?.message ?: error?.javaClass?.simpleName ?: "erreur inconnue"
        Log.w(TAG, "envoi impossible : $message")
        val waiting = queue.size()
        // À l'écran (y compris côté enfant) : message simple, sans adresse du serveur.
        val shown = fr.kinwaypoint.app.ui.friendlyError(error, "Envoi impossible pour le moment")
        if (TrackingStatus.state.value.lastOk != false) DiagLog.add(this, "envoi en échec : $shown")
        TrackingStatus.update { it.copy(lastOk = false, lastError = shown, queued = waiting) }
        notify("Hors ligne — envoi dès le retour du réseau")
        scheduleRetry()
    }

    /** Nouvel essai après 30 s, 1 min, 2 min… plafonné à 5 min (et dès le retour du réseau). */
    private fun scheduleRetry() {
        if (retryJob?.isActive == true) return
        val wait = retryDelayMs
        // En économie, moins de réveils radio quand le réseau manque : 15 min au plus.
        retryDelayMs = (retryDelayMs * 2).coerceAtMost(if (eco) 15 * 60_000L else MAX_RETRY_DELAY_MS)
        retryJob = scope.launch {
            delay(wait)
            flush()
        }
    }

    private fun refreshQueueStatus() {
        val waiting = queue.size()
        val pending = queue.hasPendingAlarm()
        TrackingStatus.update { it.copy(queued = waiting, sosPending = pending || it.sosPending && sosWaitingForFix) }
    }

    // --- Divers ---------------------------------------------------------------

    /** Sonnerie : normal / vibreur / silencieux (affiché aux parents). */
    private fun readRinger(): String? = runCatching {
        when ((getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager).ringerMode) {
            android.media.AudioManager.RINGER_MODE_SILENT -> "silent"
            android.media.AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
            else -> "normal"
        }
    }.getOrNull()

    /** Nom du Wi-Fi connecté (null si pas de Wi-Fi ou nom masqué par Android). */
    @Suppress("DEPRECATION")
    private fun readWifiName(): String? = runCatching {
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
        wifi.connectionInfo?.ssid?.trim('"')?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun readBattery(): Pair<Int, Boolean> {
        val manager = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        var level = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val sticky = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        if (level <= 0 && sticky != null) {
            val raw = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (raw >= 0 && scale > 0) level = raw * 100 / scale
        }
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        return level.coerceIn(0, 100) to charging
    }

    private fun hasFineLocation(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Importance minimale : pas d'icône dans la barre d'état, rangée tout en bas avec les
            // notifications silencieuses, sur une ligne, sans son ni pastille sur l'icône.
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel),
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                description = "Indique que la position est partagée (obligatoire sous Android)"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            runCatching { manager.deleteNotificationChannel(OLD_CHANNEL_ID) }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            // Android 14+ laisse balayer la notification d'un service au premier plan :
            // le suivi continue, et la notification revient aussitôt pour rester visible.
            .setDeleteIntent(
                PendingIntent.getService(
                    this,
                    1,
                    Intent(this, TrackingService::class.java).setAction(ACTION_RESHOW),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setSilent(true)
            .setShowWhen(false)
            .build()
    }

    private var notificationText = "En attente d'une position…"
    /** Début du fonctionnement au premier plan (0 = jamais démarré correctement). */
    private var runningSince = 0L

    /** L'utilisateur a balayé la notification du suivi : on ne la remet pas (sauf SOS). */
    @Volatile private var dismissed = false

    private fun notify(text: String) {
        // Même texte : rien à redessiner (la notification permanente reste calme et silencieuse).
        if (text == notificationText) return
        notificationText = text
        // Balayée : on ne la fait pas revenir pour un simple changement d'état, seulement pour un SOS.
        if (dismissed && !text.contains("SOS")) return
        dismissed = false
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(text))
    }

    /**
     * Appli balayée des applis récentes : le service continue normalement, mais
     * certaines surcouches (Xiaomi, Huawei, Samsung…) le tuent quand même. On
     * programme un contrôle dans 30 s qui le relance si besoin.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        runCatching { TrackingWatchdog.checkSoon(applicationContext) }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(powerReceiver) }
        runCatching { unregisterReceiver(unlockReceiver) }
        // Arrêt non demandé par l'appli (Android, volet « Applications actives ») :
        // le chien de garde vérifiera dans 30 s. S'il a été arrêté volontairement
        // (suivi désactivé), il ne fera rien.
        // Seulement après un vrai fonctionnement (> 1 min) : un démarrage refusé par
        // Android ne doit pas boucler toutes les 30 s.
        if (runningSince > 0L && System.currentTimeMillis() - runningSince > 60_000L) {
            runCatching { TrackingWatchdog.checkSoon(applicationContext) }
        }
        runCatching { locationManager.removeUpdates(this) }
        fused?.let { f -> runCatching { f.removeLocationUpdates(fusedPrecise); f.removeLocationUpdates(fusedLight) } }
        if (parkedAt != null) runCatching { com.google.android.gms.location.LocationServices.getGeofencingClient(this).removeGeofences(PlayLocation.exitIntent(this)) }
        if (activityActive) runCatching {
            com.google.android.gms.location.ActivityRecognition.getClient(this).removeActivityTransitionUpdates(PlayLocation.activityIntent(this))
        }
        motionSensor?.let { sensor -> runCatching { sensorManager?.cancelTriggerSensor(motionListener, sensor) } }
        stepCounter.stop()
        watchPhoneMotion(false)
        connectivity?.let { manager -> runCatching { manager.unregisterNetworkCallback(networkCallback) } }
        scope.cancel()
        TrackingStatus.update { it.copy(running = false, still = false, boosting = false) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
