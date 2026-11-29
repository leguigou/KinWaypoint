package fr.kinwaypoint.app.ui

import android.content.Context
import android.util.Log
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition
import kotlin.math.cos

/**
 * Cartes disponibles sans Internet autour des lieux de la famille (maison, école…) :
 * un carré d'environ 3 km de côté par lieu, du quartier (zoom 12) à la rue (zoom 16),
 * soit quelques centaines de Ko à quelques Mo par lieu. Téléchargé une fois, gardé par
 * MapLibre ; supprimé si le lieu disparaît ou bouge. Fond OpenFreeMap (usage libre).
 * La vue satellite (IGN) n'est pas gardée : elle reste en ligne seulement.
 */
object OfflineMaps {
    private const val TAG = "KinWaypoint"
    private const val HALF_SIDE_M = 1500.0

    /** Lieu à garder hors ligne : identifiant et centre. */
    data class Spot(val id: Long, val latitude: Double, val longitude: Double)

    /** À appeler sur le fil principal (exigence de MapLibre), quand la liste des lieux change. */
    fun sync(context: Context, spots: List<Spot>) {
        runCatching {
            MapLibre.getInstance(context.applicationContext)
            val manager = OfflineManager.getInstance(context.applicationContext)
            manager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
                override fun onList(offlineRegions: Array<OfflineRegion>?) {
                    val existing = offlineRegions.orEmpty().mapNotNull { region ->
                        runCatching { JSONObject(String(region.metadata)) }.getOrNull()
                            ?.takeIf { it.optInt("kw") == 1 }?.let { it.optString("key") to region }
                    }
                    val wanted = spots.associateBy { key(it) }
                    // Lieux supprimés ou déplacés : leur carte n'est plus utile.
                    existing.filter { (k, _) -> k !in wanted }.forEach { (_, region) ->
                        region.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                            override fun onDelete() = Unit
                            override fun onError(error: String) = Unit
                        })
                    }
                    val have = existing.map { it.first }.toSet()
                    wanted.filterKeys { it !in have }.values.forEach { download(context, manager, it) }
                }

                override fun onError(error: String) { Log.w(TAG, "cartes hors ligne : $error") }
            })
        }.onFailure { Log.w(TAG, "cartes hors ligne indisponibles", it) }
    }

    /** Clé d'un lieu : identifiant + centre arrondi (un lieu déplacé est retéléchargé). */
    private fun key(s: Spot) = "${s.id}:${"%.4f".format(java.util.Locale.US, s.latitude)}:${"%.4f".format(java.util.Locale.US, s.longitude)}"

    private fun download(context: Context, manager: OfflineManager, spot: Spot) {
        val dLat = HALF_SIDE_M / 111_320.0
        val dLon = HALF_SIDE_M / (111_320.0 * cos(Math.toRadians(spot.latitude)).coerceAtLeast(0.1))
        val bounds = LatLngBounds.from(spot.latitude + dLat, spot.longitude + dLon, spot.latitude - dLat, spot.longitude - dLon)
        val density = context.resources.displayMetrics.density
        val definition = OfflineTilePyramidRegionDefinition(STYLE_URL, bounds, 12.0, 16.0, density)
        val metadata = JSONObject().put("kw", 1).put("key", key(spot)).toString().toByteArray()
        manager.createOfflineRegion(definition, metadata, object : OfflineManager.CreateOfflineRegionCallback {
            override fun onCreate(offlineRegion: OfflineRegion) {
                offlineRegion.setObserver(object : OfflineRegion.OfflineRegionObserver {
                    override fun onStatusChanged(status: OfflineRegionStatus) {
                        // Fini : on arrête le téléchargement (la carte reste gardée).
                        if (status.isComplete) offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                    }
                    override fun onError(error: OfflineRegionError) { Log.w(TAG, "carte hors ligne : ${error.message}") }
                    override fun mapboxTileCountLimitExceeded(limit: Long) {
                        Log.w(TAG, "carte hors ligne : limite de tuiles atteinte")
                        offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                    }
                })
                offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
            }

            override fun onError(error: String) { Log.w(TAG, "carte hors ligne : $error") }
        })
    }
}
