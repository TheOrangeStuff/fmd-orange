package de.nulide.findmydevice.ui.devices

import android.content.ActivityNotFoundException
import android.content.Intent
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import de.nulide.findmydevice.R
import de.nulide.findmydevice.data.FmdLocation
import de.nulide.findmydevice.devices.DeviceStatus
import de.nulide.findmydevice.devices.LinkedDevice
import de.nulide.findmydevice.devices.Place

private enum class DeviceDialog { LOCK, WIPE, PLACE, UNLINK }

@Composable
fun DevicesScreen(viewModel: DevicesViewModel, onSetUpServer: () -> Unit) {
    val devices by viewModel.devices.collectAsState()
    val states by viewModel.states.collectAsState()
    var showLink by remember { mutableStateOf(false) }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (!viewModel.hasServerAccount()) {
                Text(stringResource(R.string.devices_no_account))
                Button(onSetUpServer) { Text(stringResource(R.string.devices_set_up_server)) }
                return@Column
            }
            if (devices.isEmpty()) Text(stringResource(R.string.devices_empty))
            devices.forEach { device ->
                DeviceCard(device, states[device.username] ?: DeviceUiState(), viewModel)
            }
            FilledTonalButton({ showLink = true }) { Text(stringResource(R.string.devices_link)) }
        }
    }

    if (showLink) {
        val linking by viewModel.linking.collectAsState()
        val error by viewModel.linkError.collectAsState()
        LinkDialog(
            linking, error,
            onDismiss = { showLink = false; viewModel.clearLinkError() },
            onLink = { name, password -> viewModel.link(name, password) { showLink = false } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceCard(device: LinkedDevice, state: DeviceUiState, viewModel: DevicesViewModel) {
    val name = device.username
    val context = LocalContext.current
    var dialog by remember { mutableStateOf<DeviceDialog?>(null) }
    // Counted from the newest one, so that new locations show up unless looking at an old one
    var stepsBack by remember(state.historyHours) { mutableIntStateOf(0) }
    val selected = state.locations.getOrNull(state.locations.lastIndex - stepsBack)
        ?: state.locations.lastOrNull()

    Card(Modifier.fillMaxWidth()) {
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                state.online?.let {
                    Text(
                        stringResource(if (it) R.string.devices_online else R.string.devices_offline),
                        color = if (it) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                }
            }
            state.status?.let { StatusText(it) }

            if (selected == null) {
                if (!state.loading) Text(stringResource(R.string.devices_no_location))
            } else {
                DeviceMap(state.locations, selected, Modifier.fillMaxWidth().height(320.dp))
                LocationText(selected)
                if (state.locations.size > 1) {
                    Slider(
                        value = (state.locations.lastIndex - stepsBack).coerceAtLeast(0).toFloat(),
                        onValueChange = { stepsBack = state.locations.lastIndex - it.toInt() },
                        valueRange = 0f..state.locations.lastIndex.toFloat(),
                    )
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, hours) in listOf(
                    R.string.history_day to 24,
                    R.string.history_week to 7 * 24,
                    R.string.history_month to 30 * 24,
                    R.string.history_year to 365 * 24,
                )) {
                    FilterChip(
                        selected = state.historyHours == hours,
                        onClick = { viewModel.setHistory(name, hours) },
                        label = { Text(stringResource(label)) },
                    )
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ viewModel.send(name, "locate") }) { Text(stringResource(R.string.action_locate)) }
                Button({ viewModel.send(name, "ring") }) { Text(stringResource(R.string.action_ring)) }
                FilledTonalButton({ viewModel.send(name, "ring long") }) {
                    Text(stringResource(R.string.action_ring_long))
                }
                FilledTonalButton({
                    viewModel.send(name, "locate live ${DevicesViewModel.LIVE_MINUTES}")
                }) { Text(stringResource(R.string.action_live)) }
                FilledTonalButton({ viewModel.send(name, "locate stop") }) {
                    Text(stringResource(R.string.action_live_stop))
                }
                FilledTonalButton({ viewModel.send(name, "flash") }) {
                    Text(stringResource(R.string.action_flash))
                }
                FilledTonalButton({ dialog = DeviceDialog.LOCK }) {
                    Text(stringResource(R.string.action_lock))
                }
                if (selected != null) {
                    FilledTonalButton({
                        val uri = "geo:${selected.lat},${selected.lon}?q=${selected.lat},${selected.lon}".toUri()
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                        } catch (_: ActivityNotFoundException) {
                            // no maps app installed
                        }
                    }) { Text(stringResource(R.string.action_open_maps)) }
                    FilledTonalButton({ dialog = DeviceDialog.PLACE }) {
                        Text(stringResource(R.string.action_add_place))
                    }
                }
            }
            state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

            if (device.places.isNotEmpty()) {
                Text(stringResource(R.string.places_title), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    device.places.forEach { place ->
                        AssistChip(
                            onClick = { viewModel.removePlace(name, place) },
                            label = { Text("${place.name} (${place.radiusMeters} m)  ✕") },
                        )
                    }
                }
            }
            Row {
                TextButton({ dialog = DeviceDialog.UNLINK }) { Text(stringResource(R.string.action_unlink)) }
                Spacer(Modifier.weight(1f))
                TextButton(
                    { dialog = DeviceDialog.WIPE },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.action_wipe)) }
            }
        }
    }

    val close = { dialog = null }
    when (dialog) {
        DeviceDialog.LOCK -> InputDialog(
            title = stringResource(R.string.action_lock),
            text = stringResource(R.string.lock_text),
            label = stringResource(R.string.lock_message),
            allowEmpty = true,
            onDismiss = close,
        ) { viewModel.send(name, "lock $it".trim()) }

        DeviceDialog.WIPE -> InputDialog(
            title = stringResource(R.string.wipe_title, name),
            text = stringResource(R.string.wipe_text),
            label = stringResource(R.string.wipe_password),
            isPassword = true,
            destructive = true,
            confirm = stringResource(R.string.action_wipe),
            onDismiss = close,
        ) { viewModel.send(name, "delete $it") }

        DeviceDialog.PLACE -> selected?.let { loc -> PlaceDialog(loc, close) { viewModel.addPlace(name, it) } }

        DeviceDialog.UNLINK -> AlertDialog(
            onDismissRequest = close,
            title = { Text(stringResource(R.string.unlink_title, name)) },
            text = { Text(stringResource(R.string.unlink_text)) },
            confirmButton = {
                TextButton({ close(); viewModel.unlink(name) }) { Text(stringResource(R.string.action_unlink)) }
            },
            dismissButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } },
        )

        null -> {}
    }
}

