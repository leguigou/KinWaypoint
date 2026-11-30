package fr.kinwaypoint.app.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.NightsStay
import androidx.compose.material.icons.filled.Eco
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.LocationOff
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Info
import androidx.compose.runtime.collectAsState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.kinwaypoint.app.data.SettingsRepository
import fr.kinwaypoint.app.data.TrackingConfig
import fr.kinwaypoint.app.service.TrackingService
import fr.kinwaypoint.app.service.TrackingStatusState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Écran que voit l'enfant : état du suivi et bouton SOS. Rien ne peut y être modifié. */
@Composable
fun ChildHomeScreen(
    config: TrackingConfig,
    status: TrackingStatusState,
    permissions: PermissionSnapshot,
    actions: PlatformActions,
    onOpenSettings: () -> Unit,
    /** Relier ce téléphone (QR ou code), après le PIN parent. */
    onLink: () -> Unit = onOpenSettings,
) {
    val asleep = rememberAsleep()
    val context = LocalContext.current
    var parentsOpen by remember { mutableStateOf(false) }

    // Objectif de pas choisi par les parents (lu sur le serveur via l'accès lecteur), 8 000 sinon.
    var stepGoal by remember { mutableStateOf(fr.kinwaypoint.app.net.DEFAULT_STEP_GOAL) }
    LaunchedEffect(config.apiUrl, config.viewerToken, config.deviceId) {
        if (!config.canSeeParents) return@LaunchedEffect
        val api = fr.kinwaypoint.app.net.TraccarApi(config.apiUrl)
        while (true) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { api.members(config.viewerToken).firstOrNull { it.uniqueId == config.deviceId }?.stepGoal }.getOrNull()
            }?.let { stepGoal = it }
            kotlinx.coroutines.delay(30 * 60_000L)
        }
    }

    if (parentsOpen) {
        ChildParentsMap(config, permissions, actions, onBack = { parentsOpen = false })
        return
    }

    // Cartes hors ligne autour des lieux de la famille (gardés sur ce téléphone).
    LaunchedEffect(Unit) {
        val spots = fr.kinwaypoint.app.service.PlayLocation.knownPlaces(context).map { OfflineMaps.Spot(it.id, it.latitude, it.longitude) }
        if (spots.isNotEmpty()) OfflineMaps.sync(context, spots)
    }

    // Le suivi doit tourner dès qu'il est activé : si Android l'a arrêté, on le relance.
    LaunchedEffect(config, permissions.fineLocation, status.running) {
        if (config.enabled && config.isValid && permissions.fineLocation && !status.running) {
            TrackingService.start(context)
        }
    }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(start = 20.dp, top = 20.dp, end = 20.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BrandMark(size = 44.dp)
                Column(Modifier.weight(1f)) {
                    Text("KinWaypoint", style = MaterialTheme.typography.titleLarge)
                    Text("Ta famille sait où tu es", style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(Icons.Default.Lock, contentDescription = "Réglages parent", tint = Muted)
                }
            }

            // Nouvelle version : bandeau visible aussi par l'enfant (téléchargement et installation).
            UpdateBanner()
            if (config.isValid && !permissions.locationEnabled) LocationOffBanner(actions)

            if (!config.isValid) {
                // Pas encore relié : un seul bouton, le parent scanne ou tape le code.
                SectionCard(container = SoftOrange) {
                    Text("Téléphone pas encore relié", style = MaterialTheme.typography.titleMedium, color = AppTheme.colors.onSoftWarning)
                    Text(
                        "Un parent le relie à la famille avec un QR code ou un code d'invitation. Rien d'autre à régler.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.colors.onSoftWarning.copy(alpha = 0.8f),
                    )
                    Button(onClick = onLink, shape = CircleShape, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                        Icon(Icons.Default.QrCodeScanner, contentDescription = null)
                        Spacer(Modifier.size(10.dp))
                        Text("Relier ce téléphone")
                    }
                }
            } else if (!config.enabled) {
                InfoCard(
                    title = "Suivi arrêté",
                    detail = "Un parent peut le relancer avec le cadenas en haut à droite.",
                    container = SoftOrange,
                    icon = Icons.Default.Schedule,
                )
            } else {
                StatusCard(status = status, permissions = permissions)
            }

            // Écoute en direct en cours : l'enfant le voit toujours.
            val listening by fr.kinwaypoint.app.service.ListenService.active.collectAsState()
            if (listening) {
                InfoCard(
                    title = "🎧 Un parent t'écoute en direct",
                    detail = "Ton micro est partagé pour ta sécurité. Rien n'est enregistré.",
                    container = SoftGreen,
                    icon = androidx.compose.material.icons.Icons.Default.Hearing,
                    tint = AppTheme.colors.success,
                )
            }

            // SOS juste sous l'état du suivi : jamais besoin de faire défiler pour le trouver.
            // Il marche toujours, même téléphone en sommeil.
            if (config.isValid) {
                SosHoldButton(
                    onTrigger = {
                        if (!permissions.fineLocation) {
                            actions.requestLocation()
                        } else {
                            TrackingService.sos(context)
                            Toast.makeText(context, "Alerte SOS déclenchée", Toast.LENGTH_LONG).show()
                        }
                    },
                )
                SosFeedback(status)
            }

            if (config.canSeeParents || (config.isValid && config.enabled)) {
                // Grande carte bien visible, comme sur l'accueil des parents.
                MapHeroCard(
                    status = "Ma famille",
                    online = 0,
                    total = 0,
                    onClick = { parentsOpen = true },
                )
            }

            // En sommeil, rien ne part : pas de faux « message envoyé ».
            if (config.isValid && config.enabled && !asleep) {
                OutlinedButton(
                    onClick = {
                        TrackingService.checkIn(context)
                        Toast.makeText(context, "C'est noté : ta famille va être prévenue", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = CircleShape,
                ) { Text("✅ Je suis bien là") }
                // Où en est le message : en attente (pas de réseau…) ou bien reçu.
                when {
                    status.checkInPending -> Text(
                        "⏳ En attente du réseau : ton message partira tout seul dès que possible.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.colors.onSoftWarning,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center,
                    )
                    status.checkInDeliveredAt?.let { System.currentTimeMillis() - it < 2 * 3600_000L } == true -> Text(
                        "✓ Ta famille a reçu ton message à ${formatHourMinute(status.checkInDeliveredAt!!)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ok,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center,
                    )
                }
            }

            // Transparence : ce que la famille voit de ce téléphone.
            if (config.isValid && config.enabled && !asleep) {
                Text(
                    "Ta famille voit : ta position, ta batterie, tes pas et l'heure de ton dernier déverrouillage.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
            }

            status.steps?.let { steps ->
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        StepGoalRing(steps, stepGoal, MaterialTheme.colorScheme.primary, size = 110.dp)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Mes pas aujourd'hui", style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (steps >= stepGoal) {
                                    "Bravo, objectif atteint ! 🎉"
                                } else {
                                    "Encore ${formatSteps(stepGoal - steps)} pas pour atteindre ${formatSteps(stepGoal)}."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = Muted,
                            )
                        }
                    }
                }
            }

            PermissionWarnings(permissions, actions)

            TextButton(onClick = onOpenSettings, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.size(6.dp))
                Text("Réglages parent")
            }
        }
    }
}

