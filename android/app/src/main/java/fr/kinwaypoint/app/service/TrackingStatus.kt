package fr.kinwaypoint.app.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class TrackingStatusState(
    val running: Boolean = false,
    /** Dernière position acceptée par le serveur. */
    val lastSentAt: Long? = null,
    /** Résultat du dernier essai d'envoi (null = pas encore d'essai). */
    val lastOk: Boolean? = null,
    val lastError: String? = null,
    /** Positions en attente de réseau, conservées sur le téléphone. */
    val queued: Int = 0,
    val battery: Int? = null,
    val accuracy: Float? = null,
    val sosPending: Boolean = false,
    /** Heure à laquelle le serveur a accepté la dernière alerte SOS. */
    val sosDeliveredAt: Long? = null,
    /** Appareil immobile : GPS coupé, une position toutes les 10 min. */
    val still: Boolean = false,
    /** Pas du jour (podomètre), null si indisponible. */
    val steps: Int? = null,
    /** Activité estimée (still, walking, bike, vehicle). */
    val activity: String? = null,
    /** Vitesse lissée, km/h. */
    val kmh: Double? = null,
    /** Suivi rapproché en cours (mouvement détecté : une position toutes les 15 s). */
    val boosting: Boolean = false,
    /** Économie d'énergie active (Wi-Fi d'une box, ou batterie sous le seuil). */
    val eco: Boolean = false,
    /** Raison de l'économie : « wifi » (Wi-Fi d'une box), « battery » (sous le seuil) ou « schedule » (plage horaire). */
    val ecoReason: String? = null,
    /** Pause programmée par un parent (ex. la nuit) : GPS coupé, pas d'envoi automatique. */
    val paused: Boolean = false,
    /** Heure de reprise du suivi (ms) pendant une pause programmée. */
    val pauseUntil: Long? = null,
    /** En veille dans ce lieu connu (Android surveille la sortie), ou null. */
    val parkedAt: String? = null,
    /** Plage « Vigilance » en cours : suivi renforcé. */
    val watchful: Boolean = false,
    /** « Bien là » pas encore reçu par le serveur (réseau, position…). */
    val checkInPending: Boolean = false,
    /** Heure de réception du dernier « bien là » par le serveur. */
    val checkInDeliveredAt: Long? = null,
)

/** État partagé entre le service de suivi et l'interface (volontairement simple). */
object TrackingStatus {
    private val _state = MutableStateFlow(TrackingStatusState())
    val state: StateFlow<TrackingStatusState> = _state.asStateFlow()

    @Synchronized
    fun update(transform: (TrackingStatusState) -> TrackingStatusState) {
        _state.value = transform(_state.value)
    }
}
