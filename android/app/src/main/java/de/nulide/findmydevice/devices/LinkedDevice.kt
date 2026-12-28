package de.nulide.findmydevice.devices

import android.content.Context
import androidx.annotation.Keep
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import de.nulide.findmydevice.data.EncryptedSettingsRepository
import de.nulide.findmydevice.utils.SingletonHolder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

@Keep
data class Place(
    val name: String,
    val lat: Double,
    val lon: Double,
    val radiusMeters: Int,
)

/**
 * Another phone that this phone can find and control.
 *
 * Holds the other phone's keys, so this must only be stored in the EncryptedSettingsRepository.
 */
@Keep
data class LinkedDevice(
    val username: String,
    val masterKey64: String,
    val passwordKey64: String,
    val accessToken: String,
    val places: List<Place> = emptyList(),
    val alertState: AlertState = AlertState(),
)

class LinkedDeviceRepository private constructor(context: Context) {
    companion object :
        SingletonHolder<LinkedDeviceRepository, Context>({ LinkedDeviceRepository(it.applicationContext) }) {
        private const val KEY = "KEY_LINKED_DEVICES"
    }

    private val storage = EncryptedSettingsRepository.getInstance(context)
    private val gson = Gson()
    private val _devices = MutableStateFlow(load())
    val devices = _devices.asStateFlow()

    private fun load(): List<LinkedDevice> {
        val json = storage.getString(KEY)
        if (json.isBlank()) return emptyList()
        return gson.fromJson(json, object : TypeToken<List<LinkedDevice>>() {}.type)
    }

    fun get(username: String) = _devices.value.find { it.username == username }

    @Synchronized
    fun put(device: LinkedDevice) =
        save(_devices.value.filter { it.username != device.username } + device)

    /** Does nothing if the device has been unlinked in the meantime. */
    @Synchronized
    fun update(username: String, change: (LinkedDevice) -> LinkedDevice) =
        save(_devices.value.map { if (it.username == username) change(it) else it })

    @Synchronized
    fun remove(username: String) = save(_devices.value.filter { it.username != username })

    private fun save(new: List<LinkedDevice>) {
        storage.putString(KEY, if (new.isEmpty()) null else gson.toJson(new))
        _devices.value = new
    }
}
