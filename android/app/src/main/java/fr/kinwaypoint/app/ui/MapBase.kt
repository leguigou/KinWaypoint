package fr.kinwaypoint.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import fr.kinwaypoint.app.net.TracePoint
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.geojson.Polygon
import fr.kinwaypoint.app.net.Place
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/** Fond de carte vectoriel OpenStreetMap (OpenFreeMap : gratuit, sans clé, sans compte). */
internal const val STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"

/** Secours si OpenFreeMap est injoignable : tuiles raster OpenStreetMap. */
private const val FALLBACK_STYLE = """
{"version":8,
 "glyphs":"https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf",
 "sources":{"osm":{"type":"raster","tiles":["https://tile.openstreetmap.org/{z}/{x}/{y}.png"],
   "tileSize":256,"maxzoom":19,"attribution":"© OpenStreetMap contributors"}},
 "layers":[{"id":"osm","type":"raster","source":"osm"}]}
"""

/**
 * Vue satellite : photos aériennes de l'IGN (Géoplateforme, licence ouverte
 * Etalab, gratuite, sans clé ni compte), France entière. Mention « © IGN »
 * obligatoire (attribution de la source).
 */
private const val IGN_ORTHO_TILES =
    "https://data.geopf.fr/wmts?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=ORTHOIMAGERY.ORTHOPHOTOS" +
        "&STYLE=normal&TILEMATRIXSET=PM&FORMAT=image/jpeg&TILEMATRIX={z}&TILEROW={y}&TILECOL={x}"
internal const val SATELLITE_LAYER = "ign-ortho"

private fun satellitePreferred(context: android.content.Context) =
    context.getSharedPreferences("map", android.content.Context.MODE_PRIVATE).getBoolean("satellite", false)

/** Bascule plan ↔ satellite et mémorise le choix pour les prochaines cartes. */
internal fun KinMapState.toggleSatellite(context: android.content.Context) {
    satellite = !satellite
    context.getSharedPreferences("map", android.content.Context.MODE_PRIVATE).edit().putBoolean("satellite", satellite).apply()
}

internal const val FAMILY_SOURCE = "family"
internal const val TRACE_SOURCE = "traces"
private const val TRACE_ARROW = "trace-arrow"

/**
 * Chevron blanc « > » (vers la droite = sens de la ligne pour une icône posée le long
 * d'un tracé), petit et fin pour tenir dans l'épaisseur du trait.
 */
private fun traceArrow(): Bitmap {
    val d = android.content.res.Resources.getSystem().displayMetrics.density
    val size = (14 * d).toInt().coerceAtLeast(14)
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = 2.2f * d
        strokeCap = android.graphics.Paint.Cap.ROUND
        strokeJoin = android.graphics.Paint.Join.ROUND
    }
    val path = android.graphics.Path().apply {
        moveTo(size * 0.32f, size * 0.22f)
        lineTo(size * 0.68f, size * 0.5f)
        lineTo(size * 0.32f, size * 0.78f)
    }
    android.graphics.Canvas(bitmap).drawPath(path, paint)
    return bitmap
}
internal const val HIGHLIGHT_SOURCE = "highlight"
/** Trajet choisi dans l'historique, dessiné en gras par-dessus les tracés. */
internal const val TRIP_SOURCE = "selected-trip"
/** Cercle de précision de la personne affichée (rayon = précision GPS). */
internal const val ACCURACY_SOURCE = "accuracy"
internal const val AVATAR_LAYER = "family-avatar"
internal const val PLACE_AREA_SOURCE = "places-area"
internal const val PLACE_PIN_SOURCE = "places-pin"

/** Carte et style prêts à l'emploi, partagés par l'écran carte et l'historique. */
internal class KinMapState {
    var map by mutableStateOf<MapLibreMap?>(null)
    var style by mutableStateOf<Style?>(null)
    /** Carte détruite (écran quitté) : plus aucune opération sur elle. */
    @Volatile var destroyed = false
    /** Vue satellite (photos IGN) ou plan ; choix mémorisé sur le téléphone. */
    var satellite by mutableStateOf(false)
}

/**
 * Carte MapLibre : création, cycle de vie, fond de carte avec secours, et
 * calques communs (tracés, points, avatars, point mis en avant).
 */
