package io.github.vitalyostanin.geoshare.map

import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.vitalyostanin.geoshare.R
import io.github.vitalyostanin.geoshare.collection.GEOFENCE_DEFAULT_RADIUS_METERS
import io.github.vitalyostanin.geoshare.collection.GEOFENCE_MAX_NAME_LENGTH
import io.github.vitalyostanin.geoshare.collection.GEOFENCE_MAX_RADIUS_METERS
import io.github.vitalyostanin.geoshare.collection.GEOFENCE_MIN_RADIUS_METERS
import io.github.vitalyostanin.geoshare.collection.GEOFENCE_PRESETS
import io.github.vitalyostanin.geoshare.collection.GEOFENCE_SLOT_IDS
import io.github.vitalyostanin.geoshare.collection.GeoPoint
import io.github.vitalyostanin.geoshare.collection.NamedGeofence
import io.github.vitalyostanin.geoshare.collection.clampRadius
import io.github.vitalyostanin.geoshare.collection.nextAvailableZoneSlot
import io.github.vitalyostanin.geoshare.collection.sanitizeZoneName
import kotlinx.coroutines.launch
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import kotlin.math.roundToInt

private const val PICKER_CIRCLE_SOURCE = "picker-circle"
private const val PICKER_PIN_SOURCE = "picker-pin"
private const val PICKER_FILL_LAYER = "picker-fill"
private const val PICKER_LINE_LAYER = "picker-line"
private const val PICKER_PIN_LAYER = "picker-pin"
private const val PICKER_COLOUR = "#1E88E5"
private const val PICKER_FILL_OPACITY = 0.16f
private const val PICKER_LINE_WIDTH = 2f
private const val PICKER_PIN_RADIUS = 7f
private const val PICKER_ZOOM = 15.0

/** Actions for creating, editing, toggling, and deleting `zone_1`..`zone_5`. */
data class GeofenceActions(
    val onSave: suspend (
        zoneId: String,
        name: String,
        latitude: Double,
        longitude: Double,
        radiusMetres: Double,
        enabled: Boolean,
        isNew: Boolean,
    ) -> WriteOutcome,
    val onDelete: suspend (zoneId: String, zoneName: String) -> WriteOutcome,
)

private data class ZoneDraft(
    val zoneId: String,
    val isNew: Boolean,
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val radiusMetres: Double,
    val enabled: Boolean,
)

/**
 * CRUD screen for the 5 fixed family alert zones (`zone_1`..`zone_5`).
 * Disables adding once 5/5 slots are used; server rules enforce the same cap.
 */
