package com.paar.astra.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.paar.astra.R

@Composable
fun SetupScreen(vm: MainViewModel, revoked: Boolean) {
    val s = vm.setup
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(stringResource(R.string.setup_title), style = MaterialTheme.typography.headlineMedium)
        if (revoked) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Text(stringResource(R.string.setup_repair_banner), modifier = Modifier.padding(16.dp))
            }
        }
        if (s.pairingId == null) {
            Text(stringResource(R.string.setup_intro))
            OutlinedTextField(
                value = s.baseUrl,
                onValueChange = { vm.updateSetup(baseUrl = it) },
                label = { Text(stringResource(R.string.setup_server)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = s.deviceName,
                onValueChange = { vm.updateSetup(deviceName = it) },
                label = { Text(stringResource(R.string.setup_device_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = vm::sendCode, enabled = !s.busy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.setup_send_code))
            }
        } else {
            Text(stringResource(R.string.setup_code_sent))
            OutlinedTextField(
                value = s.code,
                onValueChange = { vm.updateSetup(code = it) },
                label = { Text(stringResource(R.string.setup_code)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = vm::backToServerStep, enabled = !s.busy) { Text(stringResource(R.string.setup_back)) }
                Button(onClick = { vm.finishPairing {} }, enabled = !s.busy && s.code.length == 6) {
                    Text(stringResource(R.string.setup_pair))
                }
            }
        }
        if (s.busy) CircularProgressIndicator()
        s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}
