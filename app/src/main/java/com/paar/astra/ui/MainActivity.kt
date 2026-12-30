package com.paar.astra.ui

import android.Manifest
import android.app.SearchManager
import android.content.Intent
import android.provider.MediaStore
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.paar.astra.R
import com.paar.astra.road.OneShotLocation

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // A themed surface behind every screen: without it, text on screens that don't draw their
        // own background (setup) used the default black on the dark window.
        setContent { AstraTheme { androidx.compose.material3.Surface(Modifier.fillMaxSize()) { AstraRoot(vm) } } }
        if (savedInstanceState == null) handleSearch(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleSearch(intent)
    }

    /** "Play <something> on VOID" from the phone's assistant: ask VOID in the chat. */
    private fun handleSearch(intent: Intent?) {
        if (intent?.action != MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) return
        val query = intent.getStringExtra(SearchManager.QUERY)?.trim().orEmpty()
        if (query.isNotEmpty() && vm.settings.value.paired && !vm.settings.value.needsRepair) vm.send(query)
    }

    override fun onStart() {
        super.onStart()
        vm.onAppVisible()
    }
}

@Composable
private fun AstraRoot(vm: MainViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val paired = settings.paired && !settings.needsRepair

    if (!paired) {
        SetupScreen(vm, revoked = settings.needsRepair)
        return
    }

    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // Location is asked for only after he asked for a road check that needs it.
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        vm.roadPermissionResult(granted = result.values.any { it })
    }
    LaunchedEffect(vm.roadPermissionFor) {
        if (vm.roadPermissionFor != null) locationPermission.launch(OneShotLocation.PERMISSIONS)
    }

    // Car head unit: the voice-first screen is the main screen; settings open on top of it.
    if (settings.carUnit) {
        var showSettings by rememberSaveable { mutableStateOf(false) }
        if (!showSettings) {
            CarScreen(vm, onSettings = { showSettings = true; vm.refreshOwner() })
        } else {
            BackHandler { showSettings = false }
            androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                Column(Modifier.safeDrawingPadding()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { showSettings = false }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.car_back))
                        }
                        Text(stringResource(R.string.nav_settings), style = MaterialTheme.typography.titleLarge)
                    }
                    SettingsScreen(vm, Modifier.weight(1f))
                }
            }
        }
        return
    }

    var tab by rememberSaveable { mutableIntStateOf(0) }
    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null) },
                    label = { Text(stringResource(R.string.nav_chat)) },
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1; vm.refreshOwner() },
                    icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                    label = { Text(stringResource(R.string.nav_settings)) },
                )
            }
        },
    ) { padding ->
        val update by vm.updates.collectAsStateWithLifecycle()
        Column(Modifier.padding(padding)) {
            UpdateBanner(update, onUpdate = vm::installUpdate)
            val modifier = Modifier.weight(1f)
            if (tab == 0) ChatScreen(vm, modifier) else SettingsScreen(vm, modifier)
        }
    }
}
