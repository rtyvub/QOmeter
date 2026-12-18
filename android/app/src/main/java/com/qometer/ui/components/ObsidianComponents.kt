package com.qometer.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qometer.R
import com.qometer.ui.theme.ObsidianStyles
import com.qometer.ui.theme.QOTheme

data class HelpTopic(
    val title: String,
    val summary: String,
    val example: String,
)

@Composable
fun ObsidianCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 18.dp,
    containerColor: Color = QOTheme.colors.elevatedSurface,
    borderColor: Color = QOTheme.colors.hairlineBorder,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(cornerRadius),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            content = content,
        )
    }
}

@Composable
fun SectionCaption(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = QOTheme.colors.mutedLabel,
) {
    Text(
        text = text.uppercase(),
        style = ObsidianStyles.SectionCaption,
        color = color,
        modifier = modifier,
    )
}

@Composable
fun InfoIconButton(
    contentDescription: String,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(48.dp),
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_info),
            contentDescription = contentDescription,
            tint = QOTheme.colors.mutedLabel,
            modifier = Modifier.size(16.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContextualHelpSheet(
    topic: HelpTopic,
    onDismiss: () -> Unit,
) {
    val colors = QOTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.elevatedSurface,
        contentColor = colors.primaryText,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 6.dp)
                    .size(width = 36.dp, height = 4.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = colors.hairlineBorder,
                    modifier = Modifier.matchParentSize(),
                ) {}
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            Text(
                text = topic.title,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.primaryText,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = topic.summary,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = colors.secondaryText,
            )
            Spacer(Modifier.height(12.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.secondarySurface,
                border = BorderStroke(1.dp, colors.hairlineBorder),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = topic.example,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = colors.primaryText,
                    modifier = Modifier.padding(12.dp),
                )
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

@Composable
fun obsidianFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = QOTheme.colors.glacierBlue,
    unfocusedBorderColor = QOTheme.colors.hairlineBorder,
    focusedLabelColor = QOTheme.colors.glacierBlue,
    unfocusedLabelColor = QOTheme.colors.secondaryText,
    focusedTextColor = QOTheme.colors.primaryText,
    unfocusedTextColor = QOTheme.colors.primaryText,
    cursorColor = QOTheme.colors.glacierBlue,
    focusedContainerColor = QOTheme.colors.secondarySurface.copy(alpha = if (QOTheme.colors.isDark) 0.45f else 0.70f),
    unfocusedContainerColor = QOTheme.colors.secondarySurface.copy(alpha = if (QOTheme.colors.isDark) 0.30f else 0.55f),
)
