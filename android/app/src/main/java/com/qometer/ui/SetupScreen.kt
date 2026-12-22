package com.qometer.ui

import android.Manifest
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.ui.platform.LocalContext
import com.qometer.ble.WifiScanOutcome
import com.qometer.ble.WifiScannerHelper
import com.qometer.ble.WifiSsidCandidate
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qometer.R
import com.qometer.ble.DiscoveredPlug
import com.qometer.ble.LiveTelemetryReading
import com.qometer.ble.PlugCrypto
import com.qometer.ble.TransportConnectionState
import com.qometer.data.SecurePlugState
import com.qometer.domain.TariffPresetId
import com.qometer.ui.components.ContextualHelpSheet
import com.qometer.ui.components.HelpTopic
import com.qometer.ui.components.InfoIconButton
import com.qometer.ui.components.ObsidianCard
import com.qometer.ui.components.SectionCaption
import com.qometer.ui.components.obsidianFieldColors
import com.qometer.ui.theme.ObsidianStyles
import com.qometer.ui.theme.QOTheme
import com.qometer.ui.theme.ThemeMode
import java.util.Locale

@Suppress("DEPRECATION")
private class DotMaskVisualTransformation : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        return TransformedText(
            AnnotatedString("•".repeat(text.text.length)),
            OffsetMapping.Identity,
        )
    }
}

private data class CalibrationConfirmation(
    val knownWatts: Double,
    val currentGain: Double,
    val newGain: Double,
    val rawWatts: Double,
)

