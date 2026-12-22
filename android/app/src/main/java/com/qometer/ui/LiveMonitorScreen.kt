package com.qometer.ui

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qometer.R
import com.qometer.ble.TransportConnectionState
import com.qometer.domain.SessionBenchmarkRecord
import com.qometer.domain.TariffPresetId
import com.qometer.ui.components.ContextualHelpSheet
import com.qometer.ui.components.HelpTopic
import com.qometer.ui.components.ObsidianCard
import com.qometer.ui.components.SectionCaption
import com.qometer.ui.theme.ObsidianStyles
import com.qometer.ui.theme.QOTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

@Composable
fun LiveMonitorScreen(
    uiState: LiveUiState,
    relayConfirmedEvent: Flow<Boolean>,
    onToggleRelay: (Boolean) -> Unit,
    onToggleLock: (Boolean) -> Unit,
    onStartSession: (String) -> Unit,
    onStopSession: () -> Unit,
    onClearCompletedSession: () -> Unit,
    onDismissError: () -> Unit,
    onSelectLiveWindow: (LiveWindow) -> Unit,
    onNavigateToSetup: () -> Unit,
) {
    val colors = QOTheme.colors
    val context = LocalContext.current
    val view = LocalView.current
    val reading = uiState.liveReading
    val conn = uiState.connectionState
    val isSwitching = conn is TransportConnectionState.Switching
    val isConnected = conn is TransportConnectionState.Connected
    var nowWallMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(isConnected, reading?.timestampUtcMs) {
        while (isConnected) {
            nowWallMs = System.currentTimeMillis()
            delay(2_000L)
        }
    }
    val readingAgeMs = if (reading != null) nowWallMs - reading.timestampUtcMs else 0L
    val isTelemetryStale = isConnected && !isSwitching && (reading == null || readingAgeMs > 10_000L)
    val relayOn = when (conn) {
        is TransportConnectionState.Switching -> conn.targetRelayOn
        else -> reading?.relayOn ?: false
    }
    val toggleLockEnabled = uiState.plugConfig.safety.toggleLockEnabled
    val haptic = LocalHapticFeedback.current
    var activeHelp by remember { mutableStateOf<HelpTopic?>(null) }
    var holdHintVisible by remember { mutableStateOf(false) }

    // Stage 2 mechanical haptic confirmation the instant BLE verifies dd02 flipped
    LaunchedEffect(relayConfirmedEvent) {
        relayConfirmedEvent.collect {
            triggerConfirmedHaptic(context, view)
        }
    }

    LaunchedEffect(holdHintVisible) {
        if (holdHintVisible) {
            delay(1800L)
            holdHintVisible = false
        }
    }

    activeHelp?.let { topic ->
        ContextualHelpSheet(topic = topic, onDismiss = { activeHelp = null })
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. Minimal Top Bar: Brand Emblem + Plug Label + Animated Status Pill
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f),
            ) {
                Surface(
                    shape = RoundedCornerShape(9.dp),
                    color = Color(0xFF0B0E14),
                    border = BorderStroke(1.dp, colors.hairlineBorder),
                    modifier = Modifier.size(30.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Image(
                            painter = painterResource(R.drawable.ic_brand_mark),
                            contentDescription = "QOmeter",
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Text(
                    text = uiState.plugConfig.plugLabel.ifBlank { "QOmeter" },
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(12.dp))
            StatusPill(
                connectionState = conn,
                isTelemetryStale = isTelemetryStale,
                staleAgeSec = (readingAgeMs / 1000L).coerceAtLeast(1L),
            )
        }

        uiState.actionError?.let { err ->
            ObsidianCard(
                borderColor = colors.coralRose.copy(alpha = 0.6f),
                containerColor = colors.coralRose.copy(alpha = 0.12f),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = err,
                        color = colors.coralRose,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onDismissError) {
                        Text("Dismiss", color = colors.coralRose, fontSize = 12.sp)
                    }
                }
            }
        }

        // 2. Hero Power Card (24.dp radius, subtle Load-Reactive Glow + Rolling Odometer + Hold-to-OFF Lock)
        val curWatts = reading?.calibratedWatts ?: 0.0
        val overloadLimit = uiState.plugConfig.safety.overloadLimitWatts
        val overloadWarnThreshold = if (uiState.plugConfig.safety.overloadEnabled) overloadLimit * 0.85 else Double.MAX_VALUE
        val targetHeroAccent by animateColorAsState(
            targetValue = when {
                !isConnected || !relayOn -> colors.hairlineBorder
                curWatts >= overloadWarnThreshold -> colors.coralRose.copy(alpha = 0.55f)
                curWatts >= 1000.0 -> colors.amber.copy(alpha = 0.45f)
                curWatts >= 10.0 -> colors.emerald.copy(alpha = 0.36f)
                else -> colors.glacierBlue.copy(alpha = 0.28f)
            },
            animationSpec = tween(420),
            label = "hero_ambient_border",
        )

        ObsidianCard(
            cornerRadius = 24.dp,
            borderColor = targetHeroAccent,
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        val wattsText = if (reading != null) {
                            String.format(Locale.US, "%.2f", reading.calibratedWatts)
                        } else {
                            "—"
                        }
                        RollingWattText(
                            text = wattsText,
                            animateRoll = reading != null && relayOn && !isSwitching,
                            color = colors.primaryText,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "W",
                            style = ObsidianStyles.HeroWattUnit,
                            color = colors.secondaryText,
                            modifier = Modifier.padding(bottom = 10.dp),
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    val stateLabel = when {
                        isSwitching -> "Switching..."
                        relayOn -> "Relay ON"
                        else -> "Relay OFF"
                    }
                    val stateColor = when {
                        isSwitching -> colors.amber
                        relayOn -> colors.emerald
                        else -> colors.secondaryText
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = String.format(Locale.US, "₹%.2f/hr", uiState.liveInrPerHour),
                            style = ObsidianStyles.TabularBody,
                            color = colors.secondaryText,
                        )
                        Text(
                            text = "  •  ",
                            color = colors.mutedLabel,
                            fontSize = 13.sp,
                        )
                        Text(
                            text = stateLabel,
                            color = stateColor,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    if (holdHintVisible) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Hold 1.5s to turn OFF (lock enabled)",
                            fontSize = 11.sp,
                            color = colors.amber,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }

                Spacer(Modifier.width(10.dp))

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SculptedPowerButton(
                        relayOn = relayOn,
                        isSwitching = isSwitching,
                        enabled = !isSwitching && isConnected,
                        requireHoldToTurnOff = toggleLockEnabled && relayOn,
                        onConfirmedPress = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onToggleRelay(!relayOn)
                        },
                        onEarlyHoldRelease = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            holdHintVisible = true
                        },
                    )
                    Surface(
                        shape = CircleShape,
                        color = if (toggleLockEnabled) colors.glacierBlue.copy(alpha = 0.14f) else colors.secondarySurface,
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (toggleLockEnabled) colors.glacierBlue.copy(alpha = 0.55f) else colors.hairlineBorder,
                        ),
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onToggleLock(!toggleLockEnabled)
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                painter = painterResource(
                                    if (toggleLockEnabled) R.drawable.ic_lock else R.drawable.ic_lock_open
                                ),
                                contentDescription = if (toggleLockEnabled) "OFF Lock Enabled" else "OFF Lock Disabled",
                                tint = if (toggleLockEnabled) colors.glacierBlue else colors.mutedLabel,
                                modifier = Modifier.size(11.dp),
                            )
                            Text(
                                text = if (toggleLockEnabled) "1.5s OFF" else "Tap",
                                fontSize = 10.sp,
                                color = if (toggleLockEnabled) colors.glacierBlue else colors.mutedLabel,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }
        }

        // 3. 3-Column Electrical Bento Row (equal height, zero Live ? icons; PF tile tappable for info)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ElectricalBentoTile(
                caption = "VOLTAGE",
                value = reading?.voltageVolts?.let { String.format(Locale.US, "%.1f V", it) } ?: "— V",
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
            ElectricalBentoTile(
                caption = "CURRENT",
                value = reading?.let { String.format(Locale.US, "%.3f A", it.currentAmps) } ?: "— A",
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
            ElectricalBentoTile(
                caption = "PWR FACTOR",
                value = uiState.powerFactor?.let { String.format(Locale.US, "%.2f PF", it) } ?: "— PF",
                onClick = {
                    activeHelp = HelpTopic(
                        title = "Power Factor (PF)",
                        summary = "Shows how efficiently your device turns drawn current into real active power (Raw W ÷ VA).",
                        example = "Resistive heaters read ~1.00 PF, while laptop/monitor power supplies commonly sit around 0.55–0.85 PF.",
                    )
                },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
        }

        // 4. Live Rolling Power Card (Touch-to-Scrub Enabled)
        var scrubIndex by remember { mutableStateOf<Int?>(null) }
        val activeScrubSample = scrubIndex?.let { idx ->
            uiState.recentSamples.getOrNull(idx.coerceIn(0, (uiState.recentSamples.size - 1).coerceAtLeast(0)))
        }

        ObsidianCard(
            cornerRadius = 20.dp,
            contentPadding = PaddingValues(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionCaption("LIVE POWER")
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (activeScrubSample != null) {
                        val scrubTime = DateTimeFormatter.ofPattern("HH:mm:ss")
                            .withZone(ZoneId.systemDefault())
                            .format(Instant.ofEpochMilli(activeScrubSample.timestampUtcMs))
                        Text(
                            text = String.format(Locale.US, "%s • %.1f W", scrubTime, activeScrubSample.watts),
                            style = ObsidianStyles.TabularSmall,
                            color = colors.glacierBlue,
                        )
                    } else {
                        val peak = uiState.recentSamples.maxOfOrNull { it.watts } ?: 0.0
                        Text(
                            text = String.format(Locale.US, "Peak %.1f W", peak),
                            style = ObsidianStyles.TabularSmall,
                            color = colors.secondaryText,
                        )
                    }
                    LiveWindow.entries.forEach { win ->
                        val active = win == uiState.liveWindow
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    if (active) colors.glacierBlue.copy(alpha = 0.16f)
                                    else colors.secondarySurface
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (active) colors.glacierBlue.copy(alpha = 0.6f)
                                    else colors.hairlineBorder,
                                    shape = RoundedCornerShape(8.dp),
                                )
                                .clickable {
                                    scrubIndex = null
                                    onSelectLiveWindow(win)
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = win.label,
                                style = ObsidianStyles.TabularSmall,
                                color = if (active) colors.glacierBlue else colors.secondaryText,
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            GlacierPowerChart(
                samples = uiState.recentSamples,
                windowDurationMs = uiState.liveWindow.durationMs,
                isLive = isConnected && !isTelemetryStale,
                scrubIndex = scrubIndex,
                onScrubIndexChange = { scrubIndex = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(148.dp),
            )
        }

        // 5. Usage & Billing Summary Card
        val today = uiState.todayStat
        val todayKwh = (today?.totalWh ?: 0.0) / 1000.0
        val monitoredMin = (today?.monitoredSeconds ?: 0L) / 60L
        val loggedHours = monitoredMin / 60L
        val loggedRemMin = monitoredMin % 60L

        ObsidianCard(
            cornerRadius = 20.dp,
            contentPadding = PaddingValues(16.dp),
        ) {
            SectionCaption("USAGE & BILLING")
            Spacer(Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                BillingStatColumn(
                    label = "TODAY",
                    primary = String.format(Locale.US, "₹%.2f", uiState.todayCostInr),
                    secondary = String.format(Locale.US, "%.3f kWh", todayKwh),
                    modifier = Modifier.weight(1f),
                )
                BillingStatColumn(
                    label = "CYCLE",
                    primary = String.format(Locale.US, "₹%.2f", uiState.cycleCostInr),
                    secondary = String.format(Locale.US, "%.3f kWh", uiState.cycleKwh),
                    modifier = Modifier.weight(1f),
                )
                BillingStatColumn(
                    label = "EST. MONTH",
                    primary = String.format(Locale.US, "₹%.0f", uiState.projectedMonthlyInr),
                    secondary = "Projected",
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val shortPresetName = when (uiState.plugConfig.tariff.presetId) {
                    TariffPresetId.UPPCL_LMV1_URBAN -> "UPPCL Urban"
                    TariffPresetId.UPPCL_RURAL -> "UPPCL Rural"
                    TariffPresetId.FLAT_RATE -> "Flat Rate"
                    TariffPresetId.CUSTOM -> "Custom"
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.secondarySurface,
                    border = BorderStroke(1.dp, colors.hairlineBorder),
                    modifier = Modifier.clickable(onClick = onNavigateToSetup),
                ) {
                    Text(
                        text = String.format(
                            Locale.US,
                            "%s • ₹%.2f/kWh",
                            shortPresetName,
                            uiState.marginalRateInr,
                        ),
                        style = ObsidianStyles.TabularSmall,
                        color = colors.primaryText,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.secondarySurface,
                    border = BorderStroke(1.dp, colors.hairlineBorder),
                    modifier = Modifier.clickable {
                        activeHelp = HelpTopic(
                            title = "Daily Monitored Coverage",
                            summary = "Shows how much of today your phone was actively connected over Bluetooth to the plug. Missing disconnect intervals are never guessed or interpolated.",
                            example = "If you take your phone out for 8 hours, Today's kWh reflects only the hours logged while in range.",
                        )
                    },
                ) {
                    Text(
                        text = "Logged ${loggedHours}h ${loggedRemMin}m / 24h",
                        style = ObsidianStyles.TabularSmall,
                        color = colors.secondaryText,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }

        // 6. Session Benchmark Recorder Card
        SessionBenchmarkCard(
            activeSession = uiState.activeSession,
            lastCompletedSession = uiState.lastCompletedSession,
            onStartSession = onStartSession,
            onStopSession = onStopSession,
            onClearCompleted = onClearCompletedSession,
        )
    }
}

@Composable
private fun StatusPill(
    connectionState: TransportConnectionState,
    isTelemetryStale: Boolean = false,
    staleAgeSec: Long = 0L,
) {
    val colors = QOTheme.colors
    val (label, dotColor) = when {
        connectionState is TransportConnectionState.Connected && isTelemetryStale ->
            "Stale (${staleAgeSec}s)" to colors.amber
        connectionState is TransportConnectionState.Connected -> "BLE Live" to colors.emerald
        connectionState is TransportConnectionState.Switching -> "Switching..." to colors.amber
        connectionState is TransportConnectionState.Connecting -> "Connecting" to colors.amber
        connectionState is TransportConnectionState.Disconnected -> "Paused" to colors.coralRose
        else -> "Paused" to colors.coolZinc
    }

    val shouldPulse = connectionState is TransportConnectionState.Connected ||
        connectionState is TransportConnectionState.Switching ||
        connectionState is TransportConnectionState.Connecting

    val infiniteTransition = rememberInfiniteTransition(label = "status_dot")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = if (shouldPulse) 0.35f else 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(900),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "dot_alpha",
    )

    Surface(
        shape = CircleShape,
        color = colors.secondarySurface,
        border = BorderStroke(1.dp, colors.hairlineBorder),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dotColor.copy(alpha = pulseAlpha)),
            )
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = if (connectionState is TransportConnectionState.Connected) {
                    colors.primaryText
                } else {
                    dotColor
                },
            )
        }
    }
}

@Composable
private fun SculptedPowerButton(
    relayOn: Boolean,
    isSwitching: Boolean,
    enabled: Boolean,
    requireHoldToTurnOff: Boolean,
    onConfirmedPress: () -> Unit,
    onEarlyHoldRelease: () -> Unit,
) {
    val colors = QOTheme.colors
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val holdProgress = remember { Animatable(0f) }

    val coreColor by animateColorAsState(
        targetValue = when {
            isSwitching -> colors.amber
            relayOn -> colors.emerald
            else -> colors.coolZinc
        },
        animationSpec = tween(260),
        label = "power_btn_color",
    )

    val gestureMod = if (requireHoldToTurnOff && enabled) {
        Modifier.pointerInput(enabled, requireHoldToTurnOff, relayOn) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                val startElapsed = SystemClock.elapsedRealtime()
                val holdDurationMs = 1_500L
                val holdJob = scope.launch {
                    holdProgress.snapTo(0f)
                    while (true) {
                        val elapsed = SystemClock.elapsedRealtime() - startElapsed
                        val progress = (elapsed.toFloat() / holdDurationMs).coerceIn(0f, 1f)
                        holdProgress.snapTo(progress)
                        if (elapsed >= holdDurationMs) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onConfirmedPress()
                            break
                        }
                        delay(32L)
                    }
                }
                val up = waitForUpOrCancellation()
                if (holdJob.isActive) {
                    holdJob.cancel()
                    scope.launch { holdProgress.snapTo(0f) }
                    if (up != null) {
                        onEarlyHoldRelease()
                    }
                } else {
                    scope.launch { holdProgress.snapTo(0f) }
                }
            }
        }
    } else {
        Modifier.clickable(enabled = enabled) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onConfirmedPress()
        }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(80.dp),
    ) {
        if (relayOn || isSwitching) {
            Box(
                modifier = Modifier
                    .size(80.dp)
                    .background(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                coreColor.copy(alpha = 0.28f),
                                Color.Transparent,
                            )
                        ),
                        shape = CircleShape,
                    ),
            )
        }

        Canvas(modifier = Modifier.size(72.dp)) {
            val frac = holdProgress.value
            if (frac > 0.01f) {
                drawArc(
                    color = colors.coralRose,
                    startAngle = -90f,
                    sweepAngle = 360f * frac,
                    useCenter = false,
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(
                    if (relayOn && !isSwitching) coreColor.copy(alpha = 0.16f)
                    else colors.secondarySurface
                )
                .border(
                    width = 1.5.dp,
                    color = coreColor.copy(alpha = if (enabled || isSwitching) 0.9f else 0.45f),
                    shape = CircleShape,
                )
                .then(gestureMod),
        ) {
            if (isSwitching) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    strokeWidth = 2.dp,
                    color = colors.amber,
                )
            } else {
                Icon(
                    painter = painterResource(R.drawable.ic_power),
                    contentDescription = if (relayOn) "Turn OFF" else "Turn ON",
                    tint = if (relayOn) colors.emerald else colors.primaryText.copy(alpha = 0.78f),
                    modifier = Modifier.size(28.dp),
                )
            }
        }
    }
}