@Composable
internal fun KinMap(state: KinMapState, modifier: Modifier = Modifier, attributionTopDp: Int = 96) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    val mapView = remember {
        MapView(context).apply {
            onCreate(null)
            getMapAsync { m ->
                m.uiSettings.isRotateGesturesEnabled = false
                m.uiSettings.isTiltGesturesEnabled = false
                // Mention OpenStreetMap (obligatoire) en haut : le bas de l'écran est occupé.
                val d = resources.displayMetrics.density
                m.uiSettings.isLogoEnabled = false
                m.uiSettings.attributionGravity = android.view.Gravity.TOP or android.view.Gravity.START
                m.uiSettings.setAttributionMargins((16 * d).toInt(), (attributionTopDp * d).toInt(), 0, 0)
                m.cameraPosition = CameraPosition.Builder().target(LatLng(46.6, 2.4)).zoom(5.0).build()
                state.map = m
                var fallbackTried = false
                addOnDidFailLoadingMapListener {
                    if (!fallbackTried && !state.destroyed) {
                        fallbackTried = true
                        m.setStyle(Style.Builder().fromJson(FALLBACK_STYLE)) { st -> if (!state.destroyed) state.style = prepareLayers(st) }
                    }
                }
                m.setStyle(Style.Builder().fromUri(STYLE_URL)) { st -> if (!state.destroyed) state.style = prepareLayers(st) }
            }
        }
    }

    DisposableEffect(lifecycle, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) mapView.onPause()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) mapView.onStop()
            state.destroyed = true
            state.style = null
            state.map = null
            mapView.onDestroy()
        }
    }

    // Plan / satellite : choix mémorisé (relu à l'ouverture), appliqué à chaque carte.
    remember { state.satellite = satellitePreferred(context); true }
    androidx.compose.runtime.LaunchedEffect(state.style, state.satellite) {
        state.style?.safely {
            getLayer(SATELLITE_LAYER)?.setProperties(
                PropertyFactory.visibility(if (state.satellite) org.maplibre.android.style.layers.Property.VISIBLE else org.maplibre.android.style.layers.Property.NONE),
            )
        }
    }

    AndroidView(factory = { mapView }, modifier = modifier)
}

