package fr.kinwaypoint.app.service

import android.content.Context
import java.io.File

/**
 * Journal du téléphone : ce que fait le suivi (veille dans un lieu, sortie, voiture,
 * pause programmée, envois en échec, réglages reçus…), pour vérifier sur un vrai
 * téléphone que tout se passe au bon moment.
 *
 * Gardé UNIQUEMENT sur ce téléphone (fichier privé de l'appli, sauvegarde Android
 * coupée), jamais envoyé ; lisible derrière le code PIN parent. Pas de coordonnées,
 * pas d'identifiant ni de jeton : seulement des événements et des noms de lieux.
 */
object DiagLog {
    private const val MAX = 300
    private val lock = Any()

    private fun file(context: Context) = File(context.applicationContext.filesDir, "journal.txt")

    fun add(context: Context, message: String) {
        runCatching {
            synchronized(lock) {
                val f = file(context)
                f.appendText("${System.currentTimeMillis()}|${message.replace('\n', ' ')}\n")
                // Coupé de temps en temps (pas à chaque ligne) : 300 dernières lignes gardées.
                if (f.length() > 64_000) {
                    val lines = f.readLines()
                    if (lines.size > MAX) f.writeText(lines.takeLast(MAX).joinToString("\n", postfix = "\n"))
                }
            }
        }
    }

    /** Lignes du plus récent au plus ancien : (heure en ms, texte). */
    fun read(context: Context): List<Pair<Long, String>> = runCatching {
        synchronized(lock) {
            file(context).takeIf { it.exists() }?.readLines().orEmpty()
        }.mapNotNull { line ->
            val cut = line.indexOf('|')
            if (cut <= 0) null else line.substring(0, cut).toLongOrNull()?.let { it to line.substring(cut + 1) }
        }.takeLast(MAX).reversed()
    }.getOrDefault(emptyList())

    fun clear(context: Context) {
        runCatching { synchronized(lock) { file(context).delete() } }
    }
}
