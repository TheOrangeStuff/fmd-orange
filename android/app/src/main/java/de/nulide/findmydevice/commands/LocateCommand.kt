package de.nulide.findmydevice.commands

import android.content.Context
import android.annotation.SuppressLint
import android.location.LocationManager
import android.location.LocationManager.GPS_PROVIDER
import android.os.Looper
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.location.LocationListenerCompat
import de.nulide.findmydevice.R
import de.nulide.findmydevice.data.FmdLocation
import de.nulide.findmydevice.locationproviders.AddJobResult
import de.nulide.findmydevice.locationproviders.CellLocationProvider
import de.nulide.findmydevice.locationproviders.FUSED_PROVIDER
import de.nulide.findmydevice.locationproviders.GpsLocationProvider
import de.nulide.findmydevice.locationproviders.LocationAutoOnOffHandler
import de.nulide.findmydevice.locationproviders.LocationProvider
import de.nulide.findmydevice.permissions.LocationPermission
import de.nulide.findmydevice.permissions.WriteSecureSettingsPermission
import de.nulide.findmydevice.transports.Transport
import de.nulide.findmydevice.utils.log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull


class LocateCommand(context: Context) : Command(context) {

    companion object {
        private val TAG = LocateCommand::class.simpleName

        private const val LIVE_DEFAULT_MINUTES = 10
        private const val LIVE_MAX_MINUTES = 60
        private const val LIVE_INTERVAL_MILLIS = 10_000L

        // Changing this ends any live tracking that is in progress
        private val liveSession = MutableStateFlow(0)
    }

    override val keyword = "locate"

    // Do not document the accuracy parameter. *It is for debugging.*
    // Users should rely on the normal auto-convergence of the "gps" option.
    // In any real scenario where you don't know where your device is
    // (At walking speed under clear sky? Moving at 120 km/h in a train?)
    // you don't know a-priori what accuracy is possible.
    override val usage = "locate [last | all | cell | fused | gps | live [minutes] | stop]"

    override val permission = FmdPermission.LOCATE

    @get:DrawableRes
    override val icon = R.drawable.ic_location

    @get:StringRes
    override val shortDescription = R.string.cmd_locate_description_short

    @get:StringRes
    override val longDescription = R.string.cmd_locate_description_long

    override val requiredPermissions = listOf(LocationPermission())

    override val optionalPermissions = listOf(WriteSecureSettingsPermission())

    // Fields for execution
    private var providers = mutableListOf<LocationProvider>()
    private val locOnOffHandler = LocationAutoOnOffHandler.getInstance(context)
    private var addJobResult: AddJobResult? = null
    private var deferred: CompletableDeferred<Unit>? = null

    override suspend fun <T> executeInternal(
        args: List<String>,
        transport: Transport<T>,
    ) {
        // fmd locate last
        if (args.contains("last")) {
            withContext(Dispatchers.IO) {
                val provider = GpsLocationProvider(context, transport, FUSED_PROVIDER, null)
                provider.getLastKnownLocation()
            }
            // Even if last location is not available, return here.
            // Because requesting "last" explicitly asks not to refresh the location.
            return
        }

        if (args.contains("stop")) {
            liveSession.update { it + 1 }
            return
        }

        var accuracy: Int? = null
        try {
            accuracy = args.firstOrNull { it.startsWith("acc=") }?.substring(4)?.toInt()
        } catch (e: NumberFormatException) {
            context.log().w(TAG, "Invalid accuracy, using null")
        }

        addJobResult = locOnOffHandler.addJob()

        if (!addJobResult!!.isLocationOn) {
            context.log().w(
                TAG,
                "Cannot locate: Location is off and missing permission WRITE_SECURE_SETTINGS"
            )
            transport.send(context, context.getString(R.string.cmd_locate_response_location_off))
            return
        }

        if (args.contains("live")) {
            val minutes = args.firstNotNullOfOrNull { it.toIntOrNull() } ?: LIVE_DEFAULT_MINUTES
            trackLive(minutes.coerceIn(1, LIVE_MAX_MINUTES), transport)
            return
        }

        deferred = CompletableDeferred<Unit>()

        // build the location providers
        providers.clear()
        var chosen = false

        if (args.contains("cell")) {
            providers.add(CellLocationProvider(context, transport))
            chosen = true
        }
        if (args.contains("fused")) {
            providers.add(GpsLocationProvider(context, transport, FUSED_PROVIDER, accuracy))
            chosen = true
        }
        if (args.contains("gps")) {
            providers.add(GpsLocationProvider(context, transport, GPS_PROVIDER, accuracy))
            chosen = true
        }

        if (args.contains("all") || !chosen) {
            providers.add(GpsLocationProvider(context, transport, FUSED_PROVIDER, accuracy))
            providers.add(CellLocationProvider(context, transport))
        }

        // run the providers and get the locations
        withContext(Dispatchers.IO) {
            providers
                // launch all providers in parallel
                .map { prov -> prov.getAndSendLocation() }
                // await all providers
                .forEach { deferredProvider -> deferredProvider.await() }
        }
        deferred?.complete(Unit)
    }

    @SuppressLint("MissingPermission") // LocationPermission is in requiredPermissions
    private suspend fun <T> trackLive(minutes: Int, transport: Transport<T>) {
        val locationManager = context.getSystemService(LocationManager::class.java)
        val provider = listOf(FUSED_PROVIDER, GPS_PROVIDER)
            .firstOrNull { it in locationManager.allProviders && locationManager.isProviderEnabled(it) }
            ?: return

        context.log().i(TAG, "Live tracking with $provider for $minutes minutes")
        val listener = LocationListenerCompat { location ->
            val loc = FmdLocation.fromAndroidLocation(context, location)
            settings.storeLastKnownLocation(loc)
            transport.sendNewLocation(context, loc)
        }
        val session = liveSession.updateAndGet { it + 1 }
        try {
            locationManager.requestLocationUpdates(
                provider, LIVE_INTERVAL_MILLIS, 0f, listener, Looper.getMainLooper()
            )
            withTimeoutOrNull(minutes * 60_000L) { liveSession.first { it != session } }
        } finally {
            locationManager.removeUpdates(listener)
        }
    }

    override fun onExecuteStopped() {
        super.onExecuteStopped()

        providers.forEach { it.onStopped() }
        addJobResult?.let {
            locOnOffHandler.removeJob(it.jobId)
        }
        deferred?.complete(Unit)
    }
}