private fun prepareLayers(style: Style): Style {
    if (style.getSource(FAMILY_SOURCE) != null) return style

    // Photos IGN (cachées tant que la vue satellite n'est pas choisie), glissées
    // sous les noms de rues et de lieux du fond de carte : ils restent lisibles.
    runCatching {
        style.addSource(
            org.maplibre.android.style.sources.RasterSource(
                SATELLITE_LAYER,
                org.maplibre.android.style.sources.TileSet("2.2.0", IGN_ORTHO_TILES).apply {
                    attribution = "© IGN"
                    maxZoom = 19f
                },
                256,
            ),
        )
        val photos = org.maplibre.android.style.layers.RasterLayer(SATELLITE_LAYER, SATELLITE_LAYER)
            .withProperties(PropertyFactory.visibility(org.maplibre.android.style.layers.Property.NONE))
        val firstLabel = style.layers.firstOrNull { it is SymbolLayer }?.id
        if (firstLabel != null) style.addLayerBelow(photos, firstLabel) else style.addLayer(photos)
    }

    // Lieux : zone teintée + contour, sous tout le reste.
    style.addSource(GeoJsonSource(PLACE_AREA_SOURCE))
    style.addLayer(
        FillLayer("places-fill", PLACE_AREA_SOURCE).withProperties(
            PropertyFactory.fillColor(Expression.toColor(Expression.get("color"))),
            PropertyFactory.fillOpacity(0.12f),
        ),
    )
    style.addLayer(
        LineLayer("places-outline", PLACE_AREA_SOURCE).withProperties(
            PropertyFactory.lineColor(Expression.toColor(Expression.get("color"))),
            PropertyFactory.lineWidth(1.5f),
            PropertyFactory.lineOpacity(0.6f),
            PropertyFactory.lineDasharray(arrayOf(2f, 2f)),
        ),
    )
    style.addSource(GeoJsonSource(PLACE_PIN_SOURCE))
    style.addLayer(
        SymbolLayer("places-pin", PLACE_PIN_SOURCE).withProperties(
            PropertyFactory.iconImage(Expression.get("icon")),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.textField(Expression.get("name")),
            PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
            PropertyFactory.textSize(12f),
            PropertyFactory.textAnchor("top"),
            PropertyFactory.textOffset(arrayOf(0f, 1.5f)),
            PropertyFactory.textColor(Expression.toColor(Expression.get("color"))),
            PropertyFactory.textHaloColor("#FFFFFF"),
            PropertyFactory.textHaloWidth(2f),
            PropertyFactory.textOptional(true),
        ),
    )

    // Précision de la position affichée : disque translucide, sous les tracés.
    style.addSource(GeoJsonSource(ACCURACY_SOURCE))
    style.addLayer(
        FillLayer("accuracy-fill", ACCURACY_SOURCE).withProperties(
            PropertyFactory.fillColor(Expression.toColor(Expression.get("color"))),
            PropertyFactory.fillOpacity(0.15f),
        ),
    )
    style.addLayer(
        LineLayer("accuracy-outline", ACCURACY_SOURCE).withProperties(
            PropertyFactory.lineColor(Expression.toColor(Expression.get("color"))),
            PropertyFactory.lineWidth(1.5f),
            PropertyFactory.lineOpacity(0.7f),
        ),
    )

    // Tracés : liseré blanc dessous pour rester lisible sur tous les fonds.
    style.addSource(GeoJsonSource(TRACE_SOURCE))
    style.addLayer(
        LineLayer("traces-casing", TRACE_SOURCE).withProperties(
            PropertyFactory.lineColor("#FFFFFF"),
            PropertyFactory.lineWidth(8f),
            PropertyFactory.lineOpacity(0.85f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ),
    )
    style.addLayer(
        LineLayer("traces-line", TRACE_SOURCE).withProperties(
            PropertyFactory.lineColor(Expression.toColor(Expression.get("color"))),
            PropertyFactory.lineWidth(4.5f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ),
    )

    // Petites flèches blanches le long du tracé : sens du trajet (posées dans l'ordre des
    // points, donc du plus ancien au plus récent), tournées avec la ligne.
    style.addImage(TRACE_ARROW, traceArrow())
    style.addLayer(
        SymbolLayer("traces-arrows", TRACE_SOURCE).withProperties(
            PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE),
            PropertyFactory.symbolSpacing(70f),
            PropertyFactory.iconImage(TRACE_ARROW),
            PropertyFactory.iconSize(0.9f),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            PropertyFactory.iconKeepUpright(false),
        ),
    )

    style.addSource(GeoJsonSource(FAMILY_SOURCE))
    // Point GPS exact, sous la pointe de l'avatar.
    style.addLayer(
        CircleLayer("family-dot", FAMILY_SOURCE).withProperties(
            PropertyFactory.circleRadius(5f),
            PropertyFactory.circleColor(Expression.toColor(Expression.get("color"))),
            PropertyFactory.circleStrokeColor("#FFFFFF"),
            PropertyFactory.circleStrokeWidth(2f),
        ),
    )
    // Avatar posé au-dessus du point (ancré par sa pointe), plus grand s'il est sélectionné.
    style.addLayer(
        SymbolLayer(AVATAR_LAYER, FAMILY_SOURCE).withProperties(
            PropertyFactory.iconImage(Expression.get("icon")),
            PropertyFactory.iconAnchor("bottom"),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconSize(
                Expression.switchCase(
                    Expression.toBool(Expression.get("selected")),
                    Expression.literal(1.15f),
                    Expression.literal(0.9f),
                ),
            ),
            PropertyFactory.symbolSortKey(Expression.toNumber(Expression.get("sort"))),
        ),
    )

    // Point mis en avant (historique : point touché dans la liste).
    // Trajet sélectionné : liseré blanc et trait épais, au-dessus des tracés.
    style.addSource(GeoJsonSource(TRIP_SOURCE))
    style.addLayer(
        LineLayer("trip-casing", TRIP_SOURCE).withProperties(
            PropertyFactory.lineColor("#FFFFFF"),
            PropertyFactory.lineWidth(10f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ),
    )
    style.addLayer(
        LineLayer("trip-line", TRIP_SOURCE).withProperties(
            PropertyFactory.lineColor(Expression.toColor(Expression.get("color"))),
            PropertyFactory.lineWidth(6f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ),
    )
    style.addSource(GeoJsonSource(HIGHLIGHT_SOURCE))
    style.addLayer(
        CircleLayer("highlight", HIGHLIGHT_SOURCE).withProperties(
            PropertyFactory.circleRadius(9f),
            PropertyFactory.circleColor(Expression.toColor(Expression.get("color"))),
            PropertyFactory.circleStrokeColor("#FFFFFF"),
            PropertyFactory.circleStrokeWidth(3f),
        ),
    )
    return style
}

private fun hex(color: Int) = String.format("#%06X", 0xFFFFFF and color)

/**
 * Toute modification du fond de carte passe par ici : si le style n'est plus
 * valide (rechargement en cours, carte fermée), MapLibre lève une exception qui
 * fermerait l'appli. On ignore la mise à jour : la suivante la rattrapera.
 */
internal inline fun Style.safely(block: Style.() -> Unit) {
    if (!isFullyLoaded) return
    try {
        block()
    } catch (e: Exception) {
        android.util.Log.w("KinWaypoint", "mise à jour de la carte ignorée", e)
    }
}

/** Lignes des tracés : une par personne, dans sa couleur. */
internal fun Style.setTraces(traces: Map<Long, List<TracePoint>>, colors: Map<Long, Int>) {
    safely {
        val features = traces.mapNotNull { (id, rawPoints) ->
            val points = cleanTrace(rawPoints)
            if (points.size < 2) return@mapNotNull null
            Feature.fromGeometry(LineString.fromLngLats(points.map { Point.fromLngLat(it.longitude, it.latitude) })).apply {
                addStringProperty("color", hex(colors[id] ?: 0xFF5B5BD6.toInt()))
            }
        }
        getSourceAs<GeoJsonSource>(TRACE_SOURCE)?.setGeoJson(FeatureCollection.fromFeatures(features))
    }
}

/** Affiche (ou efface, liste vide) un trajet en gras. */
internal fun Style.setSelectedTrip(points: List<TracePoint>, color: Int) {
    safely {
        val line = cleanTrace(points).takeIf { it.size >= 2 }?.let { pts ->
            listOf(Feature.fromGeometry(LineString.fromLngLats(pts.map { Point.fromLngLat(it.longitude, it.latitude) })).apply {
                addStringProperty("color", hex(color))
            })
        } ?: emptyList()
        getSourceAs<GeoJsonSource>(TRIP_SOURCE)?.setGeoJson(FeatureCollection.fromFeatures(line))
    }
}

internal fun Style.setHighlight(point: TracePoint?, color: Int) {
    safely {
        val features = point?.let {
            listOf(Feature.fromGeometry(Point.fromLngLat(it.longitude, it.latitude)).apply { addStringProperty("color", hex(color)) })
        } ?: emptyList()
        getSourceAs<GeoJsonSource>(HIGHLIGHT_SOURCE)?.setGeoJson(FeatureCollection.fromFeatures(features))
    }
}

/** Longueur d'un tracé, en mètres. */
internal fun traceLength(points: List<TracePoint>): Float {
    val result = FloatArray(1)
    return points.zipWithNext().sumOf { (a, b) ->
        Location.distanceBetween(a.latitude, a.longitude, b.latitude, b.longitude, result)
        result[0].toDouble()
    }.toFloat()
}

/** Distance parcourue, répartie par mode de déplacement (en mètres). */
internal data class TravelSplit(val foot: Float = 0f, val vehicle: Float = 0f) {
    val total: Float get() = foot + vehicle
    operator fun plus(o: TravelSplit) = TravelSplit(foot + o.foot, vehicle + o.vehicle)
}

/**
 * Répartit la distance d'un tracé entre « à pied » et « en voiture ».
 * On part du tracé **nettoyé** (cleanTrace) : le bruit GPS autour d'un point
 * fixe est déjà écarté, donc un téléphone immobile ne cumule pas de distance.
 * Chaque tronçon restant est classé « voiture » au-dessus de 15 km/h (comme
 * l'icône 🚗), « à pied » en dessous (vélo et trottinette compris). Les sauts
 * aberrants (> 250 km/h) sont ignorés.
 */
internal fun travelSplit(points: List<TracePoint>): TravelSplit {
    var foot = 0.0
    var vehicle = 0.0
    val result = FloatArray(1)
    cleanTrace(points).zipWithNext().forEach { (a, b) ->
        val seconds = (b.time - a.time) / 1000.0
        if (seconds <= 0) return@forEach
        Location.distanceBetween(a.latitude, a.longitude, b.latitude, b.longitude, result)
        val d = result[0].toDouble()
        val kmh = d / seconds * 3.6
        if (kmh > 250) return@forEach
        val activity = b.activity ?: a.activity
        val isVehicle = activity == "vehicle" || kmh > 15
        if (isVehicle) vehicle += d else foot += d
    }
    return TravelSplit(foot.toFloat(), vehicle.toFloat())
}

/**
 * Tracé « dégraissé » du bruit GPS : on garde un point seulement s'il s'éloigne
 * nettement du dernier point retenu (au-delà du bruit estimé, plancher 40 m).
 * Un téléphone immobile dont la position tremble reste donc un point unique, et
 * ne dessine plus de « pelote » sur place.
 */
internal fun cleanTrace(points: List<TracePoint>): List<TracePoint> {
    if (points.size < 2) return points
    val sorted = points.sortedBy { it.time }
    val kept = ArrayList<TracePoint>()
    kept.add(sorted.first())
    val result = FloatArray(1)
    for (p in sorted.drop(1)) {
        val a = kept.last()
        Location.distanceBetween(a.latitude, a.longitude, p.latitude, p.longitude, result)
        val noise = maxOf(40.0, maxOf(a.accuracy, p.accuracy) * 2.5)
        if (result[0] >= noise) kept.add(p)
    }
    return kept
}

/** « 🚶 2,1 km », « 🚗 14 km » : modes réellement utilisés (≥ 50 m). */
internal fun travelParts(split: TravelSplit): List<Pair<String, String>> = listOfNotNull(
    split.foot.takeIf { it >= 50 }?.let { "🚶" to formatDistance(it) },
    split.vehicle.takeIf { it >= 50 }?.let { "🚗" to formatDistance(it) },
)

internal fun formatDistance(meters: Float): String = when {
    meters < 1000 -> "${meters.toInt()} m"
    meters < 10_000 -> String.format(java.util.Locale.FRANCE, "%.1f km", meters / 1000)
    else -> "${(meters / 1000).toInt()} km"
}

/** Zones de la carte masquées (barre du haut, fiches du bas), en pixels. */
internal data class MapInsets(val top: Int, val bottom: Int, val side: Int)

/**
 * Cadre tous les points dans la partie visible de la carte : les marges
 * (« zones mortes ») tiennent compte des éléments posés par-dessus.
 */
internal fun frameAll(map: MapLibreMap, points: List<LatLng>, bottomPaddingPx: Int = 520, insets: MapInsets? = null) {
    if (points.isEmpty()) return
    val pad = insets ?: MapInsets(top = 260, bottom = bottomPaddingPx, side = 120)
    // Un seul point : MapLibre refuse de construire un cadre (plantage) → simple centrage.
    if (points.size == 1) {
        runCatching { map.animateCamera(CameraUpdateFactory.newLatLngZoom(points[0], 15.0)) }
        return
    }
    val bounds = runCatching { LatLngBounds.Builder().includes(points).build() }.getOrNull()
    if (bounds == null) {
        runCatching { map.animateCamera(CameraUpdateFactory.newLatLngZoom(points[0], 15.0)) }
        return
    }
    // Points quasi confondus : un cadrage « bounds » zoomerait au maximum.
    if (bounds.latitudeSpan < 0.002 && bounds.longitudeSpan < 0.002) {
        runCatching { map.animateCamera(CameraUpdateFactory.newLatLngZoom(bounds.center, 15.0)) }
        return
    }
    // Carte pas encore à sa taille, ou marges plus grandes que la carte : MapLibre
    // produirait un cadrage invalide (position NaN → plantage). On calcule d'abord
    // le cadrage, on le vérifie, et sinon on centre simplement sur l'ensemble.
    val camera = runCatching {
        map.getCameraForLatLngBounds(bounds, intArrayOf(pad.side, pad.top, pad.side, pad.bottom))
    }.getOrNull()
    val target = camera?.target
    val valid = camera != null && target != null &&
        !target.latitude.isNaN() && !target.longitude.isNaN() && camera.zoom.isFinite() && camera.zoom > 0
    runCatching {
        if (valid) {
            map.animateCamera(CameraUpdateFactory.newCameraPosition(camera!!))
        } else {
            map.animateCamera(CameraUpdateFactory.newLatLngZoom(bounds.center, 11.0))
        }
    }.onFailure { android.util.Log.w("KinWaypoint", "cadrage impossible", it) }
}

/**
 * Dessine un marqueur : rond blanc avec ombre, photo ou initiale sur dégradé,
 * pastille d'état, et une pointe en bas qui désigne la position exacte.
 */
internal fun markerBitmap(
    context: Context,
    name: String,
    photo: Bitmap?,
    gradient: List<Int>,
    status: Int?,
    isMe: Boolean,
    /** Texte au-dessus de l'avatar, ex. « École · 12 min » (null = aucun). */
    label: String? = null,
    /** SOS en cours : contour rouge et étiquette rouge. */
    sos: Boolean = false,
    /** Petit badge en haut à gauche de l'avatar (🚗 au-delà de 15 km/h, 🚲, 🚶). */
    badge: String? = null,
    /** Pastilles d'état à droite de l'avatar, de haut en bas (🔇 silencieux, 🪫 batterie faible). */
    sideBadges: List<String> = emptyList(),
    /** Vitesse affichée à côté du badge (« 42 km/h ») : le badge devient une pastille. */
    badgeText: String? = null,
    /** Compte parent : bouclier en haut à droite de l'avatar. */
    parent: Boolean = false,
): Bitmap {
    val d = context.resources.displayMetrics.density
    val circle = 52 * d
    val border = 3 * d
    val pointer = 10 * d
    val pad = 5 * d

    val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (sos) android.graphics.Color.WHITE else 0xFF16172B.toInt()
        textSize = 12 * d
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    val labelText = label?.let { if (it.length > 28) it.take(27) + "…" else it }
    val labelW = labelText?.let { labelPaint.measureText(it) + 20 * d } ?: 0f
    val labelH = if (labelText != null) 24 * d else 0f
    val gap = if (labelText != null) 4 * d else 0f

    // Pastilles à droite : on élargit l'image des deux côtés pour garder la pointe centrée.
    val sideExtra = if (sideBadges.isNotEmpty()) 14 * d else 0f
    // Pastille de vitesse en haut à gauche : elle déborde à gauche de l'avatar.
    val speedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF16172B.toInt()
        textSize = 11 * d
        typeface = Typeface.DEFAULT_BOLD
    }
    val badgeR = (circle / 2 - border - d) * 0.78f
    val pillW = if (badge != null && badgeText != null) 26 * d + speedPaint.measureText(badgeText) else 0f
    val pillHalf = if (pillW > 0) badgeR - 11 * d + pillW + pad else 0f
    val w = maxOf(circle + pad * 2 + sideExtra * 2, labelW + pad * 2, pillHalf * 2).toInt()
    val top = pad + labelH + gap
    val h = (top + circle + pointer).toInt()
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    bitmap.density = context.resources.displayMetrics.densityDpi
    val canvas = Canvas(bitmap)
    val cx = w / 2f
    val cy = top + circle / 2

    val white = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (sos) 0xFFE5484D.toInt() else android.graphics.Color.WHITE
        setShadowLayer(3 * d, 0f, 1 * d, 0x55000000)
    }
    if (labelText != null) {
        val pill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (sos) 0xFFE5484D.toInt() else android.graphics.Color.WHITE
            setShadowLayer(3 * d, 0f, 1 * d, 0x44000000)
        }
        val rect = RectF(cx - labelW / 2, pad, cx + labelW / 2, pad + labelH)
        canvas.drawRoundRect(rect, labelH / 2, labelH / 2, pill)
        canvas.drawText(labelText, cx, rect.centerY() - (labelPaint.descent() + labelPaint.ascent()) / 2, labelPaint)
    }
    val tip = Path().apply {
        moveTo(cx - 8 * d, cy + circle / 2 - 6 * d)
        lineTo(cx + 8 * d, cy + circle / 2 - 6 * d)
        lineTo(cx, h.toFloat())
        close()
    }
    canvas.drawPath(tip, white)
    canvas.drawCircle(cx, cy, circle / 2 - d, white)

    val r = circle / 2 - border - d
    if (photo != null) {
        val save = canvas.save()
        canvas.clipPath(Path().apply { addCircle(cx, cy, r, Path.Direction.CW) })
        canvas.drawBitmap(photo, null, RectF(cx - r, cy - r, cx + r, cy + r), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        canvas.restoreToCount(save)
    } else {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(cx - r, cy - r, cx + r, cy + r, gradient[0], gradient[1], Shader.TileMode.CLAMP)
        }
        canvas.drawCircle(cx, cy, r, fill)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = if (isMe) 14 * d else 22 * d
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val label = if (isMe) "Moi" else name.trim().firstOrNull()?.uppercase() ?: "?"
        canvas.drawText(label, cx, cy - (text.descent() + text.ascent()) / 2, text)
    }

    if (badge != null) {
        val bx = cx - r * 0.78f
        val by = cy - r * 0.78f
        val bubble = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            setShadowLayer(2 * d, 0f, 1 * d, 0x44000000)
        }
        val emoji = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13 * d; textAlign = Paint.Align.CENTER }
        if (badgeText != null) {
            // Pastille « 🚗 42 km/h » : son bord droit reste là où était le badge rond.
            val right = bx + 11 * d
            val rect = RectF(right - pillW, by - 11 * d, right, by + 11 * d)
            canvas.drawRoundRect(rect, 11 * d, 11 * d, bubble)
            val ex = rect.left + 13 * d
            canvas.drawText(badge, ex, by - (emoji.descent() + emoji.ascent()) / 2, emoji)
            canvas.drawText(badgeText, ex + 11 * d, by - (speedPaint.descent() + speedPaint.ascent()) / 2, speedPaint)
        } else {
            canvas.drawCircle(bx, by, 11 * d, bubble)
            canvas.drawText(badge, bx, by - (emoji.descent() + emoji.ascent()) / 2, emoji)
        }
    }

    // Bouclier « parent » en haut à droite : les pastilles d'état descendent d'un cran.
    if (parent) {
        val sx = cx + r * 0.72f
        val sy = cy - r * 0.72f
        canvas.drawCircle(sx, sy, 10 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            setShadowLayer(2 * d, 0f, 1 * d, 0x44000000)
        })
        androidx.core.content.ContextCompat.getDrawable(context, fr.kinwaypoint.app.R.drawable.ic_parent_shield)?.let { shield ->
            val half = 7.5f * d
            shield.setBounds((sx - half).toInt(), (sy - half).toInt(), (sx + half).toInt(), (sy + half).toInt())
            shield.draw(canvas)
        }
    }

    sideBadges.take(2).forEachIndexed { i, emojiText ->
        val bx = cx + r + 4 * d
        val by = (if (parent) cy else cy - r * 0.85f) + i * 21 * d
        canvas.drawCircle(bx, by, 10 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            setShadowLayer(2 * d, 0f, 1 * d, 0x44000000)
        })
        val emoji = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11 * d; textAlign = Paint.Align.CENTER }
        canvas.drawText(emojiText, bx, by - (emoji.descent() + emoji.ascent()) / 2, emoji)
    }

    if (status != null) {
        val dot = 6 * d
        // Avec bouclier et pastilles d'état à droite, la pastille de connexion passe à gauche.
        val dx = if (parent && sideBadges.size >= 2) cx - r * 0.72f else cx + r * 0.72f
        val dy = cy + r * 0.72f
        canvas.drawCircle(dx, dy, dot + 2 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE })
        canvas.drawCircle(dx, dy, dot, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = status })
    }
    return bitmap
}