@Composable
fun SetupScreen(
    uiState: SetupUiState,
    config: SecurePlugState,
    connectionState: TransportConnectionState,
    liveReading: LiveTelemetryReading?,
    lastDiagnosticError: String?,
    onSelectThemeMode: (ThemeMode) -> Unit,
    onUpdatePlugLabel: (String) -> Unit,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onImportPlug: (mac: String, name: String?, key: String, clearHistory: Boolean) -> Unit,
    onProvisionNewKey: (mac: String, name: String?, ssid: String, password: String, key: String, clearHistory: Boolean) -> Unit,
    onSelectTariffPreset: (TariffPresetId) -> Unit,
    onUpdateTariffDetails: (
        flatRateInr: Double?,
        resetDay: Int?,
        baselineKwh: Double?,
        dutyPercent: Double?,
        includeFixed: Boolean?,
        contractedKw: Double?,
    ) -> Unit,
    onCaptureZeroOffset: () -> Unit,
    onPreviewCalibrationGain: (Double) -> Double?,
    onCalibrateKnownLoad: (Double, Double) -> Unit,
    onResetCalibration: () -> Unit,
    onForgetPlugAndHistory: () -> Unit = {},
) {
    val colors = QOTheme.colors
    val context = LocalContext.current
    var selectedTab by rememberSaveable(config.isConfigured) {
        mutableIntStateOf(if (config.isConfigured) 1 else 0)
    }
    var macInput by rememberSaveable(config.plugMac) { mutableStateOf(config.plugMac ?: "") }
    var selectedName by rememberSaveable(config.plugName) { mutableStateOf(config.plugName) }
    var labelInput by rememberSaveable(config.plugLabel) { mutableStateOf(config.plugLabel) }

    var importKey by rememberSaveable(config.securityKey) {
        mutableStateOf(config.securityKey ?: "")
    }
    var showImportKey by rememberSaveable { mutableStateOf(false) }

    var wifiSsid by rememberSaveable { mutableStateOf("") }
    var wifiPassword by rememberSaveable { mutableStateOf("") }
    var showWifiPassword by rememberSaveable { mutableStateOf(false) }
    var generatedKey by rememberSaveable { mutableStateOf(PlugCrypto.generateRandomSecurityKey()) }
    var showGeneratedKey by rememberSaveable { mutableStateOf(false) }

    var diagnosticsExpanded by rememberSaveable { mutableStateOf(false) }
    var activeHelp by remember { mutableStateOf<HelpTopic?>(null) }
    var pendingCalibration by remember { mutableStateOf<CalibrationConfirmation?>(null) }
    var pendingPlugSwitchAction by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
    var confirmForgetPlug by remember { mutableStateOf(false) }
    var wifiCandidates by remember { mutableStateOf<List<WifiSsidCandidate>?>(null) }
    var wifiDetectHint by remember { mutableStateOf<String?>(null) }

    fun runWifiScan() {
        when (val outcome = WifiScannerHelper.scanNearby24Ghz(context)) {
            is WifiScanOutcome.Ready -> {
                if (outcome.candidates.isEmpty()) {
                    wifiDetectHint = "No 2.4 GHz networks cached yet. Make sure Wi-Fi + Location are ON, or type the SSID manually."
                } else {
                    wifiDetectHint = null
                    wifiCandidates = outcome.candidates
                }
            }
            WifiScanOutcome.LocationDisabled -> {
                wifiDetectHint = "Android requires phone Location to be toggled ON to read Wi-Fi names."
            }
            WifiScanOutcome.WifiDisabled -> {
                wifiDetectHint = "Turn phone Wi-Fi ON first so QOmeter can list 2.4 GHz networks."
            }
            WifiScanOutcome.PermissionRequired -> {
                wifiDetectHint = "Location permission is needed once to list nearby Wi-Fi names."
            }
        }
    }

    val wifiPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        if (results[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
            runWifiScan()
        } else {
            wifiDetectHint = "Precise location permission is needed once by Android to list Wi-Fi names, or type your SSID manually."
        }
    }

    fun startWifiDetect() {
        if (WifiScannerHelper.hasWifiDetectPermission(context)) {
            runWifiScan()
        } else {
            wifiPermLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                )
            )
        }
    }

    DisposableEffect(Unit) {
        onDispose { onStopScan() }
    }

    activeHelp?.let { topic ->
        ContextualHelpSheet(topic = topic, onDismiss = { activeHelp = null })
    }

    pendingPlugSwitchAction?.let { proceed ->
        AlertDialog(
            onDismissRequest = { pendingPlugSwitchAction = null },
            containerColor = colors.elevatedSurface,
            titleContentColor = colors.primaryText,
            textContentColor = colors.secondaryText,
            title = { Text("Switch to a Different Plug?", fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "You are switching from ${config.plugMac} to ${macInput.trim().uppercase()}. Clear stored history first so daily totals do not mix two plugs?",
                        fontSize = 13.sp,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val action = proceed
                        pendingPlugSwitchAction = null
                        action(true)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.glacierBlue,
                        contentColor = colors.onAccentButton,
                    ),
                ) {
                    Text("Clear Old & Connect", color = colors.onAccentButton, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { pendingPlugSwitchAction = null }) {
                        Text("Cancel", color = colors.secondaryText)
                    }
                    TextButton(onClick = {
                        val action = proceed
                        pendingPlugSwitchAction = null
                        action(false)
                    }) {
                        Text("Keep Logs", color = colors.glacierBlue)
                    }
                }
            },
        )
    }

    if (confirmForgetPlug) {
        AlertDialog(
            onDismissRequest = { confirmForgetPlug = false },
            containerColor = colors.elevatedSurface,
            titleContentColor = colors.primaryText,
            textContentColor = colors.secondaryText,
            title = { Text("Forget Plug & Clear Logs?", fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    "Removes the saved BLE MAC, 16-character securityKey, and local SQLite logs on this phone.",
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmForgetPlug = false
                        onForgetPlugAndHistory()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.coralRose,
                        contentColor = colors.primaryText,
                    ),
                ) {
                    Text("Erase All", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmForgetPlug = false }) {
                    Text("Cancel", color = colors.secondaryText)
                }
            },
        )
    }

    wifiCandidates?.let { candidates ->
        AlertDialog(
            onDismissRequest = { wifiCandidates = null },
            containerColor = colors.elevatedSurface,
            titleContentColor = colors.primaryText,
            textContentColor = colors.secondaryText,
            title = { Text("Select 2.4 GHz Wi-Fi", fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    candidates.take(8).forEach { cand ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = colors.secondarySurface,
                            border = BorderStroke(
                                1.dp,
                                if (cand.isConnected) colors.glacierBlue.copy(alpha = 0.6f) else colors.hairlineBorder,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    wifiSsid = cand.ssid
                                    wifiCandidates = null
                                },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = cand.ssid,
                                    color = colors.primaryText,
                                    fontSize = 13.sp,
                                    fontWeight = if (cand.isConnected) FontWeight.SemiBold else FontWeight.Medium,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = if (cand.isConnected) "Connected" else "${cand.rssi} dBm",
                                    style = ObsidianStyles.TabularSmall,
                                    color = if (cand.isConnected) colors.glacierBlue else colors.secondaryText,
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                            }
                        }) {
                            Text("Location Settings", fontSize = 12.sp, color = colors.mutedLabel)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { wifiCandidates = null }) {
                    Text("Close", color = colors.secondaryText)
                }
            },
        )
    }

    pendingCalibration?.let { confirm ->
        val outOfRange = confirm.newGain < 0.80 || confirm.newGain > 1.25
        AlertDialog(
            onDismissRequest = { pendingCalibration = null },
            containerColor = colors.elevatedSurface,
            titleContentColor = colors.primaryText,
            textContentColor = colors.secondaryText,
            title = {
                Text("Confirm Wattage Gain", fontWeight = FontWeight.SemiBold)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = String.format(
                            Locale.US,
                            "Current Gain: %.4fx  →  New Gain: %.4fx",
                            confirm.currentGain,
                            confirm.newGain,
                        ),
                        style = ObsidianStyles.TabularBody,
                        color = colors.primaryText,
                    )
                    Text(
                        text = String.format(
                            Locale.US,
                            "Live Raw: %.2f W  →  Calibrated: %.2f W",
                            confirm.rawWatts,
                            confirm.knownWatts,
                        ),
                        style = ObsidianStyles.TabularSmall,
                        color = colors.secondaryText,
                    )
                    if (outOfRange) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = colors.amber.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "Large adjustment outside 0.80x–1.25x. Double-check your reference load wattage before saving.",
                                fontSize = 12.sp,
                                color = colors.amber,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onCalibrateKnownLoad(confirm.knownWatts, confirm.newGain)
                        pendingCalibration = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.glacierBlue,
                        contentColor = colors.onAccentButton,
                    ),
                ) {
                    Text("Apply Gain", color = colors.onAccentButton, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingCalibration = null }) {
                    Text("Cancel", color = colors.secondaryText)
                }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "Plug & Settings",
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.primaryText,
            modifier = Modifier.padding(vertical = 4.dp),
        )

        // 0. Appearance (3-way ThemeMode Switcher)
        ObsidianCard(cornerRadius = 20.dp) {
            SectionCaption("APPEARANCE")
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.secondarySurface)
                    .border(1.dp, colors.hairlineBorder, RoundedCornerShape(12.dp))
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ThemeMode.entries.forEach { mode ->
                    val selected = config.themeMode == mode
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(
                                if (selected) colors.elevatedSurface else colors.secondarySurface
                            )
                            .border(
                                width = if (selected) 1.dp else 0.dp,
                                color = if (selected) colors.glacierBlue.copy(alpha = 0.55f) else colors.secondarySurface,
                                shape = RoundedCornerShape(9.dp),
                            )
                            .clickable { onSelectThemeMode(mode) }
                            .padding(vertical = 8.dp),
                    ) {
                        Text(
                            text = mode.label,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) colors.glacierBlue else colors.secondaryText,
                        )
                    }
                }
            }
        }

        // 1. Custom Plug Label Card
        ObsidianCard(cornerRadius = 20.dp) {
            SectionCaption("PLUG LABEL")
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = labelInput,
                    onValueChange = { labelInput = it },
                    placeholder = { Text("Desk Plug") },
                    singleLine = true,
                    colors = obsidianFieldColors(),
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = { onUpdatePlugLabel(labelInput) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.secondarySurface,
                        contentColor = colors.glacierBlue,
                    ),
                    border = BorderStroke(1.dp, colors.hairlineBorder),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.height(52.dp),
                ) {
                    Text("Save", color = colors.glacierBlue)
                }
            }
        }

        // 2. Nearby Plugs Card
        ObsidianCard(cornerRadius = 20.dp) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionCaption("NEARBY QUBO PLUGS")
                if (uiState.isScanning) {
                    OutlinedButton(
                        onClick = onStopScan,
                        border = BorderStroke(1.dp, colors.glacierBlue.copy(alpha = 0.6f)),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = colors.glacierBlue,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Stop", color = colors.glacierBlue, fontSize = 12.sp)
                    }
                } else {
                    Button(
                        onClick = onStartScan,
                        enabled = !uiState.isWorking,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.glacierBlue.copy(alpha = 0.16f),
                            contentColor = colors.glacierBlue,
                        ),
                        border = BorderStroke(1.dp, colors.glacierBlue.copy(alpha = 0.5f)),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_bluetooth_searching),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Scan BLE", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.glacierBlue)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            uiState.scanError?.let { err ->
                Text(err, color = colors.coralRose, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
            }

            if (uiState.discoveredPlugs.isEmpty() && !uiState.isScanning) {
                Text(
                    text = "Tap Scan BLE to find QBO_P_ or QUBO_P_ plugs, or enter the MAC below.",
                    fontSize = 12.sp,
                    color = colors.secondaryText,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    uiState.discoveredPlugs.forEach { plug ->
                        DiscoveredPlugTile(
                            plug = plug,
                            selected = macInput.equals(plug.address, ignoreCase = true),
                            onSelect = {
                                macInput = plug.address
                                selectedName = plug.name
                                selectedTab = if (plug.isInPairingMode) 0 else 1
                            },
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = macInput,
                onValueChange = { macInput = it.uppercase() },
                label = { Text("Plug BLE MAC Address") },
                placeholder = { Text("AA:BB:CC:DD:EE:FF") },
                textStyle = ObsidianStyles.TabularBody.copy(fontFamily = FontFamily.Monospace),
                singleLine = true,
                colors = obsidianFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // 3. Security Key / Pairing Card (with selective ⓘ info)
        ObsidianCard(cornerRadius = 20.dp) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionCaption("SECURITY KEY & PAIRING")
                InfoIconButton(
                    contentDescription = "Security Key and Pairing info",
                    onClick = {
                        activeHelp = HelpTopic(
                            title = "Local Pairing & Security Key",
                            summary = "QOmeter auto-generates a private 16-character key during 'Pair New Plug' and encrypts it inside Android Keystore. You never need to remember or re-enter it on this phone.",
                            example = "First time? Hold the plug button ~10s until the LED blinks fast (QUBO_P_) and use 'Pair New Plug'. Only use 'Use Saved Key' if migrating phones or restoring a previously saved key.",
                        )
                    },
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.secondarySurface)
                    .border(1.dp, colors.hairlineBorder, RoundedCornerShape(12.dp))
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                listOf("Pair New Plug", "Use Saved Key").forEachIndexed { idx, title ->
                    val selected = selectedTab == idx
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(
                                if (selected) colors.elevatedSurface else colors.secondarySurface
                            )
                            .border(
                                width = if (selected) 1.dp else 0.dp,
                                color = if (selected) colors.glacierBlue.copy(alpha = 0.5f) else colors.secondarySurface,
                                shape = RoundedCornerShape(9.dp),
                            )
                            .clickable { selectedTab = idx }
                            .padding(vertical = 8.dp),
                    ) {
                        Text(
                            text = title,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) colors.glacierBlue else colors.secondaryText,
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            if (selectedTab == 0) {
                Text(
                    text = "Hold the plug button ~10s until the LED blinks rapidly (QUBO_P_ / S_01), select it above, and enter your 2.4 GHz Wi-Fi. A private local key is generated and saved automatically.",
                    fontSize = 12.sp,
                    color = colors.secondaryText,
                )
                Spacer(Modifier.height(10.dp))
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = wifiSsid,
                        onValueChange = { wifiSsid = it },
                        label = { Text("2.4 GHz Wi-Fi Name (SSID)") },
                        singleLine = true,
                        colors = obsidianFieldColors(),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        onClick = { startWifiDetect() },
                        border = BorderStroke(1.dp, colors.glacierBlue.copy(alpha = 0.55f)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.height(52.dp),
                    ) {
                        Text("Detect", fontSize = 12.sp, color = colors.glacierBlue, fontWeight = FontWeight.SemiBold)
                    }
                }
                Text(
                    text = "Control stays 100% Bluetooth: Wi-Fi is only sent once so the plug stops resetting BLE every 30s.",
                    fontSize = 11.sp,
                    color = colors.mutedLabel,
                    modifier = Modifier.padding(top = 4.dp),
                )
                wifiDetectHint?.let { hint ->
                    Text(
                        text = hint,
                        fontSize = 11.sp,
                        color = colors.amber,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                Spacer(Modifier.height(8.dp))
                @Suppress("DEPRECATION")
                OutlinedTextField(
                    value = wifiPassword,
                    onValueChange = { wifiPassword = it },
                    label = { Text("Wi-Fi Password") },
                    visualTransformation = if (showWifiPassword) VisualTransformation.None else DotMaskVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showWifiPassword = !showWifiPassword }) {
                            Icon(
                                painter = painterResource(
                                    if (showWifiPassword) R.drawable.ic_visibility_off else R.drawable.ic_visibility
                                ),
                                contentDescription = "Toggle password",
                                tint = colors.secondaryText,
                            )
                        }
                    },
                    singleLine = true,
                    colors = obsidianFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                @Suppress("DEPRECATION")
                OutlinedTextField(
                    value = generatedKey,
                    onValueChange = { if (it.length <= 16) generatedKey = it },
                    label = { Text("Auto-Generated Local Key (saved automatically)") },
                    visualTransformation = if (showGeneratedKey) VisualTransformation.None else DotMaskVisualTransformation(),
                    trailingIcon = {
                        Row {
                            IconButton(onClick = { showGeneratedKey = !showGeneratedKey }) {
                                Icon(
                                    painter = painterResource(
                                        if (showGeneratedKey) R.drawable.ic_visibility_off else R.drawable.ic_visibility
                                    ),
                                    contentDescription = "Toggle key",
                                    tint = colors.secondaryText,
                                )
                            }
                            IconButton(
                                onClick = { generatedKey = PlugCrypto.generateRandomSecurityKey() },
                                enabled = !uiState.isWorking,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_refresh),
                                    contentDescription = "Regenerate Key",
                                    tint = colors.glacierBlue,
                                )
                            }
                        }
                    },
                    textStyle = ObsidianStyles.TabularBody.copy(fontFamily = FontFamily.Monospace),
                    singleLine = true,
                    colors = obsidianFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Tip: Tap the eye icon if you want to note this key down before moving to another phone later.",
                    fontSize = 11.sp,
                    color = colors.mutedLabel,
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        val isReplacing = config.isConfigured &&
                            !config.plugMac.isNullOrBlank() &&
                            !config.plugMac.equals(macInput.trim(), ignoreCase = true)
                        if (isReplacing) {
                            pendingPlugSwitchAction = { clearHistory ->
                                onProvisionNewKey(
                                    macInput,
                                    selectedName,
                                    wifiSsid,
                                    wifiPassword,
                                    generatedKey,
                                    clearHistory,
                                )
                            }
                        } else {
                            onProvisionNewKey(
                                macInput,
                                selectedName,
                                wifiSsid,
                                wifiPassword,
                                generatedKey,
                                false,
                            )
                        }
                    },
                    enabled = !uiState.isWorking,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.emerald,
                        contentColor = colors.onAccentButton,
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text("Pair Plug & Save Key", fontWeight = FontWeight.SemiBold, color = colors.onAccentButton)
                }
            } else {
                Text(
                    text = "Only for an already-paired plug (*QBO_P_) whose 16-char key you saved earlier. Setting up fresh? Hold the plug button 10s (QUBO_P_) and switch to Pair New Plug, no key needed!",
                    fontSize = 12.sp,
                    color = colors.secondaryText,
                )
                if (!config.isConfigured && selectedName?.contains("*QBO_P_") == true && importKey.isBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = colors.glacierBlue.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, colors.glacierBlue.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "This plug is currently paired (*QBO_P_). Paste its saved key below, or hold its button ~10s until the LED flashes rapidly and use Pair New Plug.",
                            fontSize = 12.sp,
                            color = colors.glacierBlue,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                @Suppress("DEPRECATION")
                OutlinedTextField(
                    value = importKey,
                    onValueChange = { if (it.length <= 16) importKey = it },
                    label = { Text("Saved 16-char securityKey") },
                    placeholder = { Text("Only if saved from earlier pairing") },
                    visualTransformation = if (showImportKey) VisualTransformation.None else DotMaskVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showImportKey = !showImportKey }) {
                            Icon(
                                painter = painterResource(
                                    if (showImportKey) R.drawable.ic_visibility_off else R.drawable.ic_visibility
                                ),
                                contentDescription = if (showImportKey) "Hide key" else "Show key",
                                tint = colors.secondaryText,
                            )
                        }
                    },
                    textStyle = ObsidianStyles.TabularBody.copy(fontFamily = FontFamily.Monospace),
                    singleLine = true,
                    colors = obsidianFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )

                if (importKey == "ABCDEFGHIJKLMNOP" || config.securityKey == "ABCDEFGHIJKLMNOP") {
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = colors.amber.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Placeholder test key ABCDEFGHIJKLMNOP active. Switch to Pair New Plug to install a private random key.",
                            fontSize = 12.sp,
                            color = colors.amber,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        val isReplacing = config.isConfigured &&
                            !config.plugMac.isNullOrBlank() &&
                            !config.plugMac.equals(macInput.trim(), ignoreCase = true)
                        if (isReplacing) {
                            pendingPlugSwitchAction = { clearHistory ->
                                onImportPlug(macInput, selectedName, importKey, clearHistory)
                            }
                        } else {
                            onImportPlug(macInput, selectedName, importKey, false)
                        }
                    },
                    enabled = !uiState.isWorking,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.glacierBlue,
                        contentColor = colors.onAccentButton,
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text("Verify & Connect", fontWeight = FontWeight.SemiBold, color = colors.onAccentButton)
                }
            }

            if (uiState.isWorking) {
                Spacer(Modifier.height(10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = colors.glacierBlue,
                    )
                    Text(uiState.statusMessage ?: "Working...", fontSize = 13.sp, color = colors.primaryText)
                }
            } else {
                uiState.statusMessage?.let { msg ->
                    Spacer(Modifier.height(10.dp))
                    Text(msg, fontSize = 13.sp, color = colors.emerald)
                }
            }

            uiState.errorMessage?.let { err ->
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.coralRose.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, colors.coralRose.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = err,
                        color = colors.coralRose,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }
        }

        // 4. Tariff & Billing Settings (with selective ⓘ info, Sanctioned Load kW, Other Units/mo)
        val tariff = config.tariff
        var flatRateInput by remember { mutableStateOf(tariff.flatRateInr.toString()) }
        var resetDayInput by remember { mutableStateOf(tariff.billingCycleResetDay.toString()) }
        var baselineInput by remember { mutableStateOf(tariff.householdBaselineKwh.toString()) }
        var dutyInput by remember { mutableStateOf(tariff.electricityDutyPercent.toString()) }
        var sanctionedKwInput by remember { mutableStateOf(tariff.contractedKw.toString()) }
        LaunchedEffect(tariff.flatRateInr) {
            if (flatRateInput.toDoubleOrNull() != tariff.flatRateInr) {
                flatRateInput = tariff.flatRateInr.toString()
            }
        }
        LaunchedEffect(tariff.billingCycleResetDay) {
            if (resetDayInput.toIntOrNull() != tariff.billingCycleResetDay) {
                resetDayInput = tariff.billingCycleResetDay.toString()
            }
        }
        LaunchedEffect(tariff.householdBaselineKwh) {
            if (baselineInput.toDoubleOrNull() != tariff.householdBaselineKwh) {
                baselineInput = tariff.householdBaselineKwh.toString()
            }
        }
        LaunchedEffect(tariff.electricityDutyPercent) {
            if (dutyInput.toDoubleOrNull() != tariff.electricityDutyPercent) {
                dutyInput = tariff.electricityDutyPercent.toString()
            }
        }
        LaunchedEffect(tariff.contractedKw) {
            if (sanctionedKwInput.toDoubleOrNull() != tariff.contractedKw) {
                sanctionedKwInput = tariff.contractedKw.toString()
            }
        }

        ObsidianCard(cornerRadius = 20.dp) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionCaption("TARIFF & BILLING PRESETS (₹)")
                InfoIconButton(
                    contentDescription = "Tariff and Billing info",
                    onClick = {
                        activeHelp = HelpTopic(
                            title = "Tariff Slabs & Other Units/mo",
                            summary = "Uses your DISCOM slab rates plus 'Other Units/mo' so a single smart plug calculates its true marginal ₹/kWh on your household meter.",
                            example = "If your rest-of-house usage is already 200 kWh/mo on UPPCL Urban, this plug's units start in the ₹6.00/kWh slab instead of ₹5.50.",
                        )
                    },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    TariffPresetId.UPPCL_LMV1_URBAN to "UPPCL Urban",
                    TariffPresetId.UPPCL_RURAL to "UPPCL Rural",
                    TariffPresetId.FLAT_RATE to "Flat ₹",
                ).forEach { (preset, label) ->
                    val selected = tariff.presetId == preset
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (selected) colors.glacierBlue.copy(alpha = 0.16f)
                                else colors.secondarySurface
                            )
                            .border(
                                width = 1.dp,
                                color = if (selected) colors.glacierBlue.copy(alpha = 0.65f)
                                else colors.hairlineBorder,
                                shape = RoundedCornerShape(10.dp),
                            )
                            .clickable { onSelectTariffPreset(preset) }
                            .padding(vertical = 8.dp),
                    ) {
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (selected) colors.glacierBlue else colors.primaryText,
                        )
                    }
                }
            }

            if (tariff.presetId == TariffPresetId.FLAT_RATE) {
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = flatRateInput,
                    onValueChange = { v ->
                        flatRateInput = v
                        v.toDoubleOrNull()?.let { r -> onUpdateTariffDetails(r, null, null, null, null, null) }
                    },
                    label = { Text("Flat Rate (₹/kWh)") },
                    textStyle = ObsidianStyles.TabularBody,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    colors = obsidianFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = resetDayInput,
                    onValueChange = { v ->
                        resetDayInput = v
                        v.toIntOrNull()?.let { d -> onUpdateTariffDetails(null, d, null, null, null, null) }
                    },
                    label = { Text("Reset Day", fontSize = 11.sp) },
                    textStyle = ObsidianStyles.TabularBody,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    colors = obsidianFieldColors(),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = baselineInput,
                    onValueChange = { v ->
                        baselineInput = v
                        v.toDoubleOrNull()?.let { b -> onUpdateTariffDetails(null, null, b, null, null, null) }
                    },
                    label = { Text("Other Units/mo", fontSize = 11.sp) },
                    textStyle = ObsidianStyles.TabularBody,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    colors = obsidianFieldColors(),
                    modifier = Modifier.weight(1.25f),
                )
                OutlinedTextField(
                    value = dutyInput,
                    onValueChange = { v ->
                        dutyInput = v
                        v.toDoubleOrNull()?.let { d -> onUpdateTariffDetails(null, null, null, d, null, null) }
                    },
                    label = { Text("Duty %", fontSize = 11.sp) },
                    textStyle = ObsidianStyles.TabularBody,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    colors = obsidianFieldColors(),
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Other Units/mo = Rest of house monthly kWh for slab placement",
                fontSize = 11.sp,
                color = colors.mutedLabel,
            )

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Include Fixed Charge Share",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.primaryText,
                    )
                    Text(
                        text = String.format(
                            Locale.US,
                            "₹%.0f/kW × %.1f kW = ₹%.0f/mo",
                            tariff.fixedChargePerKwInr,
                            tariff.contractedKw,
                            tariff.fixedChargePerKwInr * tariff.contractedKw,
                        ),
                        style = ObsidianStyles.TabularSmall,
                        color = colors.secondaryText,
                    )
                }
                Switch(
                    checked = tariff.includeFixedCharge,
                    onCheckedChange = { checked ->
                        onUpdateTariffDetails(null, null, null, null, checked, null)
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = colors.onAccentButton,
                        checkedTrackColor = colors.emerald,
                        uncheckedThumbColor = colors.secondaryText,
                        uncheckedTrackColor = colors.secondarySurface,
                        uncheckedBorderColor = colors.hairlineBorder,
                    ),
                )
            }

            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = sanctionedKwInput,
                onValueChange = { v ->
                    sanctionedKwInput = v
                    v.toDoubleOrNull()?.takeIf { it > 0.0 }?.let { kw ->
                        onUpdateTariffDetails(null, null, null, null, null, kw)
                    }
                },
                label = { Text("Sanctioned Load (kW)") },
                textStyle = ObsidianStyles.TabularBody,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                colors = obsidianFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // 5. Known-Load Calibration Wizard (with selective ⓘ info + Confirmation Dialog)
        var knownWattsInput by remember { mutableStateOf("") }
        val cal = config.calibration

        ObsidianCard(cornerRadius = 20.dp) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionCaption("WATTAGE CALIBRATION")
                    InfoIconButton(
                        contentDescription = "Wattage Calibration info",
                        onClick = {
                            activeHelp = HelpTopic(
                                title = "Wattage Calibration",
                                summary = "Corrects small standby zero-offsets or linear shunt drift against a known resistive load (like a 60 W or 100 W incandescent bulb).",
                                example = "Leave Gain at 1.0000x unless your plug reads noticeably off from a verified reference meter.",
                            )
                        },
                    )
                }
                TextButton(onClick = {
                    knownWattsInput = ""
                    onResetCalibration()
                }) {
                    Text("Reset", color = colors.secondaryText, fontSize = 12.sp)
                }
            }
            Text(
                text = String.format(
                    Locale.US,
                    "Offset: %.2f W  •  Gain: %.4fx  •  Live Raw: %s",
                    cal.zeroOffsetWatts,
                    cal.gainMultiplier,
                    liveReading?.let { String.format(Locale.US, "%.2f W", it.rawWatts) } ?: "—",
                ),
                style = ObsidianStyles.TabularSmall,
                color = colors.secondaryText,
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onCaptureZeroOffset,
                    enabled = liveReading != null,
                    border = BorderStroke(1.dp, colors.hairlineBorder),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.height(50.dp),
                ) {
                    Text("Zero Offset", fontSize = 12.sp, color = colors.primaryText)
                }
                OutlinedTextField(
                    value = knownWattsInput,
                    onValueChange = { knownWattsInput = it },
                    label = { Text("Known W", fontSize = 11.sp) },
                    placeholder = { Text("e.g. 60.0", fontSize = 12.sp) },
                    textStyle = ObsidianStyles.TabularBody,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    colors = obsidianFieldColors(),
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        val kw = knownWattsInput.toDoubleOrNull() ?: return@Button
                        val previewGain = onPreviewCalibrationGain(kw) ?: return@Button
                        val rawW = liveReading?.rawWatts ?: return@Button
                        pendingCalibration = CalibrationConfirmation(
                            knownWatts = kw,
                            currentGain = cal.gainMultiplier,
                            newGain = previewGain,
                            rawWatts = rawW,
                        )
                    },
                    enabled = liveReading != null && (knownWattsInput.toDoubleOrNull() ?: 0.0) > 0.0,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.secondarySurface,
                        contentColor = colors.glacierBlue,
                    ),
                    border = BorderStroke(1.dp, colors.hairlineBorder),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.height(50.dp),
                ) {
                    Text("Calibrate", fontSize = 12.sp, color = colors.glacierBlue)
                }
            }
        }

        // 6. Collapsible Device Diagnostics Card (includes raw GATT UUID trace)
        ObsidianCard(
            cornerRadius = 20.dp,
            contentPadding = PaddingValues(16.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { diagnosticsExpanded = !diagnosticsExpanded },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionCaption("DEVICE DIAGNOSTICS")
                Icon(
                    painter = painterResource(
                        if (diagnosticsExpanded) R.drawable.ic_expand_less else R.drawable.ic_expand_more
                    ),
                    contentDescription = "Toggle diagnostics",
                    tint = colors.secondaryText,
                )
            }

            AnimatedVisibility(visible = diagnosticsExpanded) {
                Column(
                    modifier = Modifier.padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val statusCode = when (connectionState) {
                        is TransportConnectionState.Connected -> connectionState.statusCode ?: "—"
                        else -> liveReading?.statusCode ?: "—"
                    }
                    DiagnosticRow("Firmware / Model", config.lastKnownModel ?: "—")
                    DiagnosticRow("Vendor Status (dd03)", statusCode)
                    DiagnosticRow("BLE MAC Address", config.plugMac ?: "—")
                    DiagnosticRow("Advertised Name", config.plugName ?: "—")
                    DiagnosticRow("Key Storage", "DataStore 1.3.0 + Tink AEAD (Keystore)")
                    DiagnosticRow("Last BLE Trace", lastDiagnosticError ?: "None")
                    if (config.isConfigured) {
                        Spacer(Modifier.height(6.dp))
                        OutlinedButton(
                            onClick = { confirmForgetPlug = true },
                            border = BorderStroke(1.dp, colors.coralRose.copy(alpha = 0.55f)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Forget Saved Plug & Clear Logs", color = colors.coralRose, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscoveredPlugTile(
    plug: DiscoveredPlug,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    val colors = QOTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.secondarySurface)
            .border(
                width = 1.dp,
                color = if (selected) colors.glacierBlue else colors.hairlineBorder,
                shape = RoundedCornerShape(14.dp),
            )
            .clickable(onClick = onSelect)
            .padding(12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = plug.name,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.primaryText,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = plug.address,
                style = ObsidianStyles.TabularSmall.copy(fontFamily = FontFamily.Monospace),
                color = colors.secondaryText,
            )
        }

        Column(horizontalAlignment = Alignment.End) {
            val pillColor = if (plug.isInPairingMode) colors.glacierBlue else colors.emerald
            Surface(
                shape = CircleShape,
                color = pillColor.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, pillColor.copy(alpha = 0.45f)),
            ) {
                Text(
                    text = if (plug.isInPairingMode) "S_01 Pairing" else "Provisioned",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = pillColor,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(
                    painter = painterResource(R.drawable.ic_signal),
                    contentDescription = null,
                    tint = colors.secondaryText,
                    modifier = Modifier.size(13.dp),
                )
                Text(
                    text = "${plug.rssi} dBm",
                    style = ObsidianStyles.TabularSmall,
                    color = colors.secondaryText,
                )
            }
        }
    }
}

@Composable
private fun DiagnosticRow(label: String, value: String) {
    val colors = QOTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, fontSize = 12.sp, color = colors.mutedLabel)
        Spacer(Modifier.width(8.dp))
        Text(
            text = value,
            style = ObsidianStyles.TabularSmall,
            color = colors.primaryText,
        )
    }
}
