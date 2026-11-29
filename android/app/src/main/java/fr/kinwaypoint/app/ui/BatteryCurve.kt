package fr.kinwaypoint.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.filled.Eco
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fr.kinwaypoint.app.net.TracePoint

/** Résumé de la batterie sur une journée. */
data class BatteryStats(
    val min: Int,
    val max: Int,
    val last: Int,
    /** Décharge moyenne (% par heure) hors charge, ou null si trop peu de mesures. */
    val dischargePerHour: Double?,
    /** Nombre de mises en charge. */
    val chargeSessions: Int,
    /** Temps passé en charge (minutes). */
    val chargingMinutes: Long,
)

/** Au-delà de 2 h sans mesure, on ne suppose rien sur ce qui s'est passé entre les deux. */
private const val MAX_GAP_MS = 2 * 3600 * 1000L

/** Calcule le résumé à partir des positions du jour (null si aucune mesure de batterie). */
fun batteryStats(points: List<TracePoint>): BatteryStats? {
    val measured = points.filter { it.battery != null }.sortedBy { it.time }
    if (measured.isEmpty()) return null
    var drop = 0.0
    var dischargeMs = 0L
    var chargingMs = 0L
    var sessions = 0
    var wasCharging = false
    measured.forEachIndexed { i, p ->
        val charging = p.charging == true
        if (charging && !wasCharging) sessions++
        wasCharging = charging
        val next = measured.getOrNull(i + 1) ?: return@forEachIndexed
        val dt = next.time - p.time
        if (dt <= 0 || dt > MAX_GAP_MS) return@forEachIndexed
        if (charging) {
            chargingMs += dt
        } else if (next.charging != true) {
            // Intervalle sans charge : la baisse mesure la consommation.
            drop += maxOf(0, p.battery!! - next.battery!!)
            dischargeMs += dt
        }
    }
    val levels = measured.map { it.battery!! }
    return BatteryStats(
        min = levels.min(),
        max = levels.max(),
        last = levels.last(),
        dischargePerHour = if (dischargeMs >= 30 * 60_000L) drop / (dischargeMs / 3_600_000.0) else null,
        chargeSessions = sessions,
        chargingMinutes = chargingMs / 60_000L,
    )
}

/**
 * Couleurs de la décharge selon le niveau, du haut (100 %) vers le bas (0 %) du graphique :
 * bleu, puis orange clair vers 40 %, orange foncé vers 30 %, rouge sous 15 % — les mêmes
 * teintes que batteryColor(), fondues les unes dans les autres. Jamais la couleur du membre,
 * qui pouvait se confondre avec le vert de la charge.
 */
private val dischargeStops = arrayOf(
    0.00f to Color(0xFF3B82F6),
    0.52f to Color(0xFF3B82F6),
    0.60f to Color(0xFFF59F00),
    0.70f to Color(0xFFE8590C),
    0.85f to Color(0xFFE5484D),
    1.00f to Color(0xFFE5484D),
)

/**
 * Courbe de charge et de décharge sur la journée (0 h → 24 h), 0 à 100 %.
 * Les périodes en charge sont tracées en vert ; la décharge prend la couleur de son niveau
 * (dégradé bleu → orange → rouge) ; repère pointillé à 15 % (batterie critique).
 */