// --- Lieux ------------------------------------------------------------------------

/** 🪫 (batterie faible) si le téléphone sait l'afficher, sinon 🔋. */
internal val LowBatteryEmoji: String by lazy {
    if (Paint().hasGlyph("🪫")) "🪫" else "🔋"
}

/** Pastilles d'état d'un membre : silencieux, batterie faible (hors charge). */
internal fun statusBadges(position: fr.kinwaypoint.app.net.MemberPosition?): List<String> = listOfNotNull(
    if (position?.ringer == "silent") "🔇" else null,
    if ((position?.battery ?: 100) < 20 && position?.charging != true) LowBatteryEmoji else null,
)

/** Vitesse à afficher à côté du badge 🚗 / 🚶 de l'avatar, ou null à l'arrêt. */
internal fun speedText(position: fr.kinwaypoint.app.net.MemberPosition?): String? {
    val p = position ?: return null
    if (p.activity !in setOf("walking", "bike", "vehicle")) return null
    return p.kmh?.takeIf { it >= 1 }?.let { "${it.toInt()} km/h" }
}

/** Emoji d'un type de lieu (dessiné sur la carte) et libellé. */
internal fun placeEmoji(icon: String) = PlaceIcons.firstOrNull { it.key == icon }?.emoji ?: "📍"

