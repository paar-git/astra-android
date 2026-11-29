package com.paar.astra.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.paar.astra.R
import com.paar.astra.update.UpdatePhase
import com.paar.astra.update.UpdateState

/** What the update line says right now, or null when there is no update. */
@Composable
private fun updateText(state: UpdateState): String? {
    val version = state.available?.version ?: return null
    return when (val p = state.phase) {
        UpdatePhase.Idle -> stringResource(R.string.update_button, version)
        is UpdatePhase.Downloading ->
            if (p.percent == null) stringResource(R.string.update_downloading_start) else stringResource(R.string.update_downloading, p.percent)
        UpdatePhase.NeedsPermission -> stringResource(R.string.update_allow_installs)
        UpdatePhase.Installing -> stringResource(R.string.update_installing)
        is UpdatePhase.Failed -> stringResource(
            when (p.reason) {
                UpdatePhase.Reason.DOWNLOAD -> R.string.update_failed_download
                UpdatePhase.Reason.MISMATCH -> R.string.update_failed_mismatch
                UpdatePhase.Reason.INSTALLER -> R.string.update_failed_installer
            },
        )
    }
}

/** Unobtrusive banner on the phone's main screen: "Update to 0.1.x". Never installs by itself. */
@Composable
fun UpdateBanner(state: UpdateState, onUpdate: () -> Unit) {
    val release = state.available ?: return
    val status = updateText(state) ?: return
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.update_available_title, release.version), style = MaterialTheme.typography.bodyMedium)
                if (state.phase != UpdatePhase.Idle) Text(status, style = MaterialTheme.typography.bodySmall)
            }
            if (state.phase !is UpdatePhase.Downloading) {
                FilledTonalButton(onClick = onUpdate) { Text(stringResource(R.string.update_button, release.version)) }
            }
        }
    }
}

/** The car screen's version: one small line, tap to update. Not spoken. */
@Composable
fun CarUpdateLine(state: UpdateState, color: Color, onUpdate: () -> Unit, modifier: Modifier = Modifier) {
    val text = updateText(state) ?: return
    TextButton(onClick = onUpdate, enabled = state.phase !is UpdatePhase.Downloading, modifier = modifier) {
        Text(text, color = color, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