private fun relativeTime(millis: Long) =
    DateUtils.getRelativeTimeSpanString(millis, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

@Composable
private fun StatusText(s: DeviceStatus) {
    val context = LocalContext.current
    val network = when (s.network) {
        "wifi" -> listOfNotNull(stringResource(R.string.network_wifi), s.wifiSsid)
        "cellular" -> listOfNotNull(
            stringResource(R.string.network_cellular), s.operator, s.signalLevel?.let { "$it/4" })

        "none" -> listOf(stringResource(R.string.network_none))
        else -> listOf(stringResource(R.string.network_other))
    }.joinToString(" ")
    val battery = stringResource(
        if (s.charging) R.string.status_battery_charging else R.string.status_battery, s.battery
    ) + (s.batteryTempC?.let { ", %.0f °C".format(it) } ?: "")

    Column {
        Text("$battery · $network")
        Text(
            stringResource(
                R.string.status_storage,
                Formatter.formatShortFileSize(context, s.storageFreeBytes),
                Formatter.formatShortFileSize(context, s.storageTotalBytes),
            ) + " · " + stringResource(R.string.status_boot, relativeTime(s.bootTime)),
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            stringResource(R.string.status_device, s.model, s.androidVersion) + " · " +
                    stringResource(R.string.status_ringer, s.ringerMode),
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            stringResource(R.string.status_reported, relativeTime(s.date)),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun LocationText(loc: FmdLocation) {
    val time = DateUtils.formatDateTime(
        LocalContext.current, loc.timeMillis, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME
    )
    val details = listOfNotNull(
        loc.accuracy?.let { "±%.0f m".format(it) },
        loc.speed?.takeIf { it >= 0.5f }?.let { "%.0f km/h".format(it * 3.6) },
        loc.altitude?.let { "↑ %.0f m".format(it) },
        "${loc.batteryLevel}%",
        loc.provider,
    ).joinToString(" · ")
    Column {
        Text("$time (${relativeTime(loc.timeMillis)})")
        Text(details, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun LinkDialog(
    linking: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onLink: (String, String) -> Unit,
) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!linking) onDismiss() },
        title = { Text(stringResource(R.string.devices_link)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.link_text))
                OutlinedTextField(
                    username, { username = it.trim() },
                    label = { Text(stringResource(R.string.link_username)) }, singleLine = true,
                )
                PasswordField(password, stringResource(R.string.link_password)) { password = it }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (linking) CircularProgressIndicator()
            else TextButton(
                { onLink(username, password) },
                enabled = username.isNotEmpty() && password.isNotEmpty(),
            ) { Text(stringResource(R.string.action_link)) }
        },
        dismissButton = {
            TextButton(onDismiss, enabled = !linking) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun PasswordField(value: String, label: String, onChange: (String) -> Unit) =
    OutlinedTextField(
        value, onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
    )

@Composable
private fun InputDialog(
    title: String,
    text: String,
    label: String,
    allowEmpty: Boolean = false,
    isPassword: Boolean = false,
    destructive: Boolean = false,
    confirm: String = stringResource(R.string.Ok),
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text)
                OutlinedTextField(
                    value, { value = it },
                    label = { Text(label) },
                    singleLine = isPassword,
                    visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = if (isPassword) KeyboardOptions(keyboardType = KeyboardType.Password) else KeyboardOptions.Default,
                )
            }
        },
        confirmButton = {
            TextButton(
                { onDismiss(); onConfirm(value) },
                enabled = allowEmpty || value.isNotBlank(),
                colors = if (destructive) ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                else ButtonDefaults.textButtonColors(),
            ) { Text(confirm) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun PlaceDialog(location: FmdLocation, onDismiss: () -> Unit, onAdd: (Place) -> Unit) {
    var name by remember { mutableStateOf("") }
    var radius by remember { mutableStateOf("150") }
    val meters = radius.toIntOrNull()?.takeIf { it in 50..50_000 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.action_add_place)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.place_text))
                OutlinedTextField(
                    name, { name = it },
                    label = { Text(stringResource(R.string.place_name)) }, singleLine = true,
                )
                OutlinedTextField(
                    radius, { radius = it },
                    label = { Text(stringResource(R.string.place_radius)) },
                    singleLine = true,
                    isError = meters == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        },
        confirmButton = {
            TextButton(
                { onDismiss(); onAdd(Place(name.trim(), location.lat, location.lon, meters!!)) },
                enabled = name.isNotBlank() && meters != null,
            ) { Text(stringResource(R.string.Ok)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