@Composable
fun GeofencesScreen(
    zones: List<NamedGeofence>,
    defaultCenter: GeoPoint?,
    actions: GeofenceActions,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<ZoneDraft?>(null) }
    var deleting by remember { mutableStateOf<NamedGeofence?>(null) }
    var saving by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val nextSlot = remember(zones) { nextAvailableZoneSlot(zones.map { it.id }) }
    val maxCount = GEOFENCE_SLOT_IDS.size
    val writeFailedText = stringResource(R.string.geofences_write_failed)
    val linkLostText = stringResource(R.string.link_lost_action)

    Surface(modifier = modifier.fillMaxSize()) {
        Column(
            modifier =
            Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState()),
        ) {
            GeofencesHeader(count = zones.size, maxCount = maxCount, onClose = onClose)
            HorizontalDivider()

            Text(
                text = stringResource(R.string.geofences_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )

            errorMessage?.let { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            if (zones.isEmpty()) {
                Text(
                    text = stringResource(R.string.geofences_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                zones.forEach { zone ->
                    GeofenceRow(
                        zone = zone,
                        enabled = !saving,
                        onToggle = { checked ->
                            saving = true
                            errorMessage = null
                            scope.launch {
                                val outcome =
                                    actions.onSave(
                                        zone.id,
                                        zone.name,
                                        zone.latitude,
                                        zone.longitude,
                                        zone.radiusMetres,
                                        checked,
                                        false,
                                    )
                                saving = false
                                errorMessage =
                                    outcomeErrorText(outcome, writeFailedText, linkLostText)
                            }
                        },
                        onEdit = {
                            errorMessage = null
                            editing = ZoneDraft(
                                zoneId = zone.id,
                                isNew = false,
                                name = zone.name,
                                latitude = zone.latitude,
                                longitude = zone.longitude,
                                radiusMetres = zone.radiusMetres,
                                enabled = zone.enabled,
                            )
                        },
                        onDelete = { deleting = zone },
                    )
                    HorizontalDivider()
                }
            }

            Button(
                onClick = {
                    val slot = nextSlot ?: return@Button
                    val center = defaultCenter ?: GeoPoint(0.0, 0.0)
                    errorMessage = null
                    editing = ZoneDraft(
                        zoneId = slot,
                        isNew = true,
                        name = "",
                        latitude = center.latitude,
                        longitude = center.longitude,
                        radiusMetres = GEOFENCE_DEFAULT_RADIUS_METERS,
                        enabled = true,
                    )
                },
                enabled = nextSlot != null && !saving,
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            ) {
                Text(text = stringResource(R.string.geofences_add))
            }

            if (nextSlot == null) {
                Text(
                    text = stringResource(R.string.geofences_limit_reached, maxCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                )
            }
        }
    }

    editing?.let { draft ->
        GeofenceEditorDialog(
            draft = draft,
            saving = saving,
            errorMessage = errorMessage,
            onDismiss = { if (!saving) editing = null },
            onConfirm = { updated ->
                saving = true
                errorMessage = null
                scope.launch {
                    val outcome =
                        actions.onSave(
                            updated.zoneId,
                            updated.name,
                            updated.latitude,
                            updated.longitude,
                            updated.radiusMetres,
                            updated.enabled,
                            updated.isNew,
                        )
                    saving = false
                    val err = outcomeErrorText(outcome, writeFailedText, linkLostText)
                    if (err == null) {
                        editing = null
                    } else {
                        errorMessage = err
                    }
                }
            },
        )
    }

    deleting?.let { zone ->
        AlertDialog(
            onDismissRequest = { if (!saving) deleting = null },
            title = { Text(text = stringResource(R.string.geofences_delete_title, zone.name)) },
            text = { Text(text = stringResource(R.string.geofences_delete_body)) },
            confirmButton = {
                TextButton(
                    enabled = !saving,
                    onClick = {
                        saving = true
                        errorMessage = null
                        scope.launch {
                            val outcome = actions.onDelete(zone.id, zone.name)
                            saving = false
                            deleting = null
                            errorMessage = outcomeErrorText(outcome, writeFailedText, linkLostText)
                        }
                    },
                ) {
                    Text(text = stringResource(R.string.geofences_delete))
                }
            },
            dismissButton = {
                TextButton(enabled = !saving, onClick = { deleting = null }) {
                    Text(text = stringResource(R.string.geofences_cancel))
                }
            },
        )
    }
}

@Composable
private fun GeofencesHeader(count: Int, maxCount: Int, onClose: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.geofences_title, count, maxCount),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onClose) {
            Text(text = stringResource(R.string.settings_close))
        }
    }
}

@Composable
private fun GeofenceRow(
    zone: NamedGeofence,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = zone.name, style = MaterialTheme.typography.titleMedium)
            Text(
                text = stringResource(
                    R.string.geofences_row_subtitle,
                    zone.radiusMetres.roundToInt(),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(enabled = enabled, onClick = onEdit) {
                    Text(text = stringResource(R.string.geofences_edit))
                }
                TextButton(enabled = enabled, onClick = onDelete) {
                    Text(text = stringResource(R.string.geofences_delete))
                }
            }
        }
        Switch(checked = zone.enabled, onCheckedChange = onToggle, enabled = enabled)
    }
}