/** Types de lieux : clé enregistrée sur le serveur, emoji affiché, libellé proposé. */
internal data class PlaceIcon(val key: String, val emoji: String, val label: String)

internal val PlaceIcons = listOf(
    PlaceIcon("home", "🏠", "Maison"),
    PlaceIcon("school", "🏫", "École"),
    PlaceIcon("college", "🎓", "Collège / lycée"),
    PlaceIcon("work", "💼", "Travail"),
    PlaceIcon("sport", "⚽", "Sport"),
    PlaceIcon("music", "🎵", "Musique"),
    PlaceIcon("friends", "👫", "Amis"),
    PlaceIcon("family", "👵", "Famille"),
    PlaceIcon("doctor", "🏥", "Santé"),
    PlaceIcon("park", "🌳", "Parc"),
    PlaceIcon("library", "📚", "Bibliothèque"),
    PlaceIcon("shop", "🛒", "Courses"),
    PlaceIcon("food", "🍽️", "Restaurant"),
    PlaceIcon("station", "🚉", "Gare / arrêt"),
    PlaceIcon("star", "⭐", "Favori"),
    PlaceIcon("other", "📍", "Autre"),
)

/** Compatibilité avec l'ancien écran (couples clé / libellé). */
internal val PlaceTypes = PlaceIcons.map { it.key to it.label }

