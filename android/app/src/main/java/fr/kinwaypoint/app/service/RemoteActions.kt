package fr.kinwaypoint.app.service

import android.content.Context
import android.util.Log
import fr.kinwaypoint.app.data.AppMode
import fr.kinwaypoint.app.data.SettingsRepository
import fr.kinwaypoint.app.net.AudioRelay
import fr.kinwaypoint.app.net.TraccarApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Demandes d'un parent pour CE téléphone (faire sonner, écoute en direct),
 * posées en attributs sur son appareil Traccar (kwRing, kwListen).
 *
 * Pourquoi pas une commande Traccar ? Dès qu'un téléphone a un jeton Firebase,
 * Traccar transmet toutes les commandes par Firebase avec leur seul type, sans
 * leur contenu : « ring » ou la salle d'écoute se perdaient. Le message Firebase
 * sert donc de réveil, et le téléphone vient lire la demande ici.
 *
 * Lecture avec le jeton parent (téléphone parent qui partage sa position) ou le
 * jeton lecteur des enfants (téléphone enfant configuré avec l'accès famille).
 */
object RemoteActions {
    /** Réglage reçu d'un parent : journal Android + journal du téléphone. */
    private fun note(context: Context, message: String) {
        Log.i(TAG, message)
        DiagLog.add(context, message)
    }

    private const val TAG = "KinWaypoint"
    private const val MAX_AGE_MS = 3 * 60_000L
    @Volatile private var lastCheck = 0L
    // Une seule lecture à la fois (réveil Firebase, sonnerie toutes les 3 s, après un envoi) :
    // deux lectures simultanées lançaient deux fois la même écoute, et la 2e coupait la 1re.
    private val lock = Mutex()
    private const val PREFS = "remote_actions"
    private const val KEY_AUTH_FAILED = "authFailedAt"

    /**
     * Accès famille refusé par le serveur (jeton lecteur expiré ou révoqué) : le téléphone
     * ne lit plus rien à distance, ni la réactivation après une mise en sommeil. Affiché
     * dans le check-up de l'enfant (« Relier de nouveau »).
     */
    fun accessExpired(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_AUTH_FAILED, 0L) > 0L

    /** Nouvelle liaison ou changement de mode : on repart d'un état propre. */
    fun resetHealth(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_AUTH_FAILED).apply()
    }

    /**
     * À appeler au réveil Firebase (force = true), après chaque envoi de position et,
     * en sommeil, par le chien de garde (seule façon de savoir qu'on a été réactivé).
     */
    suspend fun check(context: Context, force: Boolean = false) {
        if (!force && System.currentTimeMillis() - lastCheck < 60_000L) return
        lock.withLock { checkLocked(context, force) }
    }

    private suspend fun checkLocked(context: Context, force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastCheck < 60_000L) return
        lastCheck = now
        val repository = SettingsRepository(context.applicationContext)
        val tracking = repository.config.first()
        if (tracking.deviceId.isBlank()) return
        val parent = repository.parent.first()
        val (apiUrl, token) = when {
            repository.mode.first() == AppMode.PARENT && parent.isConnected -> parent.apiUrl to parent.token
            tracking.canSeeParents -> tracking.apiUrl to tracking.viewerToken
            else -> return
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val device = runCatching { TraccarApi(apiUrl).ownDevice(token, tracking.deviceId) }
            .onFailure {
                Log.w(TAG, "demandes à distance illisibles : ${it.message}")
                if (it is fr.kinwaypoint.app.net.AuthException) prefs.edit().putLong(KEY_AUTH_FAILED, now).apply()
            }
            .getOrNull() ?: return
        prefs.edit().remove(KEY_AUTH_FAILED).apply()
        val attrs = device.optJSONObject("attributes") ?: org.json.JSONObject()

        // Accès famille renouvelé par un parent avant expiration (attribut kwViewer) :
        // sans lui, le téléphone ne pourrait plus rien lire au bout d'un an, pas même
        // sa réactivation après une mise en sommeil.
        val freshViewer = attrs.optString("kwViewer")
        if (freshViewer.isNotBlank() && repository.mode.first() == AppMode.CHILD) {
            val cfg = repository.config.first()
            if (cfg.viewerToken != freshViewer) {
                repository.save(cfg.copy(viewerToken = freshViewer))
                note(context, "accès famille renouvelé par un parent")
            }
        }

        // SMS de secours : numéros des parents et prénom, gardés pour un SOS sans Internet.
        SosSms.remember(context.applicationContext, device.optString("name"), attrs.optString("kwSosPhones"))

        // Membre désactivé par un parent : le téléphone se met en sommeil et n'émet plus
        // rien (sauf un SOS). Réactivé : le suivi repart. Juste après un SOS, on reste éveillé.
        val app = context.applicationContext
        val shouldSleep = attrs.optBoolean("kwHidden", false) && !Sleep.sosRecently(app)
        if (shouldSleep != Sleep.isAsleep(app)) {
            Sleep.set(app, shouldSleep)
            if (shouldSleep) {
                note(context, "membre désactivé par un parent : mise en sommeil")
                TrackingService.stop(app)
            } else {
                note(context, "membre réactivé par un parent : reprise du suivi")
                val cfg = repository.config.first()
                if (cfg.enabled && cfg.isValid) runCatching { TrackingService.start(app) }
                    .onFailure { Log.w(TAG, "reprise du suivi refusée par Android", it) }
            }
        }
        // En sommeil : aucune autre demande (sonnerie, écoute, cadences) n'est traitée.
        if (shouldSleep) return

        // Cadences réglées par un parent (kwIntNormal / kwIntMoving / kwIntStill).
        val normal = attrs.optInt("kwIntNormal", 0)
        val moving = attrs.optInt("kwIntMoving", 0)
        val still = attrs.optInt("kwIntStill", 0)
        if (normal > 0 && moving > 0 && still > 0) {
            val current = repository.config.first()
            if (current.intervalSeconds != normal || current.movingSeconds != moving || current.stillSeconds != still) {
                repository.save(current.copy(intervalSeconds = normal, movingSeconds = moving, stillSeconds = still))
                note(context, "cadences reçues des parents : $normal s / $moving s / $still s")
                TrackingService.reload(context.applicationContext)
            }
        }

        // Économie d'énergie : seuil de batterie choisi par un parent pour toute la famille.
        val saverBelow = attrs.optInt("kwSaverBelow", 0).coerceIn(0, 100)
        val currentCfg = repository.config.first()
        if (currentCfg.saverBelow != saverBelow) {
            repository.save(currentCfg.copy(saverBelow = saverBelow))
            note(context, "économie d'énergie reçue des parents : sous $saverBelow %")
            TrackingService.reload(context.applicationContext)
        }

        // Plages horaires (pause la nuit, économie à l'école…) réglées par un parent.
        val schedule = attrs.optString("kwSchedule")
        val cfgNow = repository.config.first()
        if (cfgNow.schedule != schedule) {
            repository.save(cfgNow.copy(schedule = schedule))
            note(context, "plages horaires reçues des parents")
            TrackingService.reload(context.applicationContext)
        }

        // Lieux connus (maison, école…) gardés sur le téléphone, toutes les 6 h au plus : en
        // veille dans l'un d'eux, Android prévient à la sortie (moins de mesures, moins de batterie).
        if (now - PlayLocation.placesSavedAt(app) > 6 * 3600 * 1000L) {
            runCatching { TraccarApi(apiUrl).places(token) }.onSuccess { places ->
                PlayLocation.savePlaces(app, places.map { PlayLocation.KnownPlace(it.id, it.name, it.latitude, it.longitude, it.radius, it.ssid) })
            }
        }

        // « Un parent a vu ton alerte » (accusé de SOS posé par l'appli d'un parent).
        attrs.optString("kwSosAck").takeIf { it.isNotBlank() }?.let { SosAck.receive(app, it) }

        // Arrêt de la sonnerie demandé par un parent (plus récent que la demande de sonner).
        val ring = attrs.optLong("kwRing", 0L)
        val ringStop = attrs.optLong("kwRingStop", 0L)
        if (ringStop > prefs.getLong("ringStop", 0L) && now - ringStop in -60_000L..MAX_AGE_MS) {
            prefs.edit().putLong("ringStop", ringStop).apply()
            note(context, "demande à distance : arrêter la sonnerie")
            RingAlarm.stop(context.applicationContext)
        }

        // Sonnerie : demande récente, pas encore traitée, et pas annulée depuis.
        if (ring > ringStop && ring > prefs.getLong("ring", 0L) && ring > RingAlarm.lastStoppedAt &&
            now - ring in -60_000L..MAX_AGE_MS
        ) {
            prefs.edit().putLong("ring", ring).apply()
            note(context, "demande à distance : faire sonner")
            RingAlarm.start(context.applicationContext)
        }

        // Écoute en direct : commande horodatée (2 min), une seule fois par salle.
        AudioRelay.parse(attrs.optString("kwListen"))?.let { request ->
            if (prefs.getString("listenRoom", null) != request.room) {
                prefs.edit().putString("listenRoom", request.room).apply()
                note(context, "demande à distance : écoute en direct")
                ListenService.request(context.applicationContext, request.room, request.secret)
            }
        }
    }
}