@Composable
fun BatteryCurve(points: List<TracePoint>, dayStart: Long) {
    val stats = batteryStats(points) ?: return
    val measured = points.filter { it.battery != null }.sortedBy { it.time }
    val dayMs = 24 * 3600 * 1000L
    val green = batteryColor(100, charging = true)
    val grid = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val low = Danger.copy(alpha = 0.35f)

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {

        Canvas(Modifier.fillMaxWidth().height(120.dp)) {
            val w = size.width
            val h = size.height
            fun x(t: Long) = ((t - dayStart).toFloat() / dayMs).coerceIn(0f, 1f) * w
            fun y(level: Int) = h - level.coerceIn(0, 100) / 100f * h
            // Dégradé calé sur la hauteur : chaque niveau a toujours la même couleur.
            val levelBrush = Brush.verticalGradient(*dischargeStops, startY = 0f, endY = h)
            val areaBrush = Brush.verticalGradient(
                *dischargeStops.map { (f, c) -> f to c.copy(alpha = 0.16f) }.toTypedArray(),
                startY = 0f,
                endY = h,
            )
            // Repères 25 / 50 / 75 % et seuil 15 % (batterie critique).
            listOf(25, 50, 75).forEach { drawLine(grid, Offset(0f, y(it)), Offset(w, y(it)), 1.dp.toPx()) }
            drawLine(low, Offset(0f, y(15)), Offset(w, y(15)), 1.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
            // Repères 6 h / 12 h / 18 h.
            listOf(6, 12, 18).forEach { hour ->
                val gx = w * hour / 24f
                drawLine(grid, Offset(gx, 0f), Offset(gx, h), 1.dp.toPx())
            }
            // Aire sous la courbe, puis la courbe par morceaux (vert pendant la charge).
            val area = Path()
            measured.forEachIndexed { i, p ->
                if (i == 0) { area.moveTo(x(p.time), h); area.lineTo(x(p.time), y(p.battery!!)) } else area.lineTo(x(p.time), y(p.battery!!))
            }
            area.lineTo(x(measured.last().time), h)
            area.close()
            drawPath(area, areaBrush)
            for (i in 0 until measured.size - 1) {
                val a = measured[i]
                val b = measured[i + 1]
                // Trou de plus de 2 h : on ne relie pas (téléphone éteint, hors ligne…).
                if (b.time - a.time > MAX_GAP_MS) continue
                val from = Offset(x(a.time), y(a.battery!!))
                val to = Offset(x(b.time), y(b.battery!!))
                if (a.charging == true) {
                    drawLine(green, from, to, strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
                } else {
                    drawLine(levelBrush, from, to, strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
                }
            }
            measured.lastOrNull()?.let { p ->
                drawCircle(Color.White, 6.dp.toPx(), Offset(x(p.time), y(p.battery!!)))
                drawCircle(batteryColor(p.battery!!, p.charging == true), 4.dp.toPx(), Offset(x(p.time), y(p.battery!!)))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("0 h", "6 h", "12 h", "18 h", "24 h").forEach {
                Text(it, style = MaterialTheme.typography.labelSmall, color = Muted)
            }
        }

        // Chiffres clés.
        Row(Modifier.fillMaxWidth()) {
            BatteryFigure("${stats.min} → ${stats.max} %", "Min → max", Modifier.weight(1f))
            BatteryFigure(
                stats.dischargePerHour?.let { "≈ ${String.format(java.util.Locale.FRANCE, "%.1f", it)} %/h" } ?: "—",
                "Décharge",
                Modifier.weight(1f),
            )
            BatteryFigure(
                if (stats.chargeSessions == 0) "Aucune" else "${stats.chargeSessions} · ${chargingDuration(stats.chargingMinutes)}",
                "Recharges",
                Modifier.weight(1f),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Canvas(Modifier.size(10.dp)) { drawCircle(green) }
            Text("en charge", style = MaterialTheme.typography.labelSmall, color = Muted)
            Spacer(Modifier.size(6.dp))
            // Petite gélule bleu → orange → rouge : la couleur suit le niveau.
            Canvas(Modifier.size(width = 26.dp, height = 10.dp)) {
                drawRoundRect(
                    Brush.horizontalGradient(listOf(Color(0xFF3B82F6), Color(0xFFF59F00), Color(0xFFE8590C), Color(0xFFE5484D))),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2, size.height / 2),
                )
            }
            Text("sur batterie (selon le niveau)", style = MaterialTheme.typography.labelSmall, color = Muted)
        }
    }
}

@Composable
private fun BatteryFigure(value: String, label: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(value, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text(label, style = MaterialTheme.typography.labelSmall, color = Muted)
    }
}

private fun chargingDuration(minutes: Long) = when {
    minutes < 60 -> "$minutes min"
    else -> "${minutes / 60} h ${String.format("%02d", minutes % 60)}"
}


/**
 * Fenêtre « Batterie » d'un membre (bouton batterie de sa carte) : courbe de
 * charge / décharge du jour choisi, jours précédents avec les flèches.
 */
@Composable
fun BatteryDialog(
    api: fr.kinwaypoint.app.net.TraccarApi,
    token: String,
    member: fr.kinwaypoint.app.net.Member,
    onDismiss: () -> Unit,
) {
    val zone = java.time.ZoneId.systemDefault()
    val today = java.time.LocalDate.now(zone)
    var day by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(today) }
    var points by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<List<TracePoint>?>(null) }
    var error by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    val dayStart = day.atStartOfDay(zone).toInstant().toEpochMilli()

    androidx.compose.runtime.LaunchedEffect(day) {
        points = null
        error = null
        val end = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { api.positions(token, member.id, dayStart, end) }
        }.onSuccess { points = it }.onFailure { error = friendlyError(it, "Historique indisponible") }
    }

    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        androidx.compose.material3.Surface(
            shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                // En-tête : avatar, prénom, niveau actuel.
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Avatar(member.name, size = 40.dp, colorHex = member.color)
                    Column(Modifier.weight(1f)) {
                        Text("Batterie", style = MaterialTheme.typography.titleLarge)
                        Text(member.name, style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                    member.position?.battery?.let { level ->
                        Icon(
                            if (member.position?.charging == true) Icons.Default.BatteryChargingFull else Icons.Default.BatteryFull,
                            contentDescription = null,
                            tint = batteryColor(level, member.position?.charging == true),
                        )
                        Text("$level %", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = batteryColor(level, member.position?.charging == true))
                    }
                }

                // Économie d'énergie : état actuel et règle, pour comprendre pourquoi la feuille
                // verte est là (ou pas).
                val ecoOn = member.position?.eco == true && member.position?.charging != true
                Row(
                    Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                        .background((if (ecoOn) EcoGreen else Muted).copy(alpha = 0.12f))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Icons.Default.Eco, contentDescription = null, tint = if (ecoOn) EcoGreen else Muted, modifier = Modifier.size(20.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (ecoOn) "Économie d'énergie active" else "Économie d'énergie inactive",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "Sur le Wi-Fi d'une box" + (member.saverBelow.takeIf { it > 0 }?.let { " ou sous $it % de batterie" } ?: "") +
                                ", jamais en charge.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Muted,
                        )
                    }
                }

                // Choix du jour : ‹ Aujourd'hui ›, 30 jours en arrière au plus (rétention du serveur).
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.IconButton(
                        onClick = { day = day.minusDays(1) },
                        enabled = day.isAfter(today.minusDays(29)),
                    ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Jour précédent") }
                    Text(
                        batteryDayLabel(day, today),
                        style = MaterialTheme.typography.titleSmall,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                    androidx.compose.material3.IconButton(
                        onClick = { day = day.plusDays(1) },
                        enabled = day.isBefore(today),
                    ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Jour suivant") }
                }

                val current = points
                when {
                    error != null -> Text(error!!, color = Danger, style = MaterialTheme.typography.bodySmall)
                    current == null -> androidx.compose.foundation.layout.Box(
                        Modifier.fillMaxWidth().height(180.dp),
                        contentAlignment = Alignment.Center,
                    ) { androidx.compose.material3.CircularProgressIndicator() }
                    batteryStats(current) == null -> androidx.compose.foundation.layout.Box(
                        Modifier.fillMaxWidth().height(180.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "Aucune mesure de batterie ce jour-là.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Muted,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                    else -> BatteryCurve(current, dayStart)
                }

                androidx.compose.material3.TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Fermer") }
            }
        }
    }
}

private fun batteryDayLabel(day: java.time.LocalDate, today: java.time.LocalDate): String = when (day) {
    today -> "Aujourd'hui"
    today.minusDays(1) -> "Hier"
    else -> day.format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM", java.util.Locale.FRANCE))
        .replaceFirstChar { it.uppercase() }
}
