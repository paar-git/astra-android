package com.paar.astra.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.paar.astra.R
import com.paar.astra.voice.MicCapture

private val CarBackground = Color(0xFF0B0B12)
private val CarText = Color(0xFFF2F2F7)
private val CarDim = Color(0xFFB0B0C0)
private val CarIdle = Color(0xFF7C5CFF)
private val CarListening = Color(0xFF2EC4B6)
private val CarBusy = Color(0xFF3A3A4A)
private val CarOffline = Color(0xFFFF8A65)

/**
 * The voice-first screen used as the main screen on a car head unit: one huge button, one status
 * line, VOID's last reply in at most three lines. Nothing to read at length; everything is spoken.
 */
@Composable
fun CarScreen(vm: MainViewModel, onSettings: () -> Unit) {
    val agent by vm.agent.collectAsStateWithLifecycle()
    val update by vm.updates.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var listenWhenGranted by remember { mutableStateOf(false) }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) vm.micDenied() else if (listenWhenGranted) vm.startListening()
        listenWhenGranted = false
    }
    // Hands-free needs the microphone: ask once, up front, while parked at setup time.
    LaunchedEffect(Unit) {
        if (!MicCapture.hasPermission(context)) micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    val status = CarStatuses.of(
        listening = vm.listening,
        transcribing = vm.transcribing,
        thinking = vm.thinking,
        speaking = vm.speaking || vm.announcing,
        linkRunning = agent.running,
        online = agent.online,
    )
    val canCheckRoad = status == CarStatus.READY || status == CarStatus.OFFLINE
    val onTap = {
        if (status == CarStatus.READY || status == CarStatus.OFFLINE) {
            if (MicCapture.hasPermission(context)) {
                vm.carMicTap()
            } else {
                listenWhenGranted = true
                micPermission.launch(Manifest.permission.RECORD_AUDIO)
            }
        } else {
            vm.carMicTap()
        }
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(CarBackground)
            .safeDrawingPadding()
            .padding(24.dp),
    ) {
        val buttonSize: Dp = (minOf(maxWidth, maxHeight) * 0.5f).coerceIn(160.dp, 260.dp)
        val reply = vm.chatNotice ?: vm.lastReply ?: stringResource(R.string.car_hint)
        if (maxWidth > maxHeight) {
            // Landscape (the usual head unit): button on the start side, text beside it.
            Row(
                Modifier.fillMaxSize().padding(end = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(40.dp),
            ) {
                MicButton(status, buttonSize, onTap)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    StatusLine(status, TextAlign.Start)
                    ReplyText(reply, TextAlign.Start)
                    RoadButton(enabled = canCheckRoad, onClick = vm::checkRoad)
                }
            }
        } else {
            Column(
                Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterVertically),
            ) {
                StatusLine(status, TextAlign.Center)
                MicButton(status, buttonSize, onTap)
                ReplyText(reply, TextAlign.Center)
                RoadButton(enabled = canCheckRoad, onClick = vm::checkRoad)
            }
        }
        // A newer VOID on the VPS: one small line, never spoken while driving.
        CarUpdateLine(update, CarDim, onUpdate = vm::installUpdate, modifier = Modifier.align(Alignment.TopStart).padding(end = 56.dp))
        IconButton(onClick = onSettings, modifier = Modifier.align(Alignment.TopEnd)) {
            Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.nav_settings), tint = CarDim)
        }
    }
}

@Composable
private fun MicButton(status: CarStatus, size: Dp, onTap: () -> Unit) {
    val idle = status == CarStatus.READY || status == CarStatus.OFFLINE
    val color = when (status) {
        CarStatus.LISTENING -> CarListening
        CarStatus.THINKING, CarStatus.SPEAKING -> CarBusy
        else -> CarIdle
    }
    // The only animation: a gentle pulse while VOID is listening.
    val pulse = if (status == CarStatus.LISTENING) {
        val t = rememberInfiniteTransition(label = "listen")
        val s by t.animateFloat(1f, 1.08f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "pulse")
        s
    } else {
        1f
    }
    val label = stringResource(if (idle) R.string.car_talk else R.string.chat_stop)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .scale(pulse)
            .clip(CircleShape)
            .background(color)
            .clickable(onClickLabel = label, role = Role.Button, onClick = onTap),
    ) {
        Icon(
            if (idle) Icons.Filled.Mic else Icons.Filled.Stop,
            contentDescription = label,
            tint = Color.White,
            modifier = Modifier.size(size * 0.45f),
        )
    }
}

/** One tap, one spoken answer about the road ahead. Big enough to hit without looking for it. */
@Composable
private fun RoadButton(enabled: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(containerColor = CarBusy, contentColor = CarText),
        modifier = Modifier.heightIn(min = 76.dp).widthIn(min = 200.dp),
    ) {
        Text(stringResource(R.string.road_check), fontSize = 26.sp)
    }
}

@Composable
private fun StatusLine(status: CarStatus, align: TextAlign) {
    val text = stringResource(
        when (status) {
            CarStatus.READY -> R.string.car_status_ready
            CarStatus.LISTENING -> R.string.car_status_listening
            CarStatus.THINKING -> R.string.car_status_thinking
            CarStatus.SPEAKING -> R.string.car_status_speaking
            CarStatus.OFFLINE -> R.string.car_status_offline
        },
    )
    Text(
        text,
        color = if (status == CarStatus.OFFLINE) CarOffline else CarText,
        fontSize = 40.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = align,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ReplyText(text: String, align: TextAlign) {
    Text(
        text,
        color = CarDim,
        // Direction follows the text itself, so a Hebrew reply is RTL even with an English UI.
        style = TextStyle(fontSize = 30.sp, lineHeight = 38.sp, textDirection = TextDirection.Content),
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        textAlign = align,
        modifier = Modifier.fillMaxWidth(),
    )
}
