package de.nulide.findmydevice.devices

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.telephony.TelephonyManager
import androidx.annotation.Keep
import androidx.core.location.LocationManagerCompat
import de.nulide.findmydevice.BuildConfig

/**
 * A snapshot of the phone's state. Uploaded (encrypted) next to the location.
 *
 * The field names are part of the protocol: the web interface reads them, too.
 */
@Keep
data class DeviceStatus(
    val date: Long,
    val battery: Int,
    val charging: Boolean,
    val batteryTempC: Float?,
    val powerSave: Boolean,
    val network: String, // wifi, cellular, other, none
    val wifiSsid: String?,
    val operator: String?,
    val signalLevel: Int?, // 0 (none) to 4 (great)
    val sim: String, // identifies the inserted SIM's carrier, not the subscriber
    val storageFreeBytes: Long,
    val storageTotalBytes: Long,
    val bootTime: Long,
    val ringerMode: String, // normal, vibrate, silent
    val doNotDisturb: Boolean,
    val locationEnabled: Boolean,
    val locked: Boolean,
    val model: String,
    val androidVersion: String,
    val securityPatch: String?,
    val appVersion: String,
) {
    companion object {
        fun collect(context: Context): DeviceStatus {
            val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val batteryManager = context.getSystemService(BatteryManager::class.java)
            val telephony = context.getSystemService(TelephonyManager::class.java)
            val audio = context.getSystemService(AudioManager::class.java)
            val notifications = context.getSystemService(NotificationManager::class.java)
            val location = context.getSystemService(LocationManager::class.java)
            val now = System.currentTimeMillis()

            val temp = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                ?.takeIf { it != Int.MIN_VALUE }
            val network = networkType(context)
            val storage = StatFs(Environment.getDataDirectory().path)

            return DeviceStatus(
                date = now,
                battery = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
                charging = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0,
                batteryTempC = temp?.let { it / 10f },
                powerSave = context.getSystemService(PowerManager::class.java).isPowerSaveMode,
                network = network,
                wifiSsid = if (network == "wifi") wifiSsid(context) else null,
                operator = telephony?.networkOperatorName?.ifBlank { null },
                signalLevel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    runCatching { telephony?.signalStrength?.level }.getOrNull()
                } else null,
                sim = simId(telephony),
                storageFreeBytes = storage.availableBytes,
                storageTotalBytes = storage.totalBytes,
                bootTime = now - SystemClock.elapsedRealtime(),
                ringerMode = when (audio.ringerMode) {
                    AudioManager.RINGER_MODE_SILENT -> "silent"
                    AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
                    else -> "normal"
                },
                doNotDisturb = notifications.currentInterruptionFilter >
                        NotificationManager.INTERRUPTION_FILTER_ALL,
                locationEnabled = LocationManagerCompat.isLocationEnabled(location),
                locked = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked,
                model = Build.MODEL,
                androidVersion = Build.VERSION.RELEASE,
                securityPatch = Build.VERSION.SECURITY_PATCH,
                appVersion = BuildConfig.VERSION_NAME,
            )
        }

        // Android doesn't let normal apps read the SIM's serial number. The carrier still reveals
        // a removed SIM or one from another carrier.
        private fun simId(telephony: TelephonyManager?): String {
            if (telephony == null) return SIM_ABSENT
            return when (telephony.simState) {
                TelephonyManager.SIM_STATE_READY ->
                    "${telephony.simOperator}:${telephony.simOperatorName}"

                TelephonyManager.SIM_STATE_ABSENT -> SIM_ABSENT
                else -> SIM_UNKNOWN // locked, or not ready yet after boot
            }
        }

        private fun networkType(context: Context): String {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "none"
            return when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                else -> "other"
            }
        }

        @Suppress("DEPRECATION")
        private fun wifiSsid(context: Context): String? {
            val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
            return wifi?.connectionInfo?.ssid?.trim('"')
                ?.takeIf { it.isNotBlank() && it != WifiManager.UNKNOWN_SSID }
        }
    }
}

const val SIM_ABSENT = "absent"
const val SIM_UNKNOWN = "unknown"
