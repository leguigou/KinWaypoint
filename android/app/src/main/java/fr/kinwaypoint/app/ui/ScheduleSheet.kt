package fr.kinwaypoint.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Eco
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fr.kinwaypoint.app.net.Member
import fr.kinwaypoint.app.net.PlaceSchedule
import fr.kinwaypoint.app.net.SlotMode
import fr.kinwaypoint.app.net.TrackingSlot

/** Suggestions prêtes à l'emploi, comme les réveils d'un téléphone. */
private val NightPreset = TrackingSlot((1..7).toSet(), 22 * 60, 7 * 60, SlotMode.PAUSE)
private val SchoolPreset = TrackingSlot((1..5).toSet(), 8 * 60 + 30, 16 * 60 + 30, SlotMode.ECO)
/** Pause de midi : l'enfant peut sortir de l'école, on regarde plus souvent. */
private val LunchPreset = TrackingSlot((1..5).toSet(), 12 * 60, 14 * 60, SlotMode.ACTIVE)

/** « tous les jours 22:00–07:00 » (même libellé que les horaires des lieux). */
fun TrackingSlot.label(): String = PlaceSchedule(days, fromMinutes, toMinutes).label()

/** Couleur et icône d'un mode : violet lune pour la pause, vert feuille pour l'économie. */
@Composable
private fun SlotMode.tint(): Color = when (this) {
    SlotMode.PAUSE -> AppTheme.colors.listen
    SlotMode.ECO -> EcoGreen
    SlotMode.ACTIVE -> AppTheme.colors.warningStrong
}
private fun SlotMode.icon() = when (this) {
    SlotMode.PAUSE -> Icons.Default.Bedtime
    SlotMode.ECO -> Icons.Default.Eco
    SlotMode.ACTIVE -> Icons.Default.Visibility
}
fun SlotMode.title() = when (this) {
    SlotMode.PAUSE -> "Pause"
    SlotMode.ECO -> "Économie"
    SlotMode.ACTIVE -> "Vigilance"
}