@Composable
private fun RollingWattText(
    text: String,
    animateRoll: Boolean,
    color: Color,
) {
    Row(verticalAlignment = Alignment.Bottom) {
        text.forEachIndexed { idx, ch ->
            val revKey = text.length - 1 - idx
            if (ch.isDigit() && animateRoll) {
                key(revKey) {
                    AnimatedContent(
                        targetState = ch,
                        transitionSpec = {
                            (slideInVertically(tween(180)) { h -> h / 2 } + fadeIn(tween(150)))
                                .togetherWith(
                                    slideOutVertically(tween(140)) { h -> -h / 2 } + fadeOut(tween(100))
                                )
                                .using(SizeTransform(clip = false))
                        },
                        label = "odometer_digit",
                    ) { digit ->
                        Text(
                            text = digit.toString(),
                            style = ObsidianStyles.HeroWattNumber,
                            color = color,
                        )
                    }
                }
            } else {
                Text(
                    text = ch.toString(),
                    style = ObsidianStyles.HeroWattNumber,
                    color = color,
                )
            }
        }
    }
}

@Composable
private fun SessionBenchmarkCard(
    activeSession: SessionBenchmarkRecord?,
    lastCompletedSession: SessionBenchmarkRecord?,
    onStartSession: (String) -> Unit,
    onStopSession: () -> Unit,
    onClearCompleted: () -> Unit,
) {
    val colors = QOTheme.colors
    var selectedPreset by remember { mutableStateOf("Charge Test") }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(activeSession?.startUtcMs) {
        while (activeSession != null) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    ObsidianCard(cornerRadius = 20.dp) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionCaption("SESSION BENCHMARK")
            if (activeSession != null) {
                val elapsedSec = ((nowMs - activeSession.startUtcMs) / 1000L).coerceAtLeast(0L)
                Text(
                    text = String.format(
                        Locale.US,
                        "LIVE %02d:%02d:%02d",
                        elapsedSec / 3600,
                        (elapsedSec % 3600) / 60,
                        elapsedSec % 60,
                    ),
                    style = ObsidianStyles.TabularSmall,
                    color = colors.emerald,
                )
            } else if (lastCompletedSession != null) {
                TextButton(onClick = onClearCompleted, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                    Text("Clear", fontSize = 12.sp, color = colors.secondaryText)
                }
            }
        }

        if (activeSession != null) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = activeSession.label,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.primaryText,
            )
            Spacer(Modifier.height(10.dp))
            SessionStatsRow(session = activeSession)
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onStopSession,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.coralRose.copy(alpha = 0.16f),
                    contentColor = colors.coralRose,
                ),
                border = BorderStroke(1.dp, colors.coralRose.copy(alpha = 0.55f)),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(painterResource(R.drawable.ic_stop), contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Stop & Save Benchmark", fontWeight = FontWeight.SemiBold, color = colors.coralRose)
            }
        } else {
            lastCompletedSession?.let { done ->
                val totalSec = ((done.endUtcMs ?: done.startUtcMs) - done.startUtcMs) / 1000L
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.secondarySurface,
                    border = BorderStroke(1.dp, colors.hairlineBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(done.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.primaryText)
                            Text(
                                text = String.format(Locale.US, "%02dm %02ds", totalSec / 60, totalSec % 60),
                                style = ObsidianStyles.TabularSmall,
                                color = colors.glacierBlue,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        SessionStatsRow(session = done)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf("Charge Test", "Work", "Gaming").forEach { tag ->
                    val active = selectedPreset == tag
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (active) colors.glacierBlue.copy(alpha = 0.16f) else colors.secondarySurface)
                            .border(
                                width = 1.dp,
                                color = if (active) colors.glacierBlue.copy(alpha = 0.6f) else colors.hairlineBorder,
                                shape = RoundedCornerShape(9.dp),
                            )
                            .clickable { selectedPreset = tag }
                            .padding(vertical = 7.dp),
                    ) {
                        Text(tag, fontSize = 12.sp, color = if (active) colors.glacierBlue else colors.secondaryText)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = { onStartSession(selectedPreset) },
                border = BorderStroke(1.dp, colors.glacierBlue.copy(alpha = 0.55f)),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(painterResource(R.drawable.ic_play), contentDescription = null, tint = colors.glacierBlue, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Start \"$selectedPreset\"", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.glacierBlue)
            }
        }
    }
}

