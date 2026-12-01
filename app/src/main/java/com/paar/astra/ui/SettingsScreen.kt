package com.paar.astra.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.paar.astra.data.AccountProvider
import com.paar.astra.data.Integration
import com.paar.astra.BuildConfig
import com.paar.astra.R
import com.paar.astra.tools.AstraControlService
import com.paar.astra.tools.AstraNotificationListener

@Composable
fun SettingsScreen(vm: MainViewModel, modifier: Modifier = Modifier) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val agent by vm.agent.collectAsStateWithLifecycle()
    val inCar by vm.inCar.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var resumeTick by remember { mutableIntStateOf(0) }
    var confirmUnpair by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumeTick++ }
    // Grants are re-read every time the owner comes back from system settings.
    val grants = remember(resumeTick) { Grants.read(context) }

    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // ---- Status ----
        section(R.string.settings_status) {
            val online = agent.online
            Text(
                stringResource(if (online) R.string.settings_online else R.string.settings_offline),
                color = if (online) ResumeGreen else MaterialTheme.colorScheme.error,
                fontWeight = FontWeight.Bold,
            )
            val last = agent.lastSync?.let { DateUtils.getRelativeTimeSpanString(it).toString() } ?: stringResource(R.string.settings_never)
            Text(stringResource(R.string.settings_last_sync, last))
            if (inCar) Text(stringResource(R.string.settings_in_car))
            if (agent.endpointMissing) Text(stringResource(R.string.settings_endpoint_missing), color = MaterialTheme.colorScheme.error)
            ToggleRow(R.string.settings_service, R.string.settings_service_desc, settings.serviceEnabled, vm::setServiceEnabled)
        }

        // ---- Autonomy + emergency stop ----
        section(R.string.settings_autonomy) {
            val stopped = when (val a = vm.autonomy) {
                is Loadable.Ready -> {
                    val mode = stringResource(if (a.value.mode == "full") R.string.mode_full else R.string.mode_standard)
                    Text(stringResource(R.string.settings_mode, mode))
                    a.value.stopped
                }
                is Loadable.Failed -> { Text(a.message, color = MaterialTheme.colorScheme.error); agent.emergencyStopped }
                Loadable.Loading -> { Text(stringResource(R.string.loading)); agent.emergencyStopped }
            }
            if (stopped) {
                Text(stringResource(R.string.astra_is_stopped), color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                Button(
                    onClick = { vm.setEmergencyStop(false) },
                    enabled = !vm.stopBusy,
                    colors = ButtonDefaults.buttonColors(containerColor = ResumeGreen, contentColor = Color.White),
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                ) { Text(stringResource(R.string.resume_astra)) }
            } else {
                Button(
                    onClick = { vm.setEmergencyStop(true) },
                    enabled = !vm.stopBusy,
                    colors = ButtonDefaults.buttonColors(containerColor = EmergencyRed, contentColor = Color.White),
                    modifier = Modifier.fillMaxWidth().height(64.dp),
                ) { Text(stringResource(R.string.emergency_stop), fontWeight = FontWeight.Bold) }
                Text(stringResource(R.string.emergency_stop_desc), style = MaterialTheme.typography.bodySmall)
            }
        }

        // ---- Phone access (permissions the owner grants in system settings) ----
        section(R.string.settings_access) {
            AccessRow(
                R.string.access_notifications_listener, R.string.access_notifications_listener_desc,
                granted = grants.listener,
            ) { context.startActivitySafely(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            AccessRow(R.string.access_control, R.string.access_control_desc, granted = grants.control) {
                // Only opens the system screen: the owner turns "Astra control" on himself.
                context.startActivitySafely(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            AccessRow(R.string.access_overlay, R.string.access_overlay_desc, granted = grants.overlay) {
                context.startActivitySafely(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                AccessRow(
                    R.string.access_post_notifications, R.string.access_post_notifications_desc,
                    granted = grants.notifications,
                ) { context.openAppSettings() }
            }
            AccessRow(
                R.string.access_mic, R.string.access_mic_desc,
                granted = grants.mic,
            ) { context.openAppSettings() }
            AccessRow(R.string.access_write_settings, R.string.access_write_settings_desc, granted = grants.writeSettings) {
                context.startActivitySafely(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")))
            }
            AccessRow(R.string.access_battery, R.string.access_battery_desc, granted = grants.battery) {
                context.startActivitySafely(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

        // ---- Preferences ----
        // ---- Car head unit ----
        section(R.string.settings_car) {
            ToggleRow(R.string.toggle_car_unit, R.string.toggle_car_unit_desc, settings.carUnit, vm::setCarUnit)
            if (settings.carUnit) {
                ToggleRow(R.string.toggle_open_on_start, R.string.toggle_open_on_start_desc, settings.openOnStart, vm::setOpenOnStart)
                if (settings.openOnStart && !grants.overlay) {
                    Text(stringResource(R.string.car_overlay_needed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
            ToggleRow(R.string.toggle_conversation, R.string.toggle_conversation_desc, settings.conversationMode, vm::setConversationMode)
        }

        section(R.string.settings_toggles) {
            ToggleRow(R.string.toggle_boot, R.string.toggle_boot_desc, settings.startOnBoot, vm::setStartOnBoot)
            ToggleRow(R.string.toggle_notifications, R.string.toggle_notifications_desc, settings.readNotifications, vm::setReadNotifications)
            ToggleRow(R.string.toggle_spoken, R.string.toggle_spoken_desc, settings.spokenReplies, vm::setSpokenReplies)
        }

        // ---- Connected accounts ----
        section(R.string.settings_accounts) {
            vm.accountsNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold) }
            when (val v = vm.accounts) {
                is Loadable.Loading -> Text(stringResource(R.string.loading), style = MaterialTheme.typography.bodySmall)
                is Loadable.Failed -> Text(v.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                is Loadable.Ready -> {
                    val open: (String) -> Unit = { url ->
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }
                    v.value.providers.filter { it.kind == "oauth" }.forEachIndexed { index, p ->
                        if (index > 0) HorizontalDivider()
                        ProviderBlock(p, v.value.accounts.filter { it.provider == p.id }, vm, open)
                    }
                }
            }
        }

        // ---- Devices ----
        section(R.string.settings_devices) {
            LoadableList(vm.devices, R.string.devices_empty) { d ->
                val mine = d.id != null && d.id == settings.deviceId
                Column {
                    Text(d.name + if (mine) " " + stringResource(R.string.this_device) else "", fontWeight = FontWeight.SemiBold)
                    Text(
                        "${d.kind} · " + stringResource(if (d.online) R.string.device_online else R.string.device_offline),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (d.online) ResumeGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // ---- History: what Astra did ----
        section(R.string.settings_history) {
            LoadableList(vm.activity, R.string.history_empty) { h ->
                Column {
                    Text(h.title, fontWeight = FontWeight.SemiBold)
                    val meta = listOfNotNull(h.at, h.source, h.deviceLabel, h.status).joinToString(" · ")
                    if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodySmall)
                    h.detail?.takeIf { it.isNotBlank() }?.let { Text(it.take(300), style = MaterialTheme.typography.bodySmall) }
                }
            }
            TextButton(onClick = vm::refreshOwner) { Text(stringResource(R.string.refresh)) }
        }

        // ---- Pairing ----
        section(R.string.settings_pairing) {
            Text(stringResource(R.string.pairing_server, settings.baseUrl))
            Text(stringResource(R.string.pairing_device, settings.deviceName))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = vm::repair) { Text(stringResource(R.string.repair)) }
                OutlinedButton(onClick = { confirmUnpair = true }) { Text(stringResource(R.string.unpair), color = MaterialTheme.colorScheme.error) }
            }
        }

        item {
            Text(
                stringResource(R.string.settings_version, BuildConfig.VERSION_NAME),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 8.dp),
            )
            Spacer(Modifier.height(24.dp))
        }
    }

    if (confirmUnpair) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            text = { Text(stringResource(R.string.unpair_confirm)) },
            confirmButton = {
                TextButton(onClick = { confirmUnpair = false; vm.unpair() }) { Text(stringResource(R.string.confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirmUnpair = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

private data class Grants(
    val listener: Boolean,
    val overlay: Boolean,
    val notifications: Boolean,
    val mic: Boolean,
    val battery: Boolean,
    val control: Boolean,
    val writeSettings: Boolean,
) {
    companion object {
        fun read(context: Context): Grants {
            fun has(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
            return Grants(
                listener = AstraNotificationListener.isGranted(context),
                overlay = Settings.canDrawOverlays(context),
                notifications = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || has(Manifest.permission.POST_NOTIFICATIONS),
                mic = has(Manifest.permission.RECORD_AUDIO),
                battery = context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true,
                control = AstraControlService.isEnabled(context),
                writeSettings = Settings.System.canWrite(context),
            )
        }
    }
}

private fun LazyListScope.section(title: Int, content: @Composable () -> Unit) {
    item(key = title) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
                content()
            }
        }
    }
}

@Composable
private fun ToggleRow(title: Int, description: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(stringResource(title))
            Text(stringResource(description), style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun AccessRow(title: Int, description: Int, granted: Boolean, onGrant: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(stringResource(title))
            Text(stringResource(description), style = MaterialTheme.typography.bodySmall)
        }
        if (granted) {
            Text(stringResource(R.string.access_granted), color = ResumeGreen)
        } else {
            OutlinedButton(onClick = onGrant) { Text(stringResource(R.string.access_grant)) }
        }
    }
}

@Composable
private fun <T> LoadableList(state: Loadable<List<T>>, emptyText: Int, row: @Composable (T) -> Unit) {
    when (state) {
        Loadable.Loading -> Text(stringResource(R.string.loading))
        is Loadable.Failed -> Text(state.message, color = MaterialTheme.colorScheme.error)
        is Loadable.Ready -> if (state.value.isEmpty()) {
            Text(stringResource(emptyText))
        } else {
            state.value.forEachIndexed { i, item ->
                if (i > 0) HorizontalDivider()
                row(item)
            }
        }
    }
}

private fun Context.startActivitySafely(intent: Intent) {
    try {
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: android.content.ActivityNotFoundException) {
        openAppSettings()
    }
}

private fun Context.openAppSettings() {
    try {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: android.content.ActivityNotFoundException) {
        // No settings app: nothing else to do.
    }
}

@Composable
private fun ProviderBlock(p: AccountProvider, accounts: List<Integration>, vm: MainViewModel, open: (String) -> Unit) {
    val clipboard = LocalClipboardManager.current
    var showSetup by remember { mutableStateOf(false) }
    var clientId by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    val busy = vm.connecting != null
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(p.label, fontWeight = FontWeight.SemiBold)
        accounts.forEach { acc ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text(acc.account.orEmpty(), style = MaterialTheme.typography.bodySmall)
                    val ok = acc.status == "connected"
                    Text(
                        stringResource(if (ok) R.string.status_connected else if (acc.status == "reauth_required") R.string.status_reauth else R.string.status_error),
                        color = if (ok) ResumeGreen else MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (acc.id.isNotBlank()) TextButton(onClick = { vm.disconnectAccount(acc.id) }) { Text(stringResource(R.string.accounts_disconnect)) }
            }
        }
        if (p.appConfigured) {
            Button(onClick = { vm.connectAccount(p.id, open) }, enabled = !busy) {
                Text(
                    if (vm.connecting == p.id) stringResource(R.string.accounts_waiting)
                    else stringResource(if (accounts.isEmpty()) R.string.accounts_connect else R.string.accounts_add, p.shortName),
                )
            }
        } else if (!showSetup) {
            Text(stringResource(R.string.accounts_setup_needed), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { showSetup = true }) { Text(stringResource(R.string.accounts_setup, p.shortName)) }
        } else {
            val guide = p.setup
            guide?.steps?.forEachIndexed { i, step -> Text("${i + 1}. $step", style = MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                guide?.console?.let { page -> OutlinedButton(onClick = { open(page) }) { Text(stringResource(R.string.accounts_open_page)) } }
                guide?.redirectUri?.let { link ->
                    OutlinedButton(onClick = { clipboard.setText(AnnotatedString(link)) }) { Text(stringResource(R.string.accounts_copy_link)) }
                }
            }
            guide?.redirectUri?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            OutlinedTextField(clientId, { clientId = it }, label = { Text(stringResource(R.string.accounts_client_id)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            val needsSecret = guide?.needsSecret != false
            if (needsSecret) {
                OutlinedTextField(
                    secret, { secret = it },
                    label = { Text(stringResource(R.string.accounts_client_secret)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Button(
                onClick = { vm.saveAppAndConnect(p.id, clientId, secret, open) },
                enabled = !busy && clientId.isNotBlank() && (!needsSecret || secret.isNotBlank()),
            ) { Text(stringResource(R.string.accounts_save_connect)) }
        }
    }
}
