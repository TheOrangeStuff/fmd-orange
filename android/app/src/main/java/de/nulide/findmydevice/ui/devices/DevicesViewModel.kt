package de.nulide.findmydevice.ui.devices

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.nulide.findmydevice.R
import de.nulide.findmydevice.data.FmdLocation
import de.nulide.findmydevice.data.Settings
import de.nulide.findmydevice.data.SettingsRepository
import de.nulide.findmydevice.devices.DeviceAlertsWorker
import de.nulide.findmydevice.devices.DeviceStatus
import de.nulide.findmydevice.devices.LinkedDeviceClient
import de.nulide.findmydevice.devices.LinkedDeviceRepository
import de.nulide.findmydevice.devices.Place
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DeviceUiState(
    val loading: Boolean = false,
    val online: Boolean? = null,
    val status: DeviceStatus? = null,
    val locations: List<FmdLocation> = emptyList(),
    val historyHours: Int = 24,
    val message: String? = null,
)

class DevicesViewModel(app: Application) : AndroidViewModel(app) {

    private val context get() = getApplication<Application>()
    private val settings = SettingsRepository.getInstance(app)
    private val repo = LinkedDeviceRepository.getInstance(app)

    val devices = repo.devices

    private val _states = MutableStateFlow<Map<String, DeviceUiState>>(emptyMap())
    val states = _states.asStateFlow()

    private val _linking = MutableStateFlow(false)
    val linking = _linking.asStateFlow()

    private val _linkError = MutableStateFlow<String?>(null)
    val linkError = _linkError.asStateFlow()

    private val polls = mutableMapOf<String, Job>()

    fun hasServerAccount() = settings.serverAccountExists()

    private fun change(name: String, f: (DeviceUiState) -> DeviceUiState) =
        _states.update { it + (name to f(it[name] ?: DeviceUiState())) }

    fun clearLinkError() {
        _linkError.value = null
    }

    fun link(username: String, password: String, onSuccess: () -> Unit) {
        if (username == settings.get(Settings.SET_FMDSERVER_ID)) {
            _linkError.value = context.getString(R.string.devices_link_own_account)
            return
        }
        viewModelScope.launch {
            _linking.value = true
            _linkError.value = null
            try {
                LinkedDeviceClient.link(context, username, password)
                DeviceAlertsWorker.schedule(context)
                onSuccess()
                refresh(username)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _linkError.value = e.message ?: e.toString()
            } finally {
                _linking.value = false
            }
        }
    }

    fun unlink(username: String) {
        polls.remove(username)?.cancel()
        repo.remove(username)
        _states.update { it - username }
        DeviceAlertsWorker.schedule(context)
    }

    fun refreshAll() = devices.value.forEach { refresh(it.username) }

    fun refresh(name: String) {
        viewModelScope.launch { load(name) }
    }

    fun setHistory(name: String, hours: Int) {
        change(name) { it.copy(historyHours = hours) }
        refresh(name)
    }

    private suspend fun load(name: String) {
        change(name) { it.copy(loading = true) }
        try {
            val client = LinkedDeviceClient(context, name)
            val hours = _states.value[name]?.historyHours ?: 24
            val since = System.currentTimeMillis() - hours * 3_600_000L
            // If there is nothing in the chosen period, still show where the phone was last
            val locations = client.getLocations(since).ifEmpty { client.getLocations(limit = 1) }
            val status = client.getLatestStatus()
            val online = client.isOnline()
            change(name) {
                it.copy(online = online, status = status, locations = locations, message = null)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            change(name) { it.copy(message = e.message ?: e.toString()) }
        } finally {
            change(name) { it.copy(loading = false) }
        }
    }

    fun send(name: String, command: String) {
        polls.remove(name)?.cancel()
        polls[name] = viewModelScope.launch {
            try {
                LinkedDeviceClient(context, name).sendCommand(command)
                change(name) { it.copy(message = context.getString(R.string.devices_command_sent)) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                change(name) { it.copy(message = e.message ?: e.toString()) }
                return@launch
            }
            if (command.startsWith("locate") && command != "locate stop") {
                val live = command.startsWith("locate live")
                val end = System.currentTimeMillis() + (if (live) LIVE_MINUTES else 2) * 60_000L
                while (System.currentTimeMillis() < end) {
                    delay(if (live) 10_000L else 5_000L)
                    load(name)
                }
            }
        }
    }

    fun addPlace(name: String, place: Place) {
        repo.update(name) { d ->
            // Forget the old state, in case a place with the same name existed elsewhere
            val alerts = d.alertState.copy(insidePlaces = d.alertState.insidePlaces - place.name)
            d.copy(places = d.places.filter { it.name != place.name } + place, alertState = alerts)
        }
    }

    fun removePlace(name: String, place: Place) =
        repo.update(name) { d -> d.copy(places = d.places - place) }

    companion object {
        const val LIVE_MINUTES = 10
    }
}
