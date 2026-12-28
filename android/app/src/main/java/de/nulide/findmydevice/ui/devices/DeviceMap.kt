package de.nulide.findmydevice.ui.devices

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import de.nulide.findmydevice.BuildConfig
import de.nulide.findmydevice.R
import de.nulide.findmydevice.data.FmdLocation
import de.nulide.findmydevice.utils.SingletonHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.tan

data class TileKey(val zoom: Int, val x: Int, val y: Int)

/** Web Mercator position, where the whole world is 1x1. */
internal fun project(lat: Double, lon: Double): Pair<Double, Double> {
    val rad = Math.toRadians(lat.coerceIn(-85.05, 85.05))
    return (lon + 180) / 360 to (1 - ln(tan(rad) + 1 / cos(rad)) / PI) / 2
}

private class TileLoader private constructor(context: Context) {
    companion object : SingletonHolder<TileLoader, Context>({ TileLoader(it.applicationContext) })

    private val client = OkHttpClient.Builder()
        .cache(Cache(File(context.cacheDir, "map_tiles"), 50L * 1024 * 1024))
        .build()

    suspend fun load(key: TileKey): ImageBitmap? = withContext(Dispatchers.IO) {
        runCatching {
            // OpenStreetMap requires a user agent that identifies the app
            val request = Request.Builder()
                .url("https://tile.openstreetmap.org/${key.zoom}/${key.x}/${key.y}.png")
                .header("User-Agent", "fmd-orange/${BuildConfig.VERSION_NAME}")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                BitmapFactory.decodeStream(response.body.byteStream())?.asImageBitmap()
            }
        }.getOrNull()
    }
}

/** Shows the track of [locations] on OpenStreetMap, centred on [selected]. */
@Composable
fun DeviceMap(locations: List<FmdLocation>, selected: FmdLocation, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var zoom by rememberSaveable { mutableIntStateOf(16) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val tiles = remember { mutableStateMapOf<TileKey, ImageBitmap>() }

    val tilePx = 256 * LocalDensity.current.density / 1.5
    val worldPx = tilePx * (1 shl zoom)
    val (cx, cy) = project(selected.lat, selected.lon)
    val left = cx * worldPx - size.width / 2.0
    val top = cy * worldPx - size.height / 2.0

    val visible = remember(size, zoom, selected.lat, selected.lon) {
        if (size == IntSize.Zero) emptyList() else {
            val count = 1 shl zoom
            val xs = floor(left / tilePx).toInt()..floor((left + size.width) / tilePx).toInt()
            val ys = floor(top / tilePx).toInt()..floor((top + size.height) / tilePx).toInt()
            ys.filter { it in 0 until count }.flatMap { y -> xs.map { TileKey(zoom, it, y) } }
        }
    }
    LaunchedEffect(visible) {
        tiles.keys.filter { it !in visible }.forEach { tiles.remove(it) }
        visible.filter { it !in tiles }.forEach { key ->
            launch {
                val wrapped = key.copy(x = key.x.mod(1 shl key.zoom)) // across the date line
                TileLoader.getInstance(context).load(wrapped)?.let { tiles[key] = it }
            }
        }
    }

    val trackColor = MaterialTheme.colorScheme.primary
    Box(modifier.clipToBounds().background(MaterialTheme.colorScheme.surfaceVariant)) {
        Canvas(Modifier.fillMaxSize().onSizeChanged { size = it }) {
            for (key in visible) {
                val image = tiles[key] ?: continue
                val x = (key.x * tilePx - left).roundToInt()
                val y = (key.y * tilePx - top).roundToInt()
                // Measure up to the next tile, so that rounding doesn't leave gaps
                val w = ((key.x + 1) * tilePx - left).roundToInt() - x
                val h = ((key.y + 1) * tilePx - top).roundToInt() - y
                drawImage(image, dstOffset = IntOffset(x, y), dstSize = IntSize(w, h))
            }

            fun toScreen(loc: FmdLocation): Offset {
                val (x, y) = project(loc.lat, loc.lon)
                return Offset((x * worldPx - left).toFloat(), (y * worldPx - top).toFloat())
            }
            locations.map(::toScreen).zipWithNext { a, b ->
                drawLine(trackColor, a, b, strokeWidth = 3.dp.toPx(), alpha = 0.7f)
            }

            val center = toScreen(selected)
            selected.accuracy?.let { meters ->
                val metersPerPx = 40_075_016.7 * cos(Math.toRadians(selected.lat)) / worldPx
                val radius = (meters / metersPerPx).toFloat()
                drawCircle(trackColor, radius, center, alpha = 0.15f)
                drawCircle(trackColor, radius, center, alpha = 0.6f, style = Stroke(1.dp.toPx()))
            }
            drawCircle(Color.White, 9.dp.toPx(), center)
            drawCircle(trackColor, 7.dp.toPx(), center)
        }
        Column(Modifier.align(Alignment.TopEnd).padding(8.dp)) {
            FilledTonalButton({ zoom = (zoom + 1).coerceAtMost(19) }) { Text("+") }
            FilledTonalButton({ zoom = (zoom - 1).coerceAtLeast(2) }) { Text("−") }
        }
        Text(
            stringResource(R.string.map_attribution),
            Modifier.align(Alignment.BottomEnd).background(Color.White.copy(alpha = 0.7f)).padding(2.dp),
            color = Color.Black,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}