private fun circlePolygon(lat: Double, lon: Double, radius: Double): Polygon {
    val points = (0..64).map { i ->
        val angle = Math.toRadians(i * 360.0 / 64)
        val dLat = radius / 111_320.0 * kotlin.math.cos(angle)
        val dLon = radius / (111_320.0 * kotlin.math.cos(Math.toRadians(lat))) * kotlin.math.sin(angle)
        Point.fromLngLat(lon + dLon, lat + dLat)
    }
    return Polygon.fromLngLats(listOf(points))
}

/** Pastille ronde blanche avec l'emoji du lieu. */
private fun placeBitmap(context: Context, icon: String, colorHex: String): Bitmap {
    val d = context.resources.displayMetrics.density
    val size = (34 * d).toInt()
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    bitmap.density = context.resources.displayMetrics.densityDpi
    val canvas = Canvas(bitmap)
    val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = runCatching { android.graphics.Color.parseColor(colorHex) }.getOrDefault(0xFF5B5BD6.toInt())
        setShadowLayer(2 * d, 0f, 1 * d, 0x44000000)
    }
    canvas.drawRoundRect(RectF(2 * d, 2 * d, size - 2 * d, size - 2 * d), 10 * d, 10 * d, bg)
    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 17 * d; textAlign = Paint.Align.CENTER }
    canvas.drawText(placeEmoji(icon), size / 2f, size / 2f - (text.descent() + text.ascent()) / 2, text)
    return bitmap
}

