package de.nulide.findmydevice.devices

import android.content.Context
import android.os.SystemClock
import de.nulide.findmydevice.net.FmdServerApiV2Repository
import de.nulide.findmydevice.net.FmdServerRepository
import de.nulide.findmydevice.utils.log

object StatusUploader {
    private val TAG = StatusUploader::class.simpleName
    private const val MIN_INTERVAL_MILLIS = 60_000L

    private var lastUpload = -MIN_INTERVAL_MILLIS

    /** Uploads the phone's current status, unless that has just been done. */
    @JvmStatic
    @Synchronized
    fun upload(context: Context) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastUpload < MIN_INTERVAL_MILLIS) return

        // Accounts with the old encryption don't support this
        val api = FmdServerRepository(context).getApiService() as? FmdServerApiV2Repository ?: return
        lastUpload = now
        try {
            api.sendStatus(DeviceStatus.collect(context))
        } catch (e: Exception) {
            // Must never get in the way of uploading the location
            context.log().e(TAG, "Cannot upload status: ${e.stackTraceToString()}")
        }
    }
}