/** Réglages du suivi, accessibles uniquement après saisie du PIN parent. */
@Composable
fun ChildSettingsScreen(
    repository: SettingsRepository,
    config: TrackingConfig,
    status: TrackingStatusState,
    permissions: PermissionSnapshot,
    actions: PlatformActions,
    onClose: () -> Unit,
    onChangePin: () -> Unit,
    onChangeMode: () -> Unit,
    /** Relier de nouveau ce téléphone (QR ou code d'invitation). */
    onRelink: () -> Unit = {},
) {
    val asleep = rememberAsleep()
    val context = LocalContext.current
    val accessExpired = remember(status.lastSentAt) { fr.kinwaypoint.app.service.RemoteActions.accessExpired(context) }
    val scope = rememberCoroutineScope()

    var confirmModeChange by remember { mutableStateOf(false) }

    // Catégorie ouverte (null = liste) ; retour = revenir à la liste, puis verrouiller.
    var category by remember { mutableStateOf<String?>(null) }
    val allowListen by repository.allowListen.collectAsState(initial = true)
    BackHandler { if (category != null) category = null else onClose() }

    fun save(enabled: Boolean, then: () -> Unit = {}) {
        scope.launch {
            // copy : les cadences en mouvement / à l'arrêt réglées par les parents sont conservées.
            // Aucun champ technique ici : la configuration vient du QR code ou du code d'invitation.
            repository.save(config.copy(enabled = enabled))
            then()
        }
    }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(start = 20.dp, top = 20.dp, end = 20.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { if (category != null) category = null else onClose() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = if (category != null) "Retour" else "Verrouiller")
                }
                Column {
                    Text(
                        when (category) {
                            "tracking" -> "Suivi"
                            "listen" -> "Écoute en direct"
                            "security" -> "Sécurité"
                            "about" -> "À propos"
                            "journal" -> "Journal du téléphone"
                            else -> "Réglages parent"
                        },
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Text("Suivi de cet appareil", style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }

            // --- Liste des catégories ------------------------------------------------
            // Check-up du téléphone : tout ce qu'il faut pour un suivi fiable, en un coup d'œil.
            val checks = listOf(
                CheckItem(
                    Icons.Default.QrCodeScanner, "Relié à la famille",
                    if (config.isValid) "Les positions partent vers le serveur familial." else "Pas encore relié : QR code ou code d'invitation.",
                    ok = config.isValid, fixLabel = "Relier", fix = onRelink,
                ),
                CheckItem(
                    Icons.Default.MyLocation, "Suivi actif",
                    when {
                        asleep -> "En sommeil : un parent a désactivé ce téléphone. Le SOS marche toujours."
                        status.running -> "Le suivi tourne en arrière-plan."
                        else -> "Le suivi est arrêté."
                    },
                    // En sommeil, c'est voulu par un parent : rien à corriger ici.
                    ok = asleep || (status.running && config.enabled),
                    fixLabel = "Démarrer",
                    fix = { if (config.isValid) save(enabled = true) { TrackingService.start(context) } else onRelink() },
                ),
                CheckItem(
                    Icons.Default.CloudOff, "Dernier envoi réussi",
                    when {
                        status.lastOk == true && status.lastSentAt != null -> "Position reçue par le serveur ${relativeTime(status.lastSentAt!!)}."
                        status.lastOk == false -> "Échec : ${status.lastError ?: "réseau"}" + if (status.queued > 0) " · ${status.queued} en attente" else ""
                        else -> "Pas encore d'envoi depuis l'ouverture de l'appli."
                    },
                    ok = status.lastOk != false,
                ),
                CheckItem(
                    Icons.Default.Link, "Accès famille",
                    when {
                        !config.canSeeParents -> "Relie de nouveau avec le QR code pour les actions à distance."
                        accessExpired -> "Accès expiré : un parent doit relier ce téléphone de nouveau (QR code ou code)."
                        else -> "Sonnerie, écoute et fréquence à distance possibles."
                    },
                    ok = config.canSeeParents && !accessExpired, fixLabel = "Relier", fix = onRelink,
                ),
                CheckItem(
                    Icons.Default.Sms, "Numéros des parents (SMS de SOS)",
                    fr.kinwaypoint.app.service.SosSms.phones(context).size.let { n ->
                        if (n == 0) "Aucun parent n'a encore renseigné son numéro (Paramètres → Compte sur son téléphone)."
                        else "$n parent${if (n > 1) "s" else ""} prévenu${if (n > 1) "s" else ""} par SMS en cas de SOS."
                    },
                    ok = fr.kinwaypoint.app.service.SosSms.phones(context).isNotEmpty(),
                    optional = true,
                ),
            ) + permissionChecks(permissions, actions, withListen = allowListen)
            var checkupOpen by remember { mutableStateOf(false) }
            if (checkupOpen) CheckupDialog("Check-up du téléphone", checks, onDismiss = { checkupOpen = false })

            if (category == null) {
                CheckupRow(checks) { checkupOpen = true }
                UpdateBanner()
                SectionCard {
                    ChildCategoryRow(Icons.Default.MyLocation, MaterialTheme.colorScheme.primary, "Suivi",
                        when {
                            !config.isValid -> "Non configuré"
                            asleep -> "En sommeil"
                            status.running -> "Actif · fréquence adaptée"
                            else -> "Arrêté"
                        }) { category = "tracking" }
                    ChildCategoryRow(Icons.Default.Hearing, AppTheme.colors.listen, "Écoute en direct",
                        when {
                            !allowListen -> "Désactivée"
                            !permissions.microphone || !permissions.overlay -> "Autorisations à donner"
                            else -> "Autorisée"
                        }) { category = "listen" }
                    ChildCategoryRow(Icons.Default.Lock, MaterialTheme.colorScheme.primary, "Sécurité", "Code PIN parent, mode de l'appareil") { category = "security" }
                    ChildCategoryRow(Icons.AutoMirrored.Filled.ReceiptLong, Muted, "Journal du téléphone", "Veille, sorties de lieu, voiture, pause…") { category = "journal" }
                    ChildCategoryRow(Icons.Default.Info, Muted, "À propos", "Version ${fr.kinwaypoint.app.BuildConfig.VERSION_NAME}") { category = "about" }
                }
            }

            if (category == "tracking") {
            StatusCard(status = status, permissions = permissions)

            SectionCard {
                Text(if (config.isValid) "Téléphone relié à la famille" else "Téléphone pas encore relié", style = MaterialTheme.typography.titleMedium)
                Text(
                    "La liaison se fait avec le QR code ou le code d'invitation d'un parent : aucune adresse ni clé à saisir.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
                OutlinedButton(onClick = onRelink, modifier = Modifier.fillMaxWidth(), shape = CircleShape) {
                    Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text(if (config.isValid) "Relier de nouveau" else "Relier ce téléphone")
                }
            }

            PermissionWarnings(permissions, actions)

            // En sommeil, « Démarrer » ne ferait rien : on explique plutôt comment le réveiller.
            if (asleep) {
                InfoCard(
                    title = "Téléphone en sommeil",
                    detail = "Un parent l'a désactivé (Paramètres → Famille sur son téléphone). Il se réveille tout seul dès qu'il est réactivé. Le SOS marche toujours.",
                    container = AppTheme.colors.softPrimary,
                    icon = Icons.Default.Bedtime,
                )
            } else Button(
                onClick = {
                    when {
                        !config.isValid -> onRelink()
                        !permissions.fineLocation -> actions.requestLocation()
                        else -> save(enabled = true) {
                            // Redémarrage pour prendre en compte la nouvelle configuration.
                            TrackingService.stop(context)
                            TrackingService.start(context)
                            Toast.makeText(context, "Suivi actif", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().height(56.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = AppTheme.colors.success, contentColor = Color.White),
            ) { Text(if (status.running) "Redémarrer le suivi" else "Démarrer le suivi") }

            if (status.running || config.enabled) {
                FilledTonalButton(
                    onClick = { save(enabled = false) { TrackingService.stop(context) } },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = CircleShape,
                ) { Text("Arrêter le suivi") }
            }

            }

            if (category == "listen") {
            // --- Écoute en direct par un parent ---------------------------------------
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("Écoute en direct par un parent", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Un parent peut écouter le micro de ce téléphone. C'est toujours visible ici " +
                                "(écran « Un parent t'écoute » et notification permanente). Rien n'est enregistré. " +
                                "Deux autorisations sont indispensables : le micro, et « afficher par-dessus les autres applis ».",
                            style = MaterialTheme.typography.bodySmall,
                            color = Muted,
                        )
                    }
                    androidx.compose.material3.Switch(
                        checked = allowListen,
                        onCheckedChange = { on -> scope.launch { repository.setAllowListen(on) } },
                    )
                }
            }
            // Autorisations indispensables tant qu'elles manquent : l'avertissement
            // et le bouton restent affichés pour ne pas les oublier à la configuration.
            if (allowListen && !permissions.microphone) {
                PermissionRow(
                    "Micro à autoriser (indispensable)",
                    "Sans accès au micro, l'écoute en direct ne peut pas fonctionner.",
                    "Autoriser le micro",
                    actions.requestMicrophone,
                )
            }
            if (allowListen && !permissions.overlay) {
                PermissionRow(
                    "Affichage par-dessus à autoriser (indispensable)",
                    "Sans cette autorisation, l'écoute ne démarre pas toute seule : l'enfant devrait toucher une " +
                        "notification. Avec, l'écran « Un parent t'écoute » s'ouvre et le micro démarre sans qu'il touche le téléphone.",
                    "Autoriser l'affichage par-dessus",
                    actions.openOverlaySettings,
                )
            }

            }

            if (category == "security") {
            SectionCard {
                Text("Sécurité", style = MaterialTheme.typography.titleMedium)
                OutlinedButton(onClick = onChangePin, modifier = Modifier.fillMaxWidth(), shape = CircleShape) {
                    Text("Modifier le code PIN parent")
                }
                OutlinedButton(onClick = { confirmModeChange = true }, modifier = Modifier.fillMaxWidth(), shape = CircleShape) {
                    Text("Changer le mode de l'appareil")
                }
            }

            }

            if (category == "journal") JournalContent()

            if (category == "about") {
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        BrandMark(size = 52.dp)
                        Column(Modifier.weight(1f)) {
                            Text("KinWaypoint", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Version ${fr.kinwaypoint.app.BuildConfig.VERSION_NAME} (${fr.kinwaypoint.app.BuildConfig.VERSION_CODE})",
                                style = MaterialTheme.typography.bodySmall,
                                color = Muted,
                            )
                        }
                    }
                }
                UpdateBanner()
            }

            if (category == null) {
            TextButton(onClick = onClose, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.size(6.dp))
                Text("Terminé — verrouiller")
            }
            }
        }
    }

    if (confirmModeChange) {
        AlertDialog(
            onDismissRequest = { confirmModeChange = false },
            title = { Text("Changer de mode ?") },
            text = { Text("Le suivi de cet appareil sera arrêté. Le code PIN est conservé.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmModeChange = false
                    TrackingService.stop(context)
                    onChangeMode()
                }) { Text("Changer") }
            },
            dismissButton = { TextButton(onClick = { confirmModeChange = false }) { Text("Annuler") } },
        )
    }
}

