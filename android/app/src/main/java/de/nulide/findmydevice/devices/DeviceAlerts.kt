package de.nulide.findmydevice.devices

import androidx.annotation.Keep
import de.nulide.findmydevice.data.FmdLocation
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

const val LOW_BATTERY_PERCENT = 15
private const val BATTERY_RECOVERED_PERCENT = 25
const val SILENT_AFTER_MILLIS = 2 * 60 * 60 * 1000L
private const val MAX_USEFUL_ACCURACY_METERS = 200f

/** What we have already told the user, so that each event is only reported once. */
@Keep
data class AlertState(
    val lowBattery: Boolean = false,
    val silent: Boolean = false,
    val sim: String? = null,
    val insidePlaces: Map<String, Boolean> = emptyMap(),
)

sealed interface DeviceAlert {
    data class LowBattery(val percent: Int) : DeviceAlert
    data class Silent(val since: Long) : DeviceAlert
    data object SimChanged : DeviceAlert
    data class Arrived(val place: String) : DeviceAlert
    data class Left(val place: String) : DeviceAlert
}

fun evaluateAlerts(
    state: AlertState,
    status: DeviceStatus?,
    location: FmdLocation?,
    places: List<Place>,
    now: Long,
): Pair<AlertState, List<DeviceAlert>> {
    val alerts = mutableListOf<DeviceAlert>()
    var new = state

    if (status != null) {
        val low = status.battery <= LOW_BATTERY_PERCENT && !status.charging
        val recovered = status.battery >= BATTERY_RECOVERED_PERCENT || status.charging
        if (low && !state.lowBattery) {
            alerts += DeviceAlert.LowBattery(status.battery)
            new = new.copy(lowBattery = true)
        } else if (recovered) {
            new = new.copy(lowBattery = false)
        }

        // "unknown" also happens briefly after every reboot
        if (status.sim != SIM_UNKNOWN) {
            if (state.sim != null && state.sim != status.sim) alerts += DeviceAlert.SimChanged
            new = new.copy(sim = status.sim)
        }
    }

    val lastSeen = maxOf(status?.date ?: 0, location?.timeMillis ?: 0)
    if (lastSeen > 0) {
        val silent = now - lastSeen > SILENT_AFTER_MILLIS
        if (silent && !state.silent) alerts += DeviceAlert.Silent(lastSeen)
        new = new.copy(silent = silent)
    }

    val inside = state.insidePlaces.filterKeys { name -> places.any { it.name == name } }.toMutableMap()
    val accuracy = location?.accuracy ?: 0f
    if (location != null && accuracy <= MAX_USEFUL_ACCURACY_METERS) {
        for (place in places) {
            val distance = distanceMeters(place.lat, place.lon, location.lat, location.lon)
            val nowInside = when {
                distance <= place.radiusMeters -> true
                // A margin, so that GPS jitter at the edge doesn't cause a stream of alerts
                distance > place.radiusMeters * 1.2 + accuracy -> false
                else -> continue
            }
            val wasInside = inside.put(place.name, nowInside)
            if (wasInside != null && wasInside != nowInside) {
                alerts += if (nowInside) DeviceAlert.Arrived(place.name) else DeviceAlert.Left(place.name)
            }
        }
    }
    return new.copy(insidePlaces = inside) to alerts
}

fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
    return 2 * 6_371_000.0 * asin(sqrt(a.coerceIn(0.0, 1.0)))
}