/** Affiche les lieux sur la carte. */
/** Affiche (ou efface, meters = null) le cercle de précision autour d'une position. */
internal fun Style.setAccuracy(lat: Double, lon: Double, meters: Double?, color: Int) {
    safely {
        val features = meters?.takeIf { it >= 5 }?.let {
            listOf(Feature.fromGeometry(circlePolygon(lat, lon, it.coerceAtMost(3000.0))).apply { addStringProperty("color", hex(color)) })
        } ?: emptyList()
        getSourceAs<GeoJsonSource>(ACCURACY_SOURCE)?.setGeoJson(FeatureCollection.fromFeatures(features))
    }
}

// --- Fraîcheur et précision des positions ---------------------------------------------

/** Couleur selon l'ancienneté : vert < 15 min, orange < 1 h, rouge au-delà. */
internal fun freshnessColor(fixTime: Long, now: Long = System.currentTimeMillis()): Int = when {
    now - fixTime < 15 * 60_000L -> 0xFF12B886.toInt()
    // Orange plus soutenu que l'ambre : lisible en texte sur fond clair.
    now - fixTime < 60 * 60_000L -> 0xFFE67700.toInt()
    else -> 0xFFE5484D.toInt()
}

/** Couleur selon la précision : vert ≤ 30 m, orange ≤ 100 m, rouge au-delà. */
internal fun accuracyColor(meters: Double): Int = when {
    meters <= 30 -> 0xFF12B886.toInt()
    meters <= 100 -> 0xFFE67700.toInt()
    else -> 0xFFE5484D.toInt()
}

