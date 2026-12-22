package com.qometer

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.qometer.ui.HistoryScreen
import com.qometer.ui.LiveMonitorScreen
import com.qometer.ui.MainTab
import com.qometer.ui.MainViewModel
import com.qometer.ui.SafetyScreen
import com.qometer.ui.SetupScreen
import com.qometer.ui.theme.QOmeterTheme
import com.qometer.ui.theme.QOTheme
import com.qometer.ui.theme.resolveIsDarkTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        setContent {
            val config by viewModel.configState.collectAsStateWithLifecycle()
            val isDark = resolveIsDarkTheme(config.themeMode)
            val view = LocalView.current

            LaunchedEffect(isDark) {
                val barStyle = if (isDark) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !isDark
                    isAppearanceLightNavigationBars = !isDark
                }
            }

            QOmeterTheme(themeMode = config.themeMode, dynamicColor = false) {
                val colors = QOTheme.colors
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = colors.canvasBackground,
                ) {
                    val requiredPermissions = remember { requiredBlePermissions() }
                    var permissionsGranted by remember {
                        mutableStateOf(hasAllPermissions(requiredPermissions))
                    }

                    val permissionLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.RequestMultiplePermissions()
                    ) { results ->
                        permissionsGranted = requiredPermissions.all { results[it] == true }
                        if (permissionsGranted) {
                            viewModel.onPermissionsReadyAndActive()
                        }
                    }

                    LaunchedEffect(permissionsGranted) {
                        if (permissionsGranted) {
                            viewModel.onPermissionsReadyAndActive()
                        } else {
                            permissionLauncher.launch(requiredPermissions)
                        }
                    }

                    if (!permissionsGranted) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .statusBarsPadding()
                                .navigationBarsPadding()
                                .padding(24.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = "Bluetooth Permission Required",
                                fontSize = 20.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.primaryText,
                            )
                            Text(
                                text = "QOmeter needs local Bluetooth permission to scan and talk directly to your Qubo smart plug offline.",
                                fontSize = 14.sp,
                                color = colors.secondaryText,
                            )
                            Button(
                                onClick = { permissionLauncher.launch(requiredPermissions) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.glacierBlue,
                                    contentColor = colors.onAccentButton,
                                ),
                            ) {
                                Text(
                                    "Grant Bluetooth Access",
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.onAccentButton,
                                )
                            }
                        }
                    } else {
                        val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
                        val setupState by viewModel.setupState.collectAsStateWithLifecycle()
                        val liveState by viewModel.liveUiState.collectAsStateWithLifecycle()
                        val historyState by viewModel.historyUiState.collectAsStateWithLifecycle()
                        val safetyRuntime by viewModel.safetyRuntimeState.collectAsStateWithLifecycle()
                        val lastDiagnostic by viewModel.lastDiagnosticError.collectAsStateWithLifecycle()
                        val isMonitorServiceRunning by viewModel.isMonitorServiceRunning.collectAsStateWithLifecycle()

                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(colors.canvasBackground)
                                .statusBarsPadding(),
                        ) {
                            Box(modifier = Modifier.weight(1f)) {
                                when (selectedTab) {
                                    MainTab.LIVE -> LiveMonitorScreen(
                                        uiState = liveState,
                                        relayConfirmedEvent = viewModel.relayConfirmedEvent,
                                        onToggleRelay = viewModel::toggleRelay,
                                        onToggleLock = viewModel::toggleRelayLock,
                                        onStartSession = viewModel::startBenchmarkSession,
                                        onStopSession = viewModel::stopBenchmarkSession,
                                        onClearCompletedSession = viewModel::clearCompletedSession,
                                        onDismissError = viewModel::clearActionError,
                                        onSelectLiveWindow = viewModel::selectLiveWindow,
                                        onNavigateToSetup = { viewModel.selectTab(MainTab.SETUP) },
                                    )

                                    MainTab.HISTORY -> HistoryScreen(
                                        uiState = historyState,
                                        onSelectRange = viewModel::selectHistoryRange,
                                        onExportCsvToUri = viewModel::exportCsvToUri,
                                        onClearExportMessage = viewModel::clearExportMessage,
                                    )

                                    MainTab.SAFETY -> SafetyScreen(
                                        safety = config.safety,
                                        runtimeState = safetyRuntime,
                                        connectionState = liveState.connectionState,
                                        isMonitorServiceRunning = isMonitorServiceRunning,
                                        onToggleBackgroundMonitoring = viewModel::toggleBackgroundMonitoring,
                                        onUpdateSafety = viewModel::updateSafety,
                                        onStartCountdown = viewModel::startCountdownTimer,
                                        onCancelCountdown = viewModel::cancelCountdownTimer,
                                        onClearTripAlert = viewModel::clearSafetyTripAlert,
                                    )

                                    MainTab.SETUP -> SetupScreen(
                                        uiState = setupState,
                                        config = config,
                                        connectionState = liveState.connectionState,
                                        liveReading = liveState.liveReading,
                                        lastDiagnosticError = lastDiagnostic,
                                        onSelectThemeMode = viewModel::setThemeMode,
                                        onUpdatePlugLabel = viewModel::updatePlugLabel,
                                        onStartScan = viewModel::startBleScan,
                                        onStopScan = viewModel::stopBleScan,
                                        onImportPlug = { mac, name, key, clearOld ->
                                            viewModel.importExistingPlug(mac, name, key, clearOld)
                                        },
                                        onProvisionNewKey = { mac, name, ssid, pass, key, clearOld ->
                                            viewModel.provisionNewKey(mac, name, ssid, pass, key, clearOld)
                                        },
                                        onSelectTariffPreset = viewModel::selectTariffPreset,
                                        onUpdateTariffDetails = viewModel::updateTariffDetails,
                                        onCaptureZeroOffset = viewModel::captureZeroOffsetFromLive,
                                        onPreviewCalibrationGain = viewModel::previewCalibrationGain,
                                        onCalibrateKnownLoad = { kw, gain ->
                                            viewModel.calibrateWithKnownLoad(kw, gain)
                                        },
                                        onResetCalibration = viewModel::resetCalibration,
                                        onForgetPlugAndHistory = viewModel::forgetPlugAndClearHistory,
                                    )
                                }
                            }

                            QOBottomNavBar(
                                selectedTab = selectedTab,
                                onSelectTab = viewModel::selectTab,
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.refreshDayRollover()
        if (hasAllPermissions(requiredBlePermissions())) {
            viewModel.onPermissionsReadyAndActive()
        }
    }

    override fun onStop() {
        super.onStop()
        viewModel.onAppBackgrounded()
    }

    private fun requiredBlePermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
        )
        else -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    private fun hasAllPermissions(perms: Array<String>): Boolean =
        perms.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
}

