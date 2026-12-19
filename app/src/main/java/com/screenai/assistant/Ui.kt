package com.screenai.assistant

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Design tokens of the dark glass / cyber look. Every screen, card and overlay uses these. */
internal object Cyber {
    private val light: Boolean get() = Themes.isLight
    val Obsidian: Color get() = if (light) Color(0xFFF5F7FA) else Color(0xFF0B0D12)
    val Slate: Color get() = if (light) Color(0xFFFFFFFF) else Color(0xFF141821)
    val SlateHigh: Color get() = if (light) Color(0xFFEEF2F7) else Color(0xFF1B2130)
    val Border: Color get() = if (light) Color(0xFFE2E8F0) else Color(0xFF232A3B)
    val Cyan: Color get() = if (light) Color(0xFF0891B2) else Color(0xFF00E5FF)
    val Emerald: Color get() = if (light) Color(0xFF059669) else Color(0xFF00E676)
    val Amber: Color get() = if (light) Color(0xFFB45309) else Color(0xFFFFB300)
    val Crimson: Color get() = if (light) Color(0xFFDC2626) else Color(0xFFFF3D57)
    val TextHi: Color get() = if (light) Color(0xFF0F172A) else Color(0xFFF1F5F9)
    val TextLo: Color get() = if (light) Color(0xFF475569) else Color(0xFF8A94A8)
    /** Tinted error / warning surface. */
    val ErrorSurface: Color get() = if (light) Color(0xFFFEE2E2) else Color(0xFF2A1219)
}

private val CardShape = RoundedCornerShape(20.dp)

/** Elevated slate surface with a 1 dp border and 20 dp corners. */
internal fun Modifier.glassCard(): Modifier =
    this.clip(CardShape).background(Cyber.Slate).border(1.dp, Cyber.Border, CardShape)

/** Small rounded status pill with a coloured dot, e.g. "Cloud Gemini", "2.8 GB Free", "LOADED IN RAM". */
@Composable
internal fun StatusChip(text: String, color: Color = Cyber.Cyan, dot: Boolean = true, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (dot) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(6.dp))
        }
        Text(text, color = color, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Filled cyan button with dark text and a ripple. */
@Composable
internal fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = Cyber.Cyan) {
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = color, contentColor = Cyber.Obsidian,
            disabledContainerColor = Cyber.SlateHigh, disabledContentColor = Cyber.TextLo
        )
    ) { Text(text, fontWeight = FontWeight.Bold, fontSize = 14.sp) }
}

/** Quiet outlined button for secondary actions. */
@Composable
internal fun TonalButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = Cyber.Cyan) {
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, if (enabled) color.copy(alpha = 0.5f) else Cyber.Border),
        colors = ButtonDefaults.buttonColors(
            containerColor = Cyber.SlateHigh, contentColor = color,
            disabledContainerColor = Cyber.Slate, disabledContentColor = Cyber.TextLo
        )
    ) { Text(text, fontWeight = FontWeight.SemiBold, fontSize = 13.sp) }
}

/** Section title with a small cyan marker and an optional grey subtitle. */
@Composable
internal fun SectionHeader(title: String, subtitle: String? = null, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(width = 4.dp, height = 16.dp).clip(RoundedCornerShape(2.dp)).background(Cyber.Cyan))
            Spacer(Modifier.width(8.dp))
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Cyber.TextHi)
        }
        if (subtitle != null) Text(subtitle, fontSize = 12.sp, color = Cyber.TextLo, modifier = Modifier.padding(start = 12.dp, top = 2.dp))
    }
}

/** Glass card with an optional bold title, used on every screen. [tint] switches it to a warning style (crash reports, errors). */
@Composable
internal fun SectionCard(title: String?, tint: Color? = null, content: @Composable () -> Unit) {
    val border = if (tint != null) Cyber.Crimson.copy(alpha = 0.45f) else Cyber.Border
    Card(
        Modifier.fillMaxWidth(),
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = if (tint != null) Cyber.ErrorSurface else Cyber.Slate),
        border = BorderStroke(1.dp, border),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(Modifier.padding(18.dp)) {
            if (title != null) {
                Text(
                    title, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                    color = if (tint != null) Cyber.Crimson else Cyber.TextHi
                )
                Spacer(Modifier.height(8.dp))
            }
            content()
        }
    }
}

/** Dark glass app bar with a back arrow. */
@Composable
internal fun ScreenHeader(title: String, onBack: () -> Unit, trailing: @Composable RowScope.() -> Unit = {}) {
    Column(Modifier.fillMaxWidth().background(Cyber.Obsidian)) {
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onBack) { Text("←", color = Cyber.Cyan, fontSize = 22.sp) }
            Text(title, color = Cyber.TextHi, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            trailing()
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Brush.horizontalGradient(listOf(Cyber.Cyan.copy(alpha = 0.7f), Cyber.Border))))
    }
}

/** Small selectable pill used for options in Settings. */
@Composable
internal fun OptionChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        color = if (selected) Cyber.Obsidian else Cyber.TextHi,
        fontSize = 13.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) Violet else Cyber.SlateHigh)
            .border(1.dp, if (selected) Violet else Cyber.Border, RoundedCornerShape(50))
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 9.dp)
    )
}