@Composable
private fun SessionStatsRow(session: SessionBenchmarkRecord) {
    val colors = QOTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column {
            SectionCaption("ENERGY")
            Text(String.format(Locale.US, "%.1f Wh", session.totalWh), style = ObsidianStyles.TabularBody, color = colors.primaryText)
        }
        Column {
            SectionCaption("AVG / PEAK")
            Text(
                String.format(Locale.US, "%.0f / %.0f W", session.averageWatts, session.peakWatts),
                style = ObsidianStyles.TabularBody,
                color = colors.primaryText,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            SectionCaption("COST")
            Text(String.format(Locale.US, "₹%.2f", session.costInr), style = ObsidianStyles.TabularBody, color = colors.emerald)
        }
    }
}

private fun triggerConfirmedHaptic(context: Context, view: View) {
    val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }
    val didVibrate = runCatching {
        if (vib != null && vib.hasVibrator()) {
            vib.vibrate(VibrationEffect.createOneShot(42L, 210))
            true
        } else {
            false
        }
    }.getOrDefault(false)
    if (!didVibrate) {
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }
}

@Composable
private fun ElectricalBentoTile(
    caption: String,
    value: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val colors = QOTheme.colors
    val cardMod = if (onClick != null) {
        modifier.clickable(onClick = onClick)
    } else {
        modifier
    }
    ObsidianCard(
        modifier = cardMod,
        cornerRadius = 16.dp,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
    ) {
        Text(
            text = caption,
            style = ObsidianStyles.SectionCaption,
            color = colors.mutedLabel,
            maxLines = 1,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = value,
            style = ObsidianStyles.BentoValue,
            color = colors.primaryText,
            maxLines = 1,
        )
    }
}