/** « précise », « approximative », « peu précise ». */
internal fun accuracyWord(meters: Double): String = when {
    meters <= 30 -> "précise"
    meters <= 100 -> "approximative"
    else -> "peu précise"
}

internal fun Style.setPlaces(context: Context, places: List<Place>) {
    safely {
        places.forEach { addImage("place-${it.id}", placeBitmap(context, it.icon, it.color)) }
        getSourceAs<GeoJsonSource>(PLACE_AREA_SOURCE)?.setGeoJson(
            FeatureCollection.fromFeatures(
                places.map {
                    Feature.fromGeometry(circlePolygon(it.latitude, it.longitude, it.radius)).apply { addStringProperty("color", it.color) }
                },
            ),
        )
        getSourceAs<GeoJsonSource>(PLACE_PIN_SOURCE)?.setGeoJson(
            FeatureCollection.fromFeatures(
                places.map { p ->
                    Feature.fromGeometry(Point.fromLngLat(p.longitude, p.latitude)).apply {
                        addStringProperty("icon", "place-${p.id}")
                        addStringProperty("name", p.name)
                        addStringProperty("color", p.color)
                    }
                },
            ),
        )
    }
}

/** Lieu dans lequel se trouve ce point (le plus proche s'il y en a plusieurs). */
/**
 * Lieu d'un membre : d'abord par le Wi-Fi (connecté au Wi-Fi d'un lieu = il y
 * est, même si le GPS est imprécis à l'intérieur), sinon par la position.
 */
internal fun placeFor(position: fr.kinwaypoint.app.net.MemberPosition?, places: List<Place>): Place? {
    val p = position ?: return null
    p.wifi?.let { ssid -> places.firstOrNull { it.ssid?.equals(ssid, ignoreCase = true) == true }?.let { return it } }
    return placeAt(p.latitude, p.longitude, places)
}

/** Le membre est-il reconnu dans ce lieu grâce à son Wi-Fi ? */
internal fun inPlaceByWifi(position: fr.kinwaypoint.app.net.MemberPosition?, place: Place?): Boolean =
    position?.wifi != null && place?.ssid?.equals(position.wifi, ignoreCase = true) == true

internal fun placeAt(latitude: Double, longitude: Double, places: List<Place>): Place? {
    val result = FloatArray(1)
    return places.mapNotNull { p ->
        Location.distanceBetween(latitude, longitude, p.latitude, p.longitude, result)
        if (result[0] <= p.radius) p to result[0] else null
    }.minByOrNull { it.second }?.first
}

/** Depuis quand le tracé est-il dans ce lieu (en remontant le temps), ou null. */
internal fun inPlaceSince(trace: List<TracePoint>, place: Place): Long? {
    val result = FloatArray(1)
    var since: Long? = null
    for (p in trace.asReversed()) {
        Location.distanceBetween(p.latitude, p.longitude, place.latitude, place.longitude, result)
        if (result[0] > place.radius) break
        since = p.time
    }
    return since
}

/** « 12 min », « 2 h 05 ». */
internal fun shortDuration(millis: Long): String {
    val minutes = (millis / 60_000).coerceAtLeast(0)
    return if (minutes < 60) "$minutes min" else "${minutes / 60} h ${String.format(java.util.Locale.FRANCE, "%02d", minutes % 60)}"
}

/** Position de ce téléphone, mise à jour toutes les 10 s tant que l'écran est affiché. */
@SuppressLint("MissingPermission")
@Composable
internal fun rememberMyLocation(enabled: Boolean): Location? {
    val context = LocalContext.current
    var location by remember { mutableStateOf<Location?>(null) }

    DisposableEffect(enabled) {
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        // Méthodes toutes implémentées : abstraites jusqu'à Android 10.
        val listener = object : LocationListener {
            override fun onLocationChanged(l: Location) {
                location = l
            }
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
            @Deprecated("Requis jusqu'à Android 10")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        if (enabled) {
            val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
            providers.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
                .maxByOrNull { it.time }
                ?.let { location = it }
            providers.forEach { p ->
                runCatching { manager.requestLocationUpdates(p, 10_000L, 5f, listener, Looper.getMainLooper()) }
            }
        }
        onDispose { runCatching { manager.removeUpdates(listener) } }
    }
    return location
}
