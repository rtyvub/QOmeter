package com.qometer.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.core.content.ContextCompat
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qometer.ble.TransportConnectionState
import com.qometer.domain.SafetyConfig
import com.qometer.domain.SafetyRuntimeState
import com.qometer.ui.components.ContextualHelpSheet
import com.qometer.ui.components.HelpTopic
import com.qometer.ui.components.InfoIconButton
import com.qometer.ui.components.ObsidianCard
import com.qometer.ui.components.SectionCaption
import com.qometer.ui.components.obsidianFieldColors
import com.qometer.ui.theme.ObsidianStyles
import com.qometer.ui.theme.QOTheme
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.roundToInt

private data class IdleProfile(val label: String, val armW: Double, val idleW: Double, val mins: Int)

@Composable
fun SafetyScreen(
    safety: SafetyConfig,
    runtimeState: SafetyRuntimeState,
    connectionState: TransportConnectionState,
    isMonitorServiceRunning: Boolean = false,
    onToggleBackgroundMonitoring: (Boolean) -> Unit,
    onUpdateSafety: ((SafetyConfig) -> SafetyConfig) -> Unit,
    onStartCountdown: (Int) -> Unit,
    onCancelCountdown: () -> Unit,
    onClearTripAlert: () -> Unit,
) {
    val colors = QOTheme.colors
    val context = LocalContext.current
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var activeHelp by remember { mutableStateOf<HelpTopic?>(null) }
    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ ->
        // Continuous monitoring runs cleanly even if notifications remain disabled.
    }

    LaunchedEffect(safety.countdownEndUtcMs) {
        while (safety.countdownEndUtcMs != null) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    activeHelp?.let { topic ->
        ContextualHelpSheet(topic = topic, onDismiss = { activeHelp = null })
    }

    val isConnected = connectionState is TransportConnectionState.Connected

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "Safety & Cutoff Rules",
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.primaryText,
            modifier = Modifier.padding(vertical = 4.dp),
        )

        runtimeState.lastTripMessage?.let { tripMsg ->
            ObsidianCard(
                containerColor = colors.coralRose.copy(alpha = 0.14f),
                borderColor = colors.coralRose.copy(alpha = 0.7f),
                contentPadding = PaddingValues(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = tripMsg,
                        color = colors.primaryText,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onClearTripAlert) {
                        Text("Dismiss", color = colors.coralRose)
                    }
                }
            }
        }

        // 1. Continuous Home Monitoring (Foreground Service)
        ObsidianCard(cornerRadius = 20.dp) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Column(modifier = Modifier.weight(1f, fill = false)) {
                        Text(
                            text = "Continuous Home Monitoring",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.primaryText,
                        )
                    }
                    InfoIconButton(
                        contentDescription = "Continuous Home Monitoring info",
                        onClick = {
                            activeHelp = HelpTopic(
                                title = "Continuous Home Monitoring",
                                summary = "Keeps a low-power Bluetooth foreground service running while your phone is at home so logging and safety shutoffs work with the screen off.",
                                example = "Protections pause automatically whenever your phone leaves Bluetooth range (~10 m).",
                            )
                        },
                    )
                }
                Switch(
                    checked = safety.backgroundMonitoringEnabled,
                    onCheckedChange = { enabled ->
                        if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            val hasNotif = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.POST_NOTIFICATIONS,
                            ) == PackageManager.PERMISSION_GRANTED
                            if (!hasNotif) {
                                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        }
                        onToggleBackgroundMonitoring(enabled)
                    },
                    colors = qoSwitchColors(),
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val badgeActive = safety.backgroundMonitoringEnabled && isMonitorServiceRunning && isConnected
                val serviceReadyWaiting = safety.backgroundMonitoringEnabled && isMonitorServiceRunning && !isConnected
                Surface(
                    shape = CircleShape,
                    color = colors.secondarySurface,
                    border = BorderStroke(1.dp, colors.hairlineBorder),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        badgeActive -> colors.emerald
                                        safety.backgroundMonitoringEnabled -> colors.amber
                                        else -> colors.coolZinc
                                    }
                                ),
                        )
                        Text(
                            text = when {
                                badgeActive -> "Active"
                                serviceReadyWaiting -> "Service On • Waiting BLE"
                                safety.backgroundMonitoringEnabled -> "Starting Service..."
                                else -> "Paused"
                            },
                            fontSize = 11.sp,
                            color = if (badgeActive) colors.emerald else colors.secondaryText,
                        )
                    }
                }
                Text(
                    text = "Requires phone within Bluetooth range",
                    fontSize = 12.sp,
                    color = colors.secondaryText,
                )
            }
        }

        // 2. Overload Protection
        ObsidianCard(cornerRadius = 20.dp) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Column(modifier = Modifier.weight(1f, fill = false)) {
                        SectionCaption("OVERLOAD PROTECTION")
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = String.format(
                                Locale.US,
                                "%d W  •  %ds grace window",
                                safety.overloadLimitWatts.toInt(),
                                safety.overloadGraceSeconds,
                            ),
                            style = ObsidianStyles.TabularBody,
                            color = colors.primaryText,
                        )
                    }
                    InfoIconButton(
                        contentDescription = "Overload Protection info",
                        onClick = {
                            activeHelp = HelpTopic(
                                title = "Overload Protection",
                                summary = "Automatically cuts relay OFF if sustained wattage exceeds your safe limit for the grace window.",
                                example = "Example: 1800 W with a 3s grace window blocks sustained overload from heavy heaters while ignoring brief motor startup spikes.",
                            )
                        },
                    )
                }
                Switch(
                    checked = safety.overloadEnabled,
                    onCheckedChange = { enabled ->
                        onUpdateSafety { it.copy(overloadEnabled = enabled) }
                    },
                    colors = qoSwitchColors(),
                )
            }

            Spacer(Modifier.height(10.dp))

            Slider(
                value = safety.overloadLimitWatts.toFloat().coerceIn(300f, 2400f),
                onValueChange = { valW ->
                    val rounded = (valW / 50f).roundToInt() * 50.0
                    onUpdateSafety { it.copy(overloadLimitWatts = rounded) }
                },
                valueRange = 300f..2400f,
                colors = SliderDefaults.colors(
                    thumbColor = colors.glacierBlue,
                    activeTrackColor = colors.glacierBlue,
                    inactiveTrackColor = colors.secondarySurface,
                ),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(1000, 1500, 1800, 2200).forEach { watts ->
                    QuickPill(
                        label = "${watts}W",
                        selected = safety.overloadLimitWatts.toInt() == watts,
                        onClick = { onUpdateSafety { it.copy(overloadLimitWatts = watts.toDouble()) } },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            Text("Inrush grace window", fontSize = 12.sp, color = colors.secondaryText)
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(1, 3, 5, 10).forEach { sec ->
                    QuickPill(
                        label = "${sec}s",
                        selected = safety.overloadGraceSeconds == sec,
                        onClick = { onUpdateSafety { it.copy(overloadGraceSeconds = sec) } },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // 3. Idle / Full-Charge Cutoff
        var armInput by remember {
            mutableStateOf(safety.idleArmAboveWatts.toInt().toString())
        }
        var idleBelowInput by remember {
            mutableStateOf(safety.idleBelowWatts.toInt().toString())
        }
        var idleMinsInput by remember {
            mutableStateOf(safety.idleDurationMinutes.toString())
        }
        LaunchedEffect(safety.idleArmAboveWatts) {
            if (armInput.toDoubleOrNull() != safety.idleArmAboveWatts) {
                armInput = safety.idleArmAboveWatts.toInt().toString()
            }
        }
        LaunchedEffect(safety.idleBelowWatts) {
            if (idleBelowInput.toDoubleOrNull() != safety.idleBelowWatts) {
                idleBelowInput = safety.idleBelowWatts.toInt().toString()
            }
        }
        LaunchedEffect(safety.idleDurationMinutes) {
            if (idleMinsInput.toIntOrNull() != safety.idleDurationMinutes) {
                idleMinsInput = safety.idleDurationMinutes.toString()
            }
        }

        ObsidianCard(cornerRadius = 20.dp) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Column(modifier = Modifier.weight(1f, fill = false)) {
                        SectionCaption("IDLE / FULL-CHARGE CUTOFF")
                        Spacer(Modifier.height(4.dp))
                        val statusDesc = when {
                            !safety.idleCutoffEnabled -> "Disabled"
                            runtimeState.idleCountdownSecondsRemaining != null -> {
                                val s = runtimeState.idleCountdownSecondsRemaining
                                val prefix = if (safety.idleNotifyOnly) "Cycle alert in" else "Cutting off in"
                                String.format(Locale.US, "%s %02d:%02d", prefix, s / 60, s % 60)
                            }
                            runtimeState.idleArmed -> if (safety.idleNotifyOnly) "Armed (alert only)" else "Armed (waiting for idle)"
                            else -> "Waiting for >${safety.idleArmAboveWatts.toInt()}W load"
                        }
                        Text(statusDesc, style = ObsidianStyles.TabularBody, color = colors.primaryText)
                    }
                    InfoIconButton(
                        contentDescription = "Idle Cutoff info",
                        onClick = {
                            activeHelp = HelpTopic(
                                title = "Idle / Full-Charge Cutoff",
                                summary = "Arms only after power rises above 'Arm > W', then cuts OFF or notifies you once draw stays below 'Idle < W' for your chosen minutes.",
                                example = "Example: Tap 'Laptop' or enable 'Notify Only' to ping you when a washer, power bank, or laptop finishes without cutting power.",
                            )
                        },
                    )
                }
                Switch(
                    checked = safety.idleCutoffEnabled,
                    onCheckedChange = { enabled ->
                        onUpdateSafety { it.copy(idleCutoffEnabled = enabled) }
                    },
                    colors = qoSwitchColors(),
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val profiles = listOf(
                    IdleProfile("Phone", 10.0, 4.0, 5),
                    IdleProfile("Laptop", 20.0, 8.0, 10),
                    IdleProfile("PC", 30.0, 12.0, 5),
                )
                profiles.forEach { prof ->
                    val matched = safety.idleArmAboveWatts.toInt() == prof.armW.toInt() &&
                        safety.idleBelowWatts.toInt() == prof.idleW.toInt() &&
                        safety.idleDurationMinutes == prof.mins
                    QuickPill(
                        label = prof.label,
                        selected = matched,
                        onClick = {
                            onUpdateSafety {
                                it.copy(
                                    idleCutoffEnabled = true,
                                    idleArmAboveWatts = prof.armW,
                                    idleBelowWatts = prof.idleW,
                                    idleDurationMinutes = prof.mins,
                                )
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QuickPill(
                    label = "Cut Power OFF",
                    selected = !safety.idleNotifyOnly,
                    onClick = { onUpdateSafety { it.copy(idleNotifyOnly = false) } },
                    modifier = Modifier.weight(1f),
                )
                QuickPill(
                    label = "Notify Only",
                    selected = safety.idleNotifyOnly,
                    onClick = { onUpdateSafety { it.copy(idleNotifyOnly = true) } },
                    modifier = Modifier.weight(1f),
                )
            }

            val parsedArm = armInput.toDoubleOrNull()
            val parsedBelow = idleBelowInput.toDoubleOrNull()
            val thresholdOrderValid = parsedArm != null && parsedBelow != null &&
                parsedArm >= 1.0 && parsedBelow >= 0.0 && parsedBelow < parsedArm

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = armInput,
                    onValueChange = { v ->
                        armInput = v
                        val newArm = v.toDoubleOrNull()
                        val curBelow = idleBelowInput.toDoubleOrNull() ?: safety.idleBelowWatts
                        if (newArm != null && newArm >= 1.0 && curBelow >= 0.0 && curBelow < newArm) {
                            onUpdateSafety { it.copy(idleArmAboveWatts = newArm, idleBelowWatts = curBelow) }
                        }
                    },
                    isError = parsedArm == null || (parsedBelow != null && parsedBelow >= parsedArm),
                    label = { Text("Arm > W", fontSize = 11.sp) },
                    textStyle = ObsidianStyles.TabularBody,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    colors = obsidianFieldColors(),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = idleBelowInput,
                    onValueChange = { v ->
                        idleBelowInput = v
                        val newBelow = v.toDoubleOrNull()
                        val curArm = armInput.toDoubleOrNull() ?: safety.idleArmAboveWatts
                        if (newBelow != null && newBelow >= 0.0 && curArm >= 1.0 && newBelow < curArm) {
                            onUpdateSafety { it.copy(idleBelowWatts = newBelow, idleArmAboveWatts = curArm) }
                        }
                    },
                    isError = parsedBelow == null || (parsedArm != null && parsedBelow >= parsedArm),
                    label = { Text("Idle < W", fontSize = 11.sp) },
                    textStyle = ObsidianStyles.TabularBody,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    colors = obsidianFieldColors(),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = idleMinsInput,
                    onValueChange = { v ->
                        idleMinsInput = v
                        v.toIntOrNull()?.takeIf { it >= 1 }?.let { m ->
                            onUpdateSafety { it.copy(idleDurationMinutes = m) }
                        }
                    },
                    label = { Text("Mins", fontSize = 11.sp) },
                    textStyle = ObsidianStyles.TabularBody,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    colors = obsidianFieldColors(),
                    modifier = Modifier.weight(1f),
                )
            }
            if (!thresholdOrderValid) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Idle < W must be strictly lower than Arm > W to arm and trigger properly.",
                    fontSize = 11.sp,
                    color = colors.coralRose,
                )
            }
        }

        // 4. Countdown Timer & Daily Caps (with Haptic Scroll Wheel)
        var wheelMinutes by remember { mutableIntStateOf(45) }
        var kwhCapInput by remember {
            mutableStateOf(safety.dailyKwhCap?.toString() ?: "")
        }
        var inrCapInput by remember {
            mutableStateOf(safety.dailyInrCap?.toString() ?: "")
        }
        LaunchedEffect(safety.dailyKwhCap) {
            val target = safety.dailyKwhCap
            if (target != null && kwhCapInput.toDoubleOrNull() != target) {
                kwhCapInput = target.toString()
            } else if (target == null && kwhCapInput.toDoubleOrNull() != null) {
                kwhCapInput = ""
            }
        }
        LaunchedEffect(safety.dailyInrCap) {
            val target = safety.dailyInrCap
            if (target != null && inrCapInput.toDoubleOrNull() != target) {
                inrCapInput = target.toString()
            } else if (target == null && inrCapInput.toDoubleOrNull() != null) {
                inrCapInput = ""
            }
        }

        ObsidianCard(cornerRadius = 20.dp) {
            SectionCaption("COUNTDOWN TIMER & DAILY CAPS")
            Spacer(Modifier.height(8.dp))

            val remainingSec = safety.countdownEndUtcMs?.let { ((it - nowMs) / 1000L).coerceAtLeast(0L) }
            if (remainingSec != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = String.format(
                            Locale.US,
                            "Auto-OFF in %02d:%02d:%02d",
                            remainingSec / 3600,
                            (remainingSec % 3600) / 60,
                            remainingSec % 60,
                        ),
                        style = ObsidianStyles.BentoValue,
                        color = colors.amber,
                    )
                    TextButton(onClick = onCancelCountdown) {
                        Text("Cancel", color = colors.coralRose)
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(15 to "15m", 30 to "30m", 60 to "1h", 120 to "2h").forEach { (mins, label) ->
                    QuickPill(
                        label = label,
                        selected = false,
                        onClick = { onStartCountdown(mins) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val dialFormatted = if (wheelMinutes >= 60) {
                    val h = wheelMinutes / 60
                    val m = wheelMinutes % 60
                    if (m == 0) "${h}h" else "${h}h ${m}m"
                } else {
                    "${wheelMinutes}m"
                }
                Text(
                    text = "Timer Wheel: $dialFormatted",
                    style = ObsidianStyles.TabularBody,
                    color = colors.primaryText,
                )
                Button(
                    onClick = { onStartCountdown(wheelMinutes) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.secondarySurface,
                        contentColor = colors.glacierBlue,
                    ),
                    border = BorderStroke(1.dp, colors.glacierBlue.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text("Start $dialFormatted", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.glacierBlue)
                }
            }
            Spacer(Modifier.height(8.dp))
            HapticTimerWheel(
                minutes = wheelMinutes,
                onMinutesChange = { wheelMinutes = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            )

            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = kwhCapInput,
                    onValueChange = { v ->
                        kwhCapInput = v
                        onUpdateSafety { it.copy(dailyKwhCap = v.toDoubleOrNull()?.takeIf { cap -> cap > 0.0 }) }
                    },
                    label = { Text("Daily kWh Cap", fontSize = 11.sp) },
                    placeholder = { Text("Off") },
                    textStyle = ObsidianStyles.TabularBody,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    colors = obsidianFieldColors(),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = inrCapInput,
                    onValueChange = { v ->
                        inrCapInput = v
                        onUpdateSafety { it.copy(dailyInrCap = v.toDoubleOrNull()?.takeIf { cap -> cap > 0.0 }) }
                    },
                    label = { Text("Daily ₹ Cap", fontSize = 11.sp) },
                    placeholder = { Text("Off") },
                    textStyle = ObsidianStyles.TabularBody,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    colors = obsidianFieldColors(),
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun HapticTimerWheel(
    minutes: Int,
    onMinutesChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = QOTheme.colors
    val haptic = LocalHapticFeedback.current
    var dragAccumPx by remember { mutableFloatStateOf(0f) }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(colors.secondarySurface)
            .border(1.dp, colors.hairlineBorder, RoundedCornerShape(12.dp))
            .pointerInput(minutes) {
                val pxPerStep = 14.dp.toPx()
                detectHorizontalDragGestures(
                    onDragStart = { dragAccumPx = 0f },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        dragAccumPx -= dragAmount
                        val stepDelta = (dragAccumPx / pxPerStep).toInt()
                        if (stepDelta != 0) {
                            dragAccumPx -= stepDelta * pxPerStep
                            val updated = (minutes + stepDelta * 5).coerceIn(5, 240)
                            if (updated != minutes) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onMinutesChange(updated)
                            }
                        }
                    },
                )
            }
            .drawWithCache {
                val stepPx = 14.dp.toPx()
                val minorTickColor = colors.mutedLabel.copy(alpha = 0.45f)
                val majorTickColor = colors.secondaryText.copy(alpha = 0.85f)
                val accentColor = colors.glacierBlue
                val centerX = size.width / 2f
                val centerY = size.height / 2f
                val selectedStep = minutes / 5

                onDrawBehind {
                    val visibleHalfSteps = (size.width / 2f / stepPx).toInt() + 2
                    for (offsetStep in -visibleHalfSteps..visibleHalfSteps) {
                        val stepVal = selectedStep + offsetStep
                        if (stepVal !in 1..48) continue
                        val x = centerX + offsetStep * stepPx
                        val isMajor = stepVal % 6 == 0 // Every 30 minutes
                        val tickH = if (isMajor) 20.dp.toPx() else 11.dp.toPx()
                        drawLine(
                            color = if (isMajor) majorTickColor else minorTickColor,
                            start = Offset(x, centerY - tickH / 2f),
                            end = Offset(x, centerY + tickH / 2f),
                            strokeWidth = if (isMajor) 2.dp.toPx() else 1.2.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                    drawLine(
                        color = accentColor,
                        start = Offset(centerX, 6.dp.toPx()),
                        end = Offset(centerX, size.height - 6.dp.toPx()),
                        strokeWidth = 2.6.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
            },
    )
}

@Composable
private fun QuickPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = QOTheme.colors
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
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
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
    ) {
        Text(
            text = label,
            style = ObsidianStyles.TabularSmall,
            color = if (selected) colors.glacierBlue else colors.primaryText,
        )
    }
}

@Composable
private fun qoSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = QOTheme.colors.onAccentButton,
    checkedTrackColor = QOTheme.colors.emerald,
    uncheckedThumbColor = QOTheme.colors.secondaryText,
    uncheckedTrackColor = QOTheme.colors.secondarySurface,
    uncheckedBorderColor = QOTheme.colors.hairlineBorder,
)