@Composable
private fun QOBottomNavBar(
    selectedTab: MainTab,
    onSelectTab: (MainTab) -> Unit,
) {
    val colors = QOTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.bottomBarSurface)
            .navigationBarsPadding(),
    ) {
        HorizontalDivider(thickness = 1.dp, color = colors.bottomBarBorder)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NavBarItem(
                tab = MainTab.LIVE,
                iconRes = R.drawable.ic_bolt,
                selected = selectedTab == MainTab.LIVE,
                onClick = { onSelectTab(MainTab.LIVE) },
                modifier = Modifier.weight(1f),
            )
            NavBarItem(
                tab = MainTab.HISTORY,
                iconRes = R.drawable.ic_bar_chart,
                selected = selectedTab == MainTab.HISTORY,
                onClick = { onSelectTab(MainTab.HISTORY) },
                modifier = Modifier.weight(1f),
            )
            NavBarItem(
                tab = MainTab.SAFETY,
                iconRes = R.drawable.ic_shield,
                selected = selectedTab == MainTab.SAFETY,
                onClick = { onSelectTab(MainTab.SAFETY) },
                modifier = Modifier.weight(1f),
            )
            NavBarItem(
                tab = MainTab.SETUP,
                iconRes = R.drawable.ic_tune,
                selected = selectedTab == MainTab.SETUP,
                onClick = { onSelectTab(MainTab.SETUP) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun NavBarItem(
    tab: MainTab,
    @DrawableRes iconRes: Int,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = QOTheme.colors
    val contentColor = if (selected) colors.glacierBlue else colors.mutedLabel
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(vertical = 2.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .clip(RoundedCornerShape(14.dp))
                .background(
                    if (selected) colors.secondarySurface else colors.bottomBarSurface
                )
                .padding(horizontal = 16.dp, vertical = 5.dp),
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = tab.label,
                tint = contentColor,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.height(3.dp))
        Text(
            text = tab.label,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) colors.primaryText else colors.mutedLabel,
        )
    }
}
