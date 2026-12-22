package com.qometer.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qometer.R
import com.qometer.data.db.PlugEventEntity
import com.qometer.domain.TariffCalculator
import com.qometer.ui.components.ObsidianCard
import com.qometer.ui.components.SectionCaption
import com.qometer.ui.theme.ObsidianStyles
import com.qometer.ui.theme.QOTheme
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max

private data class ChartBar(
    val label: String,
    val kwh: Double,
)

@Composable
fun HistoryScreen(
    uiState: HistoryUiState,
    onSelectRange: (HistoryRange) -> Unit,
    onExportCsvToUri: (android.net.Uri) -> Unit,
    onClearExportMessage: () -> Unit = {},
) {
    val colors = QOTheme.colors
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) {
            onExportCsvToUri(uri)
        }
    }

    val bars: List<ChartBar> = when (uiState.range) {
        HistoryRange.DAY -> {
            val byHour = uiState.todayHours.associateBy {
                Instant.ofEpochMilli(it.hourStartUtcMs)
                    .atZone(ZoneId.systemDefault())
                    .hour
            }
            (0..23).map { h ->
                ChartBar(
                    label = String.format(Locale.US, "%02d", h),
                    kwh = (byHour[h]?.totalWh ?: 0.0) / 1000.0,
                )
            }
        }

        HistoryRange.WEEK -> {
            val byDay = uiState.weekDays.associateBy { it.dayKey }
            val today = LocalDate.now()
            (6 downTo 0).map { offset ->
                val d = today.minusDays(offset.toLong())
                val key = d.format(DateTimeFormatter.ISO_LOCAL_DATE)
                ChartBar(
                    label = d.dayOfWeek.name.take(3),
                    kwh = (byDay[key]?.totalWh ?: 0.0) / 1000.0,
                )
            }
        }

        HistoryRange.MONTH -> {
            val byDay = uiState.monthDays.associateBy { it.dayKey }
            val today = LocalDate.now()
            (29 downTo 0).map { offset ->
                val d = today.minusDays(offset.toLong())
                val key = d.format(DateTimeFormatter.ISO_LOCAL_DATE)
                ChartBar(
                    label = d.dayOfMonth.toString(),
                    kwh = (byDay[key]?.totalWh ?: 0.0) / 1000.0,
                )
            }
        }
    }

    val periodKwh = bars.sumOf { it.kwh }
    val periodCost = when (uiState.range) {
        HistoryRange.DAY -> uiState.todayCostInr
        HistoryRange.WEEK -> {
            val today = LocalDate.now()
            val todayKey = today.format(DateTimeFormatter.ISO_LOCAL_DATE)
            val byDay = uiState.weekDays.associateBy { it.dayKey }
            (6 downTo 0).sumOf { offset ->
                val key = today.minusDays(offset.toLong()).format(DateTimeFormatter.ISO_LOCAL_DATE)
                if (key == todayKey) uiState.todayCostInr else (byDay[key]?.costInr ?: 0.0)
            }
        }
        HistoryRange.MONTH -> {
            val today = LocalDate.now()
            val todayKey = today.format(DateTimeFormatter.ISO_LOCAL_DATE)
            val byDay = uiState.monthDays.associateBy { it.dayKey }
            (29 downTo 0).sumOf { offset ->
                val key = today.minusDays(offset.toLong()).format(DateTimeFormatter.ISO_LOCAL_DATE)
                if (key == todayKey) uiState.todayCostInr else (byDay[key]?.costInr ?: 0.0)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "History",
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.primaryText,
            )
            Button(
                onClick = {
                    val fileName = "qometer_${LocalDate.now()}.csv"
                    exportLauncher.launch(fileName)
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.secondarySurface,
                    contentColor = colors.glacierBlue,
                ),
                border = BorderStroke(1.dp, colors.hairlineBorder),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Icon(painterResource(R.drawable.ic_download), contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Export CSV", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = colors.glacierBlue)
            }
        }

        uiState.exportMessage?.let { msg ->
            ObsidianCard(
                containerColor = colors.secondarySurface,
                borderColor = colors.glacierBlue.copy(alpha = 0.5f),
                contentPadding = PaddingValues(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(msg, fontSize = 13.sp, color = colors.primaryText, modifier = Modifier.weight(1f))
                    androidx.compose.material3.TextButton(onClick = onClearExportMessage) {
                        Text("Dismiss", fontSize = 12.sp, color = colors.glacierBlue)
                    }
                }
            }
        }

        // Day / Week / Month Segmented Pill Toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.secondarySurface)
                .border(1.dp, colors.hairlineBorder, RoundedCornerShape(12.dp))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            HistoryRange.entries.forEach { range ->
                val selected = range == uiState.range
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
                        .clickable { onSelectRange(range) }
                        .padding(vertical = 8.dp),
                ) {
                    Text(
                        text = range.label,
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) colors.glacierBlue else colors.secondaryText,
                    )
                }
            }
        }

        // Bar Chart Card
        ObsidianCard(cornerRadius = 20.dp) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionCaption("${uiState.range.label} CONSUMPTION")
                Text(
                    text = String.format(Locale.US, "%.3f kWh  •  ₹%.2f", periodKwh, periodCost),
                    style = ObsidianStyles.TabularSmall,
                    color = colors.primaryText,
                )
            }
            Spacer(Modifier.height(14.dp))
            HistoryBarChart(
                bars = bars,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(155.dp),
            )
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 42.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = bars.firstOrNull()?.label ?: "",
                    style = ObsidianStyles.TabularSmall.copy(fontSize = 10.sp),
                    color = colors.mutedLabel,
                )
                Text(
                    text = bars.getOrNull(bars.size / 2)?.label ?: "",
                    style = ObsidianStyles.TabularSmall.copy(fontSize = 10.sp),
                    color = colors.mutedLabel,
                )
                Text(
                    text = bars.lastOrNull()?.label ?: "",
                    style = ObsidianStyles.TabularSmall.copy(fontSize = 10.sp),
                    color = colors.mutedLabel,
                )
            }
        }

        // All-Time Records & Today's Grid Voltage Strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            RecordMiniTile(
                caption = "PEAK EVER",
                value = if (uiState.allTimePeakWatts > 0.0) {
                    String.format(Locale.US, "%.1f W", uiState.allTimePeakWatts)
                } else {
                    "— W"
                },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
            RecordMiniTile(
                caption = "STREAK",
                value = "${uiState.streakDays}d",
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
            RecordMiniTile(
                caption = "TODAY GRID",
                value = if (uiState.todayMinVoltage != null && uiState.todayMaxVoltage != null) {
                    String.format(Locale.US, "%.0f–%.0f V", uiState.todayMinVoltage, uiState.todayMaxVoltage)
                } else {
                    "— V"
                },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
        }

        // Slab-wise ₹ Cost Breakdown Card
        ObsidianCard(cornerRadius = 20.dp) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionCaption("CYCLE SLAB BREAKDOWN")
                Text(
                    text = String.format(Locale.US, "%.3f kWh", uiState.cycleKwh),
                    style = ObsidianStyles.TabularSmall,
                    color = colors.glacierBlue,
                )
            }
            Spacer(Modifier.height(10.dp))

            if (uiState.slabBreakdown.isEmpty()) {
                Text(
                    text = "No cycle energy logged yet. Readings appear here as the plug accumulates Wh.",
                    fontSize = 13.sp,
                    color = colors.secondaryText,
                )
            } else {
                uiState.slabBreakdown.forEach { row ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${row.label} (${String.format(Locale.US, "%.3f", row.kwhInSlab)} @ ₹${String.format(Locale.US, "%.2f", row.ratePerKwhInr)})",
                            style = ObsidianStyles.TabularSmall,
                            color = colors.secondaryText,
                        )
                        Text(
                            text = String.format(Locale.US, "₹%.2f", row.amountInr),
                            style = ObsidianStyles.TabularBody,
                            color = colors.primaryText,
                        )
                    }
                }

                val preDuty = uiState.slabBreakdown.sumOf { it.amountInr }
                val dutyAmount = preDuty * (uiState.tariffConfig.electricityDutyPercent / 100.0)
                val fixed = TariffCalculator.monthlyFixedChargeInr(uiState.tariffConfig)
                HorizontalDivider(
                    color = colors.hairlineBorder,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = String.format(Locale.US, "Electricity Duty (%.1f%%)", uiState.tariffConfig.electricityDutyPercent),
                        style = ObsidianStyles.TabularSmall,
                        color = colors.secondaryText,
                    )
                    Text(
                        text = String.format(Locale.US, "₹%.2f", dutyAmount),
                        style = ObsidianStyles.TabularSmall,
                        color = colors.primaryText,
                    )
                }
                if (fixed > 0.0) {
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = String.format(
                                Locale.US,
                                "Fixed Charge (%.1f kW)",
                                uiState.tariffConfig.contractedKw,
                            ),
                            style = ObsidianStyles.TabularSmall,
                            color = colors.secondaryText,
                        )
                        Text(
                            text = String.format(Locale.US, "₹%.2f", fixed),
                            style = ObsidianStyles.TabularSmall,
                            color = colors.primaryText,
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Total Cycle Bill", fontWeight = FontWeight.SemiBold, color = colors.primaryText)
                    Text(
                        text = String.format(Locale.US, "₹%.2f", preDuty + dutyAmount + fixed),
                        style = ObsidianStyles.TabularBody.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.emerald,
                    )
                }
            }
        }

        // Recent Events / Trips List
        ObsidianCard(cornerRadius = 20.dp) {
            SectionCaption("RECENT EVENTS & TRIPS")
            Spacer(Modifier.height(10.dp))

            if (uiState.recentEvents.isEmpty()) {
                Text(
                    text = "No plug events recorded yet.",
                    fontSize = 13.sp,
                    color = colors.secondaryText,
                )
            } else {
                uiState.recentEvents.forEachIndexed { idx, ev ->
                    EventRow(event = ev)
                    if (idx < uiState.recentEvents.lastIndex) {
                        HorizontalDivider(
                            color = colors.hairlineBorder,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryBarChart(
    bars: List<ChartBar>,
    modifier: Modifier = Modifier,
) {
    val colors = QOTheme.colors
    val maxKwh = max(0.05, (bars.maxOfOrNull { it.kwh } ?: 0.05) * 1.15)
    val midKwh = maxKwh / 2.0

    Row(modifier = modifier) {
        Column(
            modifier = Modifier
                .width(42.dp)
                .height(155.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = String.format(Locale.US, "%.2f", maxKwh),
                style = ObsidianStyles.TabularSmall.copy(fontSize = 10.sp),
                color = colors.mutedLabel,
            )
            Text(
                text = String.format(Locale.US, "%.2f", midKwh),
                style = ObsidianStyles.TabularSmall.copy(fontSize = 10.sp),
                color = colors.mutedLabel,
            )
            Text(
                text = "0.00",
                style = ObsidianStyles.TabularSmall.copy(fontSize = 10.sp),
                color = colors.mutedLabel,
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .height(155.dp)
                .drawWithCache {
                    val dashEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
                    val gridStrokePx = 1.dp.toPx()
                    val gridColor = colors.bottomBarBorder
                    val barColor = colors.glacierBlue
                    val topY = 8f
                    val bottomY = size.height - 6f
                    val midY = (topY + bottomY) / 2f
                    val barRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                    val minBarPx = 3.dp.toPx()

                    val barRects = if (bars.isEmpty()) {
                        emptyList()
                    } else {
                        val slotW = size.width / bars.size.toFloat()
                        val barW = (slotW * 0.62f).coerceAtLeast(minBarPx)
                        val chartH = bottomY - topY
                        bars.mapIndexedNotNull { idx, bar ->
                            val frac = (bar.kwh / maxKwh).toFloat().coerceIn(0f, 1f)
                            val barH = max(if (bar.kwh > 0.0) minBarPx else 0f, frac * chartH)
                            if (barH > 0f) {
                                val left = idx * slotW + (slotW - barW) / 2f
                                Offset(left, bottomY - barH) to Size(barW, barH)
                            } else {
                                null
                            }
                        }
                    }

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
                        barRects.forEach { (topLeft, barSize) ->
                            drawRoundRect(
                                color = barColor,
                                topLeft = topLeft,
                                size = barSize,
                                cornerRadius = barRadius,
                            )
                        }
                    }
                },
        )
    }
}

@Composable
private fun RecordMiniTile(
    caption: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    val colors = QOTheme.colors
    ObsidianCard(
        modifier = modifier,
        cornerRadius = 16.dp,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
    ) {
        SectionCaption(caption)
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
private fun EventRow(event: PlugEventEntity) {
    val colors = QOTheme.colors
    val dotColor = when (event.eventType) {
        "OVERLOAD_TRIP", "IDLE_TRIP", "CAP_TRIP" -> colors.coralRose
        "GAP_START", "TIMER_OFF" -> colors.amber
        "CYCLE_DONE" -> colors.glacierBlue
        "RELAY_ON", "PROVISIONED", "IMPORTED", "GAP_END" -> colors.emerald
        else -> colors.coolZinc
    }
    val formattedTime = DateTimeFormatter.ofPattern("dd MMM HH:mm:ss")
        .withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(event.timestampUtcMs))

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Spacer(Modifier.width(10.dp))
            Column {
                Text(
                    text = event.eventType,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.primaryText,
                )
                Text(
                    text = event.details,
                    fontSize = 12.sp,
                    color = colors.secondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = formattedTime,
            style = ObsidianStyles.TabularSmall.copy(fontSize = 11.sp),
            color = colors.mutedLabel,
        )
    }
}