@Composable
private fun BillingStatColumn(
    label: String,
    primary: String,
    secondary: String,
    modifier: Modifier = Modifier,
) {
    val colors = QOTheme.colors
    Column(modifier = modifier) {
        SectionCaption(label)
        Spacer(Modifier.height(4.dp))
        Text(
            text = primary,
            style = ObsidianStyles.BentoValue,
            color = colors.primaryText,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = secondary,
            style = ObsidianStyles.TabularSmall,
            color = colors.secondaryText,
        )
    }
}

@Composable
private fun GlacierPowerChart(
    samples: List<LiveSamplePoint>,
    windowDurationMs: Long,
    isLive: Boolean,
    scrubIndex: Int?,
    onScrubIndexChange: (Int?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = QOTheme.colors
    val haptic = LocalHapticFeedback.current
    val peak = max(10.0, (samples.maxOfOrNull { it.watts } ?: 0.0) * 1.15)
    val mid = peak / 2.0
    var lastHapticIdx by remember { mutableIntStateOf(-1) }
    val endTs = samples.lastOrNull()?.timestampUtcMs ?: 0L
    val startTs = endTs - max(1_000L, windowDurationMs)
    val spanMs = max(1_000L, endTs - startTs).toFloat()

    val haloRadiusState = if (isLive && samples.isNotEmpty() && scrubIndex == null) {
        val pulseTransition = rememberInfiniteTransition(label = "live_dot")
        pulseTransition.animateFloat(
            initialValue = 5f,
            targetValue = 13f,
            animationSpec = infiniteRepeatable(
                animation = tween(1100),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "halo_radius",
        )
    } else {
        null
    }

    Row(modifier = modifier) {
        Column(
            modifier = Modifier
                .width(42.dp)
                .height(148.dp)
                .padding(vertical = 2.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = String.format(Locale.US, "%.0fW", peak),
                style = ObsidianStyles.TabularSmall.copy(fontSize = 10.sp),
                color = colors.mutedLabel,
            )
            Text(
                text = String.format(Locale.US, "%.0fW", mid),
                style = ObsidianStyles.TabularSmall.copy(fontSize = 10.sp),
                color = colors.mutedLabel,
            )
            Text(
                text = "0W",
                style = ObsidianStyles.TabularSmall.copy(fontSize = 10.sp),
                color = colors.mutedLabel,
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .height(148.dp)
                .pointerInput(samples, windowDurationMs) {
                    if (samples.isEmpty()) return@pointerInput
                    fun indexForX(x: Float, widthPx: Float): Int {
                        if (samples.size <= 1 || widthPx <= 0f) return 0
                        var bestIdx = 0
                        var bestDist = Float.MAX_VALUE
                        for (i in samples.indices) {
                            val sx = (((samples[i].timestampUtcMs - startTs).toFloat() / spanMs).coerceIn(0f, 1f)) * widthPx
                            val d = kotlin.math.abs(sx - x)
                            if (d < bestDist) {
                                bestDist = d
                                bestIdx = i
                            }
                        }
                        return bestIdx
                    }
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            val idx = indexForX(offset.x, size.width.toFloat())
                            lastHapticIdx = idx
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onScrubIndexChange(idx)
                        },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            val idx = indexForX(change.position.x, size.width.toFloat())
                            if (idx != lastHapticIdx) {
                                lastHapticIdx = idx
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            onScrubIndexChange(idx)
                        },
                        onDragEnd = {
                            lastHapticIdx = -1
                            onScrubIndexChange(null)
                        },
                        onDragCancel = {
                            lastHapticIdx = -1
                            onScrubIndexChange(null)
                        },
                    )
                }
                .drawWithCache {
                    val dashEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
                    val gridStrokePx = 1.dp.toPx()
                    val topY = 8f
                    val bottomY = size.height - 8f
                    val midY = (topY + bottomY) / 2f

                    val lineColor = colors.glacierBlue
                    val gridColor = colors.bottomBarBorder
                    val bgColor = colors.canvasBackground
                    val scrubColor = colors.primaryText
                    val dotOuterRadius = 4.dp.toPx()
                    val dotInnerRadius = 1.6.dp.toPx()
                    val scrubRingRadius = 6.dp.toPx()
                    val lineStroke = Stroke(
                        width = 2.5.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    )

                    if (samples.isEmpty()) {
                        onDrawBehind {
                            listOf(topY, midY, bottomY).forEach { y ->
                                drawLine(
                                    color = gridColor,
                                    start = Offset(0f, y),
                                    end = Offset(size.width, y),
                                    strokeWidth = gridStrokePx,
                                    pathEffect = dashEffect,
                                )
                            }
                        }
                    } else {
                        val chartHeight = bottomY - topY
                        val points = if (samples.size == 1) {
                            val y = bottomY - ((samples[0].watts / peak).toFloat().coerceIn(0f, 1f) * chartHeight)
                            listOf(Offset(0f, y), Offset(size.width, y))
                        } else {
                            List(samples.size) { idx ->
                                val frac = ((samples[idx].timestampUtcMs - startTs).toFloat() / spanMs).coerceIn(0f, 1f)
                                val x = frac * size.width
                                val y = bottomY - ((samples[idx].watts / peak).toFloat().coerceIn(0f, 1f) * chartHeight)
                                Offset(x, y)
                            }
                        }

                        // Break segments across telemetry gaps > 6 seconds instead of drawing false ramps.
                        val segments = mutableListOf<List<Offset>>()
                        var currentSeg = mutableListOf(points.first())
                        for (i in 1 until points.size) {
                            val gapMs = if (samples.size > 1) {
                                samples[i].timestampUtcMs - samples[i - 1].timestampUtcMs
                            } else {
                                0L
                            }
                            if (gapMs > 6_000L) {
                                segments += currentSeg
                                currentSeg = mutableListOf(points[i])
                            } else {
                                currentSeg += points[i]
                            }
                        }
                        segments += currentSeg

                        val linePath = Path()
                        val fillPath = Path()
                        for (seg in segments) {
                            if (seg.size == 1) {
                                val pt = seg.first()
                                linePath.moveTo(pt.x - 1f, pt.y)
                                linePath.lineTo(pt.x + 1f, pt.y)
                            } else {
                                val segLine = Path().apply {
                                    moveTo(seg.first().x, seg.first().y)
                                    for (j in 1 until seg.size) {
                                        val prev = seg[j - 1]
                                        val curr = seg[j]
                                        val ctrlX = (prev.x + curr.x) / 2f
                                        cubicTo(ctrlX, prev.y, ctrlX, curr.y, curr.x, curr.y)
                                    }
                                }
                                linePath.addPath(segLine)
                                val segFill = Path().apply {
                                    addPath(segLine)
                                    lineTo(seg.last().x, bottomY)
                                    lineTo(seg.first().x, bottomY)
                                    close()
                                }
                                fillPath.addPath(segFill)
                            }
                        }

                        val fillBrush = Brush.verticalGradient(
                            colors = listOf(
                                lineColor.copy(alpha = colors.chartFillAlpha),
                                Color.Transparent,
                            ),
                            startY = topY,
                            endY = bottomY,
                        )
                        val lastPoint = points.last()

                        onDrawBehind {
                            listOf(topY, midY, bottomY).forEach { y ->
                                drawLine(
                                    color = gridColor,
                                    start = Offset(0f, y),
                                    end = Offset(size.width, y),
                                    strokeWidth = gridStrokePx,
                                    pathEffect = dashEffect,
                                )
                            }
                            drawPath(path = fillPath, brush = fillBrush)
                            drawPath(path = linePath, color = lineColor, style = lineStroke)

                            val safeIdx = scrubIndex?.takeIf { it in samples.indices }
                            if (safeIdx != null) {
                                val scrubPt = if (samples.size == 1) points[0] else points[safeIdx]
                                drawLine(
                                    color = scrubColor.copy(alpha = 0.45f),
                                    start = Offset(scrubPt.x, topY),
                                    end = Offset(scrubPt.x, bottomY),
                                    strokeWidth = 1.2.dp.toPx(),
                                    pathEffect = dashEffect,
                                )
                                drawCircle(color = lineColor, radius = scrubRingRadius, center = scrubPt)
                                drawCircle(color = bgColor, radius = dotInnerRadius, center = scrubPt)
                            } else {
                                haloRadiusState?.let { state ->
                                    drawCircle(
                                        color = lineColor.copy(alpha = 0.28f),
                                        radius = state.value,
                                        center = lastPoint,
                                    )
                                }
                                drawCircle(color = lineColor, radius = dotOuterRadius, center = lastPoint)
                                drawCircle(color = bgColor, radius = dotInnerRadius, center = lastPoint)
                            }
                        }
                    }
                },
        )
    }
}