@Composable
private fun GeofenceEditorDialog(
    draft: ZoneDraft,
    saving: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onConfirm: (ZoneDraft) -> Unit,
) {
    var name by remember(draft.zoneId, draft.isNew) { mutableStateOf(draft.name) }
    var lat by remember(draft.zoneId, draft.isNew) { mutableDoubleStateOf(draft.latitude) }
    var lng by remember(draft.zoneId, draft.isNew) { mutableDoubleStateOf(draft.longitude) }
    var radius by remember(draft.zoneId, draft.isNew) {
        mutableFloatStateOf(clampRadius(draft.radiusMetres).toFloat())
    }
    var mapCenter by remember(draft.zoneId, draft.isNew) {
        mutableStateOf(GeoPoint(draft.latitude, draft.longitude))
    }
    val validName = sanitizeZoneName(name)
    val dark = MaterialTheme.colorScheme.surface.luminance() < HALF_LIT

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(
                        if (draft.isNew) {
                            R.string.geofences_editor_add_title
                        } else {
                            R.string.geofences_editor_edit_title
                        },
                    ),
                    style = MaterialTheme.typography.titleLarge,
                )

                PresetRow(selectedName = name, onPick = { name = it })

                OutlinedTextField(
                    value = name,
                    onValueChange = { if (it.length <= GEOFENCE_MAX_NAME_LENGTH) name = it },
                    label = { Text(text = stringResource(R.string.geofences_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Text(
                    text = stringResource(R.string.geofences_radius_label, radius.roundToInt()),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Slider(
                    value = radius,
                    onValueChange = { radius = it },
                    valueRange = GEOFENCE_MIN_RADIUS_METERS.toFloat()..
                        GEOFENCE_MAX_RADIUS_METERS.toFloat(),
                )

                Text(
                    text = stringResource(R.string.geofences_map_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Box(modifier = Modifier.fillMaxWidth().height(260.dp)) {
                    GeofencePickerMap(
                        pin = GeoPoint(lat, lng),
                        radiusMetres = radius.toDouble(),
                        dark = dark,
                        onPickPoint = { picked ->
                            lat = picked.latitude
                            lng = picked.longitude
                        },
                        onCenterChanged = { center -> mapCenter = center },
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                TextButton(
                    onClick = {
                        lat = mapCenter.latitude
                        lng = mapCenter.longitude
                    },
                ) {
                    Text(text = stringResource(R.string.geofences_use_center))
                }

                errorMessage?.let { text ->
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(enabled = !saving, onClick = onDismiss) {
                        Text(text = stringResource(R.string.geofences_cancel))
                    }
                    Button(
                        enabled = !saving && validName != null,
                        onClick = {
                            onConfirm(
                                draft.copy(
                                    name = validName ?: return@Button,
                                    latitude = lat,
                                    longitude = lng,
                                    radiusMetres = radius.toDouble(),
                                ),
                            )
                        },
                    ) {
                        Text(text = stringResource(R.string.geofences_save))
                    }
                }
            }
        }
    }
}

@Composable
private fun PresetRow(selectedName: String, onPick: (String) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        GEOFENCE_PRESETS.forEach { preset ->
            FilterChip(
                selected = selectedName.equals(preset, ignoreCase = true),
                onClick = { onPick(preset) },
                label = { Text(text = preset) },
            )
        }
    }
}

@Composable
private fun GeofencePickerMap(
    pin: GeoPoint,
    radiusMetres: Double,
    dark: Boolean,
    onPickPoint: (GeoPoint) -> Unit,
    onCenterChanged: (GeoPoint) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val holder = remember { PickerMapHolder(createPickerMapView(context)) }
    holder.onPickPoint = onPickPoint
    holder.onCenterChanged = onCenterChanged

    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> holder.view.onStart()
                    Lifecycle.Event.ON_RESUME -> holder.view.onResume()
                    Lifecycle.Event.ON_PAUSE -> holder.view.onPause()
                    Lifecycle.Event.ON_STOP -> holder.view.onStop()
                    Lifecycle.Event.ON_DESTROY -> holder.destroy()
                    else -> Unit
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            holder.destroy()
        }
    }

    AndroidView(factory = { holder.view }, modifier = modifier) {
        holder.update(pin, radiusMetres, dark)
    }
}

private class PickerMapHolder(val view: MapView) {
    private var map: MapLibreMap? = null
    private var style: Style? = null
    private var pin = GeoPoint(0.0, 0.0)
    private var radiusMetres = GEOFENCE_DEFAULT_RADIUS_METERS
    private var dark = false
    private var centred = false
    private var destroyed = false

    var onPickPoint: (GeoPoint) -> Unit = {}
    var onCenterChanged: (GeoPoint) -> Unit = {}

    init {
        view.getMapAsync { ready ->
            map = ready
            ready.uiSettings.isRotateGesturesEnabled = false
            ready.uiSettings.isTiltGesturesEnabled = false
            ready.uiSettings.isLogoEnabled = false
            ready.addOnMapClickListener { latLng ->
                onPickPoint(GeoPoint(latLng.latitude, latLng.longitude))
                true
            }
            ready.addOnCameraIdleListener {
                val target = ready.cameraPosition.target ?: return@addOnCameraIdleListener
                onCenterChanged(GeoPoint(target.latitude, target.longitude))
            }
            ready.setStyle(Style.Builder().fromJson(STYLE_JSON)) { loaded ->
                loaded.addSource(GeoJsonSource(PICKER_CIRCLE_SOURCE))
                loaded.addSource(GeoJsonSource(PICKER_PIN_SOURCE))
                loaded.addLayer(
                    FillLayer(PICKER_FILL_LAYER, PICKER_CIRCLE_SOURCE).withProperties(
                        PropertyFactory.fillColor(PICKER_COLOUR),
                        PropertyFactory.fillOpacity(PICKER_FILL_OPACITY),
                    ),
                )
                loaded.addLayer(
                    LineLayer(PICKER_LINE_LAYER, PICKER_CIRCLE_SOURCE).withProperties(
                        PropertyFactory.lineColor(PICKER_COLOUR),
                        PropertyFactory.lineWidth(PICKER_LINE_WIDTH),
                    ),
                )
                loaded.addLayer(
                    CircleLayer(PICKER_PIN_LAYER, PICKER_PIN_SOURCE).withProperties(
                        PropertyFactory.circleColor(PICKER_COLOUR),
                        PropertyFactory.circleRadius(PICKER_PIN_RADIUS),
                        PropertyFactory.circleStrokeColor("#FFFFFF"),
                        PropertyFactory.circleStrokeWidth(2f),
                    ),
                )
                style = loaded
                paintTiles()
                drawPreview()
            }
        }
    }

    fun update(nextPin: GeoPoint, nextRadius: Double, nextDark: Boolean) {
        pin = nextPin
        radiusMetres = nextRadius
        if (nextDark != dark) {
            dark = nextDark
            paintTiles()
        }
        drawPreview()
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        view.onStop()
        view.onDestroy()
    }

    private fun paintTiles() {
        style?.getLayerAs<RasterLayer>(TILE_LAYER)?.setProperties(
            PropertyFactory.rasterBrightnessMin(if (dark) 1f else 0f),
            PropertyFactory.rasterBrightnessMax(if (dark) 0f else 1f),
            PropertyFactory.rasterHueRotate(if (dark) NIGHT_HUE_TURN else 0f),
            PropertyFactory.rasterSaturation(if (dark) NIGHT_SATURATION else 0f),
            PropertyFactory.rasterContrast(if (dark) NIGHT_CONTRAST else 0f),
        )
    }

    private fun drawPreview() {
        val loaded = style ?: return
        val ring = accuracyRing(pin.latitude, pin.longitude, radiusMetres)
        val polygon =
            Polygon.fromLngLats(
                listOf(ring.map { (lng, lat) -> Point.fromLngLat(lng, lat) }),
            )
        loaded.getSourceAs<GeoJsonSource>(PICKER_CIRCLE_SOURCE)
            ?.setGeoJson(FeatureCollection.fromFeature(Feature.fromGeometry(polygon)))
        loaded.getSourceAs<GeoJsonSource>(PICKER_PIN_SOURCE)
            ?.setGeoJson(
                FeatureCollection.fromFeature(
                    Feature.fromGeometry(Point.fromLngLat(pin.longitude, pin.latitude)),
                ),
            )
        if (!centred) {
            centred = true
            map?.moveCamera(
                CameraUpdateFactory.newLatLngZoom(LatLng(pin.latitude, pin.longitude), PICKER_ZOOM),
            )
        }
    }
}

private fun createPickerMapView(context: Context): MapView {
    MapLibre.getInstance(context)

    return MapView(context).apply { onCreate(null) }
}

private fun outcomeErrorText(
    outcome: WriteOutcome,
    writeFailedText: String,
    linkLostText: String,
): String? = when (outcome) {
    WriteOutcome.Done -> null
    WriteOutcome.Unanswered -> linkLostText
    WriteOutcome.Refused -> writeFailedText
}
