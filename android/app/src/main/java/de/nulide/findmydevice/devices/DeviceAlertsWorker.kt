package de.nulide.findmydevice.devices

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import de.nulide.findmydevice.R
import de.nulide.findmydevice.utils.Notifications
import de.nulide.findmydevice.utils.log
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * Regularly looks at the linked phones' latest records and notifies about anything unusual.
 * The server cannot do this, because it cannot read the encrypted records.
 */
class DeviceAlertsWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    companion object {
        private val TAG = DeviceAlertsWorker::class.simpleName
        private const val WORK_NAME = "device_alerts"

        fun schedule(context: Context) {
            val workManager = WorkManager.getInstance(context)
            if (LinkedDeviceRepository.getInstance(context).devices.value.isEmpty()) {
                workManager.cancelUniqueWork(WORK_NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<DeviceAlertsWorker>(15, TimeUnit.MINUTES)
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                )
                .build()
            workManager.enqueueUniquePeriodicWork(
                WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request
            )
        }
    }

    override suspend fun doWork(): Result {
        val repo = LinkedDeviceRepository.getInstance(applicationContext)
        for (device in repo.devices.value) {
            try {
                val client = LinkedDeviceClient(applicationContext, device.username)
                val (state, alerts) = evaluateAlerts(
                    device.alertState,
                    client.getLatestStatus(),
                    client.getLocations(limit = 1).lastOrNull(),
                    device.places,
                    System.currentTimeMillis(),
                )
                repo.update(device.username) { it.copy(alertState = state) }
                alerts.forEach { notify(device.username, it) }
            } catch (e: Exception) {
                applicationContext.log().w(TAG, "Cannot check ${device.username}: ${e.message}")
            }
        }
        return Result.success()
    }

    private fun notify(name: String, alert: DeviceAlert) {
        val c = applicationContext
        val text = when (alert) {
            is DeviceAlert.LowBattery -> c.getString(R.string.alert_low_battery, alert.percent)
            is DeviceAlert.Silent -> c.getString(
                R.string.alert_silent,
                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                    .format(Date(alert.since))
            )

            DeviceAlert.SimChanged -> c.getString(R.string.alert_sim_changed)
            is DeviceAlert.Arrived -> c.getString(R.string.alert_arrived, alert.place)
            is DeviceAlert.Left -> c.getString(R.string.alert_left, alert.place)
        }
        Notifications.notify(
            c, name, text, Notifications.CHANNEL_DEVICE_ALERTS,
            notificationId = "$name/${alert::class.simpleName}".hashCode(),
        )
    }
}