/**
 * Gros bouton SOS rond à maintenir 3 secondes : évite les déclenchements
 * accidentels (poche, petit frère…). Un anneau se remplit, vibration à l'envoi.
 * Au repos, un halo pulse doucement pour qu'on le repère tout de suite.
 */
@Composable
fun SosHoldButton(onTrigger: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val trigger by rememberUpdatedState(onTrigger)
    val colors = AppTheme.colors
    val ring = MaterialTheme.colorScheme.secondary

    val pulse = rememberInfiniteTransition(label = "pulse")
    val halo by pulse.animateFloat(
        initialValue = 1f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(tween(1400), RepeatMode.Reverse),
        label = "halo",
    )

    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(250.dp)) {
            // Halo pulsant
            Box(
                Modifier.size(200.dp).scale(if (progress.value > 0f) 1f else halo).clip(CircleShape)
                    .background(colors.danger.copy(alpha = 0.12f)),
            )
            // Anneau de progression de l'appui
            Canvas(Modifier.size(236.dp)) {
                val stroke = 10.dp.toPx()
                drawArc(
                    color = ring.copy(alpha = 0.15f),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(stroke / 2, stroke / 2),
                    size = Size(size.width - stroke, size.height - stroke),
                    style = Stroke(stroke),
                )
                drawArc(
                    color = ring,
                    startAngle = -90f,
                    sweepAngle = 360f * progress.value,
                    useCenter = false,
                    topLeft = Offset(stroke / 2, stroke / 2),
                    size = Size(size.width - stroke, size.height - stroke),
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
            // Bouton
            Box(
                modifier = Modifier
                    .size(184.dp)
                    .scale(1f - 0.05f * progress.value)
                    .shadow(16.dp, CircleShape, ambientColor = colors.danger, spotColor = colors.danger)
                    .clip(CircleShape)
                    .background(Brush.linearGradient(colors.sosGradient))
                    // Lecteur d'écran (TalkBack) : un appui long déclenche l'alerte, avec une description claire.
                    .semantics {
                        role = androidx.compose.ui.semantics.Role.Button
                        contentDescription = "Bouton SOS. Appui long pour prévenir ta famille avec ta position."
                        onLongClick(label = "Envoyer une alerte SOS") { trigger(); true }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onPress = {
                                val job = scope.launch {
                                    progress.snapTo(0f)
                                    progress.animateTo(1f, tween(durationMillis = 3000, easing = LinearEasing))
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    trigger()
                                }
                                tryAwaitRelease()
                                job.cancel()
                                scope.launch { progress.animateTo(0f, tween(durationMillis = 300)) }
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("SOS", color = Color.White, fontSize = 46.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 2.sp)
                    Text(
                        if (progress.value > 0f) "Continue d'appuyer…" else "Maintenir 3 s",
                        color = Color.White.copy(alpha = 0.9f),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
        Text(
            "En cas de danger, maintiens le bouton : ta famille est prévenue avec ta position.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 24.dp),
        )
    }
}

@Composable
private fun SosFeedback(status: TrackingStatusState) {
    val context = LocalContext.current
    val ackState by fr.kinwaypoint.app.service.SosAck.ackFlow(context).collectAsState()
    val sosAt by fr.kinwaypoint.app.service.SosAck.sosFlow(context).collectAsState()
    // Accusé valable seulement pour le dernier SOS (pas un ancien).
    val ack = ackState?.takeIf { sosAt > 0 && it.at >= sosAt && System.currentTimeMillis() - sosAt < 24 * 3600_000L }
    when {
        status.sosPending -> InfoCard(
            title = "Alerte SOS en cours d'envoi…",
            detail = "Elle partira dès que le réseau le permet. Garde le téléphone avec toi.",
            container = SoftRed,
            icon = Icons.Default.Warning,
            tint = Danger,
        )
        // Un parent a ouvert l'alerte : on le dit (rassurant), et les relances s'arrêtent.
        ack != null -> InfoCard(
            title = "${ack.by} a vu ton alerte",
            detail = "À ${formatHourMinute(ack.at)}. Ta famille s'occupe de toi : garde le téléphone avec toi.",
            container = AppTheme.colors.softSuccess,
            icon = Icons.Default.CheckCircle,
            tint = Ok,
        )
        status.sosDeliveredAt != null -> InfoCard(
            title = "Alerte SOS reçue à ${formatTime(status.sosDeliveredAt)}",
            detail = "Ta famille a été prévenue. Si personne ne la voit, elle sera relancée toute seule dans 5 min.",
            container = AppTheme.colors.softSuccess,
            icon = Icons.Default.CheckCircle,
            tint = Ok,
        )
    }
}

/** Bandeau d'état du suivi, en dégradé, avec des pastilles d'information. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun StatusCard(status: TrackingStatusState, permissions: PermissionSnapshot) {
    val asleep = rememberAsleep()
    val (icon, title) = when {
        asleep -> Icons.Default.Bedtime to "En sommeil"
        status.running && status.paused -> Icons.Default.NightsStay to "Pause programmée"
        !status.running -> Icons.Default.PauseCircle to "Suivi arrêté"
        status.lastOk == false -> Icons.Default.CloudOff to "En attente de réseau"
        status.lastSentAt == null -> Icons.Default.MyLocation to "Recherche d'une position…"
        status.still -> Icons.Default.CheckCircle to "Suivi actif · à l'arrêt"
        else -> Icons.Default.CheckCircle to "Suivi actif"
    }
    val gradient = when {
        asleep -> listOf(Color(0xFF3B3F73), Color(0xFF6366F1))
        status.running && status.paused -> listOf(Color(0xFF3B3F73), Color(0xFF7C4DE0))
        !status.running -> listOf(Color(0xFF6B6F86), Color(0xFF8A8EA6))
        status.lastOk == false -> AppTheme.colors.warningGradient
        else -> AppTheme.colors.heroGradient
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(10.dp, MaterialTheme.shapes.large, ambientColor = gradient.first(), spotColor = gradient.first())
            .clip(MaterialTheme.shapes.large)
            .background(Brush.linearGradient(gradient))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.size(44.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.2f)),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, contentDescription = null, tint = Color.White) }
            Column {
                Text(title, color = Color.White, style = MaterialTheme.typography.titleLarge)
                if (!asleep) status.lastSentAt?.let {
                    Text("Dernier envoi à ${formatTime(it)}", color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (!asleep && status.running && status.paused) {
            // Pause programmée par un parent (ex. la nuit) : on dit quand ça reprend.
            Text(
                (status.pauseUntil?.let { "Reprise à ${formatHourMinute(it)}. " } ?: "") +
                    "Ta famille a programmé une pause : rien n'est envoyé. Le bouton SOS marche toujours.",
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
            )
        } else if (asleep) {
            // Transparence : on dit clairement pourquoi rien ne part, et que le SOS reste possible.
            Text(
                "Un parent a désactivé ce téléphone : il n'envoie plus rien (ni position, ni pas, ni alertes). " +
                    "Le bouton SOS marche toujours.",
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
        androidx.compose.foundation.layout.FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            status.battery?.let { HeroChip(Icons.Default.BatteryFull, "$it %") }
            status.steps?.let { HeroChip(Icons.AutoMirrored.Filled.DirectionsWalk, "${formatSteps(it)} pas") }
            activityLabel(status.activity, status.kmh)?.let { HeroChip(Icons.Default.Speed, it) }
            status.accuracy?.let { HeroChip(Icons.Default.GpsFixed, "± ${it.toInt()} m") }
            if (status.running && status.still) HeroChip(Icons.Default.Schedule, "toutes les 10 min")
            if (status.running && status.boosting) HeroChip(Icons.Default.MyLocation, "suivi rapproché")
            // Économie d'énergie visible sur le téléphone lui-même (et sa raison) : la feuille verte
            // côté parents n'apparaît qu'avec la position suivante.
            // En veille dans un lieu connu : aucune mesure, Android prévient à la sortie.
            status.parkedAt?.let { place -> if (status.running) HeroChip(Icons.Default.Home, "à $place · veille") }
            if (status.running && status.watchful) HeroChip(Icons.Default.MyLocation, "suivi renforcé (plage horaire)")
            if (status.running && status.eco) {
                HeroChip(
                    Icons.Default.Eco,
                    when (status.ecoReason) {
                        "wifi" -> "économie · Wi-Fi de la maison"
                        "schedule" -> "économie · plage horaire"
                        else -> "économie · batterie faible"
                    },
                )
            }
        }
        if (status.queued > 0) {
            Text(if (status.queued == 1) "1 position gardée en attendant le réseau" else "${status.queued} positions gardées en attendant le réseau", color = Color.White, style = MaterialTheme.typography.bodySmall)
        }
        if (status.lastOk == false && status.lastError != null) {
            Text("${status.lastError}", color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.bodySmall)
        }
        if (!permissions.notifications) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.NotificationsOff, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                Text("Notifications désactivées : le suivi peut être interrompu.", color = Color.White, style = MaterialTheme.typography.bodySmall)
            }
        }
        }
    }
}

@Composable
private fun HeroChip(icon: ImageVector, text: String) {
    Row(
        modifier = Modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.18f)).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
        Text(text, color = Color.White, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
fun PermissionWarnings(permissions: PermissionSnapshot, actions: PlatformActions) {
    if (!permissions.fineLocation) {
        PermissionRow("Localisation requise", "Sans elle, aucun suivi n'est possible.", "Autoriser", actions.requestLocation)
    } else if (!permissions.backgroundLocation) {
        PermissionRow(
            "Localisation en arrière-plan",
            "Choisir « Toujours autoriser » dans les réglages de l'app.",
            "Ouvrir",
            actions.openAppSettings,
        )
    }
    if (permissions.fineLocation && !permissions.activityRecognition) {
        PermissionRow(
            "Activité physique (podomètre)",
            "Compte les pas du jour et détecte la marche pour un suivi plus précis.",
            "Autoriser",
            actions.requestLocation,
        )
    }
    if (permissions.fineLocation && !permissions.dndAccess) {
        PermissionRow(
            "Sonner même en « Ne pas déranger »",
            "Pour que « Faire sonner » s'entende aussi en mode Ne pas déranger : autorise KinWaypoint dans « Accès Ne pas déranger ».",
            "Autoriser",
            actions.openDndSettings,
        )
    }
    if (permissions.batteryOptimized) {
        PermissionRow(
            "Optimisation batterie active",
            "Android peut couper le suivi écran éteint.",
            "Désactiver",
            actions.openBatterySettings,
        )
    }
}

@Composable
private fun PermissionRow(label: String, detail: String, action: String, onClick: () -> Unit) {
    SectionCard(container = SoftOrange) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            IconBadge(Icons.Default.Warning, Warning, size = 40.dp)
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.titleSmall, color = AppTheme.colors.onSoftWarning)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = AppTheme.colors.onSoftWarning.copy(alpha = 0.8f))
            }
        }
        FilledTonalButton(onClick = onClick, shape = CircleShape) { Text(action) }
    }
}

@Composable
fun InfoCard(
    title: String,
    detail: String,
    container: Color,
    icon: ImageVector? = null,
    tint: Color = MaterialTheme.colorScheme.primary,
) {
    SectionCard(container = container) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (icon != null) IconBadge(icon, tint, size = 40.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
    }
}

/**
 * Carte de la famille vue depuis le téléphone d'un enfant (compte en lecture seule) :
 * les autres enfants, et les parents qui partagent leur position hors mode fantôme.
 * C'est le serveur qui filtre, pas l'appli.
 */
@Composable
private fun ChildParentsMap(
    config: TrackingConfig,
    permissions: PermissionSnapshot,
    actions: PlatformActions,
    onBack: () -> Unit,
) {
    // Adresse de secours sans accès « Ma famille » : aucun appel n'est fait dans ce cas.
    val api = remember(config.apiUrl) { fr.kinwaypoint.app.net.TraccarApi(config.apiUrl.ifBlank { "https://localhost" }) }
    var parents by remember { mutableStateOf<List<fr.kinwaypoint.app.net.Member>>(emptyList()) }
    var places by remember { mutableStateOf<List<fr.kinwaypoint.app.net.Place>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }

    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(api) {
        // Sans accès « Ma famille » (ancien QR code), la carte montre seulement « Moi ».
        if (!config.canSeeParents) return@LaunchedEffect
        while (true) {
            // Rien à recharger tant que l'appli est en arrière-plan.
            lifecycle.currentStateFlow.first { it.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { api.members(config.viewerToken) }
            }.onSuccess { parents = it; error = null }
                .onFailure { error = friendlyError(it, "Serveur injoignable") }
            // Lieux (maison, école…) partagés par les parents ; absents si non partagés.
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { api.places(config.viewerToken) }
            }.onSuccess { places = it }
            kotlinx.coroutines.delay(30_000)
        }
    }
    val photos = rememberMemberPhotos(api, config.viewerToken, parents)

    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
        FamilyMapScreen(
            members = parents,
            photos = photos,
            focusId = null,
            permissions = permissions,
            actions = actions,
            onBack = onBack,
            title = "Ma famille",
            places = places,
            // Son propre appareil apparaît comme « Moi » (toujours, pour se situer).
            ownDeviceId = parents.firstOrNull { it.uniqueId == config.deviceId }?.id ?: 0L,
        )
        val message = when {
            !config.canSeeParents -> "Tu te vois sur la carte. Pour voir ta famille, un parent doit rescanner ton QR code."
            error != null -> error
            parents.none { it.position != null && it.uniqueId != config.deviceId && !it.hidden } -> "Personne d'autre ne partage sa position pour le moment."
            else -> null
        }
        // En haut, sous la barre : la carte (et « Moi ») reste visible.
        message?.let {
            androidx.compose.foundation.layout.Box(
                Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(start = 16.dp, end = 16.dp, top = 72.dp),
            ) { InfoCard(title = "Ma famille", detail = it, container = CardSurface, icon = Icons.Default.People) }
        }
    }
}

/** Ligne de catégorie des réglages enfant : icône teintée, titre, résumé, chevron. */
@Composable
private fun ChildCategoryRow(icon: ImageVector, tint: Color, title: String, summary: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        IconBadge(icon, tint, size = 42.dp)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Muted)
    }
}


/**
 * Bandeau bien visible quand l'interrupteur « Localisation » du téléphone est
 * éteint : plus aucune position ne part. « Activer » ouvre le réglage Android.
 */
@Composable
fun LocationOffBanner(actions: PlatformActions, who: String = "ta position") {
    SectionCard(container = SoftRed) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            IconBadge(Icons.Default.LocationOff, Danger, size = 44.dp)
            Column(Modifier.weight(1f)) {
                Text("Localisation désactivée", style = MaterialTheme.typography.titleMedium, color = Danger)
                Text(
                    "La localisation du téléphone est éteinte : $who n'est plus envoyée à la famille.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppTheme.colors.onSoftWarning.copy(alpha = 0.85f),
                )
            }
        }
        Button(
            onClick = actions.openLocationSettings,
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(containerColor = Danger, contentColor = Color.White),
        ) {
            Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text("Activer la localisation", fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        }
    }
}

/** Téléphone mis en sommeil par un parent (membre désactivé), suivi en direct. */
@Composable
internal fun rememberAsleep(): Boolean =
    fr.kinwaypoint.app.service.Sleep.flow(LocalContext.current).collectAsState().value == true