/**
 * Plages horaires d'un membre : la nuit en pause, les heures d'école en économie…
 * Liste façon « réveils », suggestions, et éditeur (mode, jours, heures).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ScheduleSheet(
    member: Member,
    /** Nombre d'autres enfants à qui appliquer les mêmes plages (0 = pas de proposition). */
    otherChildren: Int,
    onDismiss: () -> Unit,
    onSave: (slots: List<TrackingSlot>, applyToOthers: Boolean) -> Unit,
) {
    val slots = remember { mutableStateListOf<TrackingSlot>().apply { addAll(member.schedule) } }
    // null = liste ; -1 = nouvelle plage ; sinon index de la plage modifiée.
    var editing by remember { mutableStateOf<Int?>(null) }
    var mode by remember { mutableStateOf(SlotMode.PAUSE) }
    var days by remember { mutableStateOf((1..7).toSet()) }
    var from by remember { mutableIntStateOf(22 * 60) }
    var to by remember { mutableIntStateOf(7 * 60) }
    var picking by remember { mutableStateOf<String?>(null) }
    var applyToOthers by remember { mutableStateOf(false) }

    fun edit(index: Int, slot: TrackingSlot) {
        editing = index; mode = slot.mode; days = slot.days; from = slot.fromMinutes; to = slot.toMinutes
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconBadge(Icons.Default.Schedule, MaterialTheme.colorScheme.primary, size = 44.dp)
                Column(Modifier.weight(1f)) {
                    Text("Plages horaires", style = MaterialTheme.typography.titleLarge)
                    Text(member.name, style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
            Text(
                "Comme des réveils : la nuit en pause (GPS coupé, rien n'est envoyé), les heures d'école en économie, " +
                    "la pause de midi en vigilance (suivi renforcé). " +
                    "Le reste du temps, suivi normal. Le SOS, « bien là » et ton actualisation marchent toujours.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )

            if (editing == null) {
                // --- Liste des plages ---------------------------------------------------
                if (slots.isEmpty()) {
                    SectionCard {
                        Text("Aucune plage : suivi normal toute la journée.", style = MaterialTheme.typography.bodyMedium, color = Muted)
                    }
                }
                slots.forEachIndexed { index, slot ->
                    SectionCard {
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                                .clickable(onClickLabel = "Modifier la plage") { edit(index, slot) },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            IconBadge(slot.mode.icon(), slot.mode.tint(), size = 42.dp)
                            Column(Modifier.weight(1f)) {
                                Text(slot.mode.title(), style = MaterialTheme.typography.titleSmall)
                                Text(slot.label(), style = MaterialTheme.typography.bodySmall, color = Muted)
                            }
                            IconButton(onClick = { slots.removeAt(index) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Supprimer la plage", tint = Danger)
                            }
                        }
                    }
                }
                // Suggestions (seulement celles pas encore ajoutées).
                val suggestions = listOf(
                    "🌙 Nuit · 22:00 → 07:00" to NightPreset,
                    "🏫 École · lun–ven 08:30 → 16:30" to SchoolPreset,
                    "👀 Midi · lun–ven 12:00 → 14:00" to LunchPreset,
                )
                    .filter { (_, preset) -> preset !in slots }
                if (suggestions.isNotEmpty()) {
                    Text("Suggestions", style = MaterialTheme.typography.labelLarge, color = Muted)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        suggestions.forEach { (label, preset) ->
                            FilterChip(selected = false, onClick = { slots.add(preset) }, label = { Text(label, maxLines = 1) })
                        }
                    }
                }
                OutlinedButton(
                    onClick = { edit(-1, TrackingSlot((1..7).toSet(), 22 * 60, 7 * 60, SlotMode.PAUSE)) },
                    shape = CircleShape,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text("Ajouter une plage")
                }

                if (otherChildren > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text("Appliquer aussi aux autres enfants", style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (otherChildren == 1) "1 autre enfant aura les mêmes plages." else "$otherChildren autres enfants auront les mêmes plages.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Muted,
                            )
                        }
                        Switch(checked = applyToOthers, onCheckedChange = { applyToOthers = it })
                    }
                }
                Button(
                    onClick = { onSave(slots.toList(), applyToOthers) },
                    shape = CircleShape,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) { Text("Enregistrer") }
            } else {
                // --- Éditeur d'une plage ------------------------------------------------
                SectionCard {
                    Text("Mode", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        SlotMode.entries.forEach { m ->
                            FilterChip(
                                selected = mode == m,
                                onClick = { mode = m },
                                leadingIcon = { Icon(m.icon(), contentDescription = null, tint = m.tint(), modifier = Modifier.size(18.dp)) },
                                label = { Text(m.title()) },
                            )
                        }
                    }
                    Text(
                        when (mode) {
                            SlotMode.PAUSE -> "GPS coupé, rien n'est envoyé (un simple signe de vie de temps en temps, pour ne pas t'alerter « pas de nouvelles »)."
                            SlotMode.ECO -> "Position par le réseau seulement, envoyée environ toutes les 30 min : la batterie dure beaucoup plus longtemps."
                            SlotMode.ACTIVE -> "Suivi renforcé (ex. pause de midi) : une position par minute à pied, 5 min au plus à l'arrêt, " +
                                "pas de veille à l'école. Elle passe avant une plage Économie."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                    Text("Jours", style = MaterialTheme.typography.labelLarge)
                    val dayNames = listOf("Lundi", "Mardi", "Mercredi", "Jeudi", "Vendredi", "Samedi", "Dimanche")
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("L", "M", "M", "J", "V", "S", "D").forEachIndexed { i, letter ->
                            val day = i + 1
                            val on = day in days
                            Box(
                                Modifier.weight(1f).aspectRatio(1f).clip(CircleShape)
                                    .semantics { contentDescription = dayNames[i]; selected = on }
                                    .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
                                    .clickable { days = if (on) days - day else days + day },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    letter,
                                    color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = { picking = "from" }, shape = CircleShape, modifier = Modifier.weight(1f)) {
                            Text("De ${hhmmMinutes(from)}", fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(onClick = { picking = "to" }, shape = CircleShape, modifier = Modifier.weight(1f)) {
                            Text("à ${hhmmMinutes(to)}", fontWeight = FontWeight.SemiBold)
                        }
                    }
                    if (to <= from) {
                        Text("La plage passe minuit : elle commence les jours choisis et finit le lendemain.", style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                    if (days.isEmpty()) {
                        Text("Choisis au moins un jour.", style = MaterialTheme.typography.bodySmall, color = Danger)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { editing = null }) { Text("Annuler") }
                        Spacer(Modifier.size(8.dp))
                        Button(
                            enabled = days.isNotEmpty(),
                            shape = CircleShape,
                            onClick = {
                                val slot = TrackingSlot(days, from, to, mode)
                                val index = editing ?: -1
                                if (index >= 0 && index < slots.size) slots[index] = slot else slots.add(slot)
                                editing = null
                            },
                        ) { Text("Valider") }
                    }
                }
            }
        }
    }

    picking?.let { which ->
        TimePickDialog(
            minutes = if (which == "from") from else to,
            title = if (which == "from") "Début de la plage" else "Fin de la plage",
            onDismiss = { picking = null },
            onPick = { m -> if (which == "from") from = m else to = m; picking = null },
        )
    }
}
