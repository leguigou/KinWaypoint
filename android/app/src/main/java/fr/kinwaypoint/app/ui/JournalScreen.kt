package fr.kinwaypoint.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fr.kinwaypoint.app.service.DiagLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Journal du téléphone (derrière le code PIN) : ce que le suivi a fait, jour par jour,
 * pour vérifier sur un vrai téléphone que la veille, les sorties de lieu, la voiture ou
 * la pause se déclenchent au bon moment. Rien n'est envoyé : tout reste ici.
 */
@Composable
fun JournalContent() {
    val context = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    val entries = remember(version) { DiagLog.read(context) }
    val day = remember { SimpleDateFormat("EEEE d MMMM", Locale.FRANCE) }
    val hour = remember { SimpleDateFormat("HH:mm", Locale.FRANCE) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Ce que fait le suivi sur ce téléphone (300 derniers événements). Gardé ici seulement, jamais envoyé.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { version++ }, shape = CircleShape) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(6.dp))
                Text("Actualiser")
            }
            OutlinedButton(onClick = { DiagLog.clear(context); version++ }, shape = CircleShape) {
                Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(6.dp))
                Text("Effacer")
            }
        }
        if (entries.isEmpty()) {
            SectionCard { Text("Rien pour l'instant : le journal se remplit au fil du suivi.", style = MaterialTheme.typography.bodyMedium, color = Muted) }
        }
        // Un bloc par jour, du plus récent au plus ancien.
        entries.groupBy { day.format(Date(it.first)) }.forEach { (label, lines) ->
            Text(label.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleSmall, color = Muted, modifier = Modifier.padding(top = 4.dp))
            SectionCard {
                lines.forEachIndexed { i, (time, text) ->
                    if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
                        Text(
                            hour.format(Date(time)),
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.width(52.dp),
                        )
                        Text(text.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
