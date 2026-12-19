package com.screenai.assistant

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.screenai.assistant.local.StorageCleaner
import com.screenai.assistant.overlay.ArcStyle
import com.screenai.assistant.overlay.DeckTool

/** A selectable pill used by the Studio. */
@Composable
private fun Choice(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(14.dp))
            .background(if (selected) Cyber.Cyan.copy(alpha = 0.22f) else Cyber.SlateHigh)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) { Text(text, fontSize = 12.sp, color = if (selected) Cyber.Cyan else Cyber.TextHi, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal) }
}

@Composable
private fun ChoiceRow(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEachIndexed { i, label -> Choice(label, i == selected) { onSelect(i) } }
    }
}

@Composable
private fun Caption(text: String) {
    Text(text, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 14.dp))
}

/** Live mini-preview: a slice of screen edge with the spine and a miniature command deck in the chosen style. */
@Composable
private fun StudioPreview(texture: Int, spine: Int, scale: Float, opacity: Float, glow: Int) {
    Canvas(Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(16.dp)).background(Color(0xFF05070C))) {
        val w = size.width
        val h = size.height
        val d = density
        // fake app content behind the overlay
        for (i in 0 until 6) drawRoundRect(Color(0x14FFFFFF), Offset(12 * d, (10 + i * 22) * d), Size(w * (0.35f + 0.05f * (i % 3)), 12 * d), CornerRadius(6 * d))
        val a = opacity.coerceIn(0.4f, 1f)
        val base = when (texture) { ArcStyle.CARBON -> Color(0xFF0E1117); ArcStyle.NEON -> Color(0xFF0A0F1C); ArcStyle.SOLID -> Color(0xFF14181F); else -> Color(0xFF111A28) }
        // deck
        val dw = 150 * d * scale
        val dh = 110 * d * scale
        val dx = w - dw - 40 * d
        val dy = (h - dh) / 2f
        val border = when (texture) {
            ArcStyle.NEON -> Brush.linearGradient(listOf(Color(0xFF00E5FF), Color(0xFFB388FF)))
            ArcStyle.SOLID -> Brush.linearGradient(listOf(Color(0x33FFFFFF), Color(0x33FFFFFF)))
            else -> Brush.linearGradient(listOf(Color(0x9900E5FF), Color(0x995B6B8C)))
        }
        drawRoundRect(border, Offset(dx - 1.5f * d, dy - 1.5f * d), Size(dw + 3 * d, dh + 3 * d), CornerRadius(16 * d), alpha = a)
        drawRoundRect(base, Offset(dx, dy), Size(dw, dh), CornerRadius(14 * d), alpha = a)
        if (texture == ArcStyle.CARBON) {
            var gx = dx + 8 * d
            while (gx < dx + dw) { drawLine(Color(0x1400E5FF), Offset(gx, dy), Offset(gx, dy + dh), 1f); gx += 8 * d }
            var gy = dy + 8 * d
            while (gy < dy + dh) { drawLine(Color(0x1400E5FF), Offset(dx, gy), Offset(dx + dw, gy), 1f); gy += 8 * d }
        }
        val tw = (dw - 30 * d) / 4f
        for (r in 0 until 3) for (c in 0 until 4) {
            drawRoundRect(Color(if (r == 0 && c == 1) 0x6600E5FF else 0x22FFFFFF), Offset(dx + 8 * d + c * (tw + 4 * d), dy + 26 * d + r * 26 * d), Size(tw, 22 * d), CornerRadius(6 * d))
        }
        drawRoundRect(Color(0x3300E5FF), Offset(dx + 8 * d, dy + 6 * d), Size(dw * 0.55f, 14 * d), CornerRadius(7 * d))
        // spine on the right edge
        val sw = listOf(4, 6, 9)[spine] * d
        val sh = listOf(44, 58, 72)[spine] * d
        val sy = (h - sh) / 2f
        val gf = when (glow) { 0 -> 0f; 1 -> 0.5f; else -> 1f }
        if (gf > 0f) drawRoundRect(Color(0xFF00E5FF).copy(alpha = 0.25f * gf), Offset(w - sw - 2 * d, sy - 3 * d), Size(sw + 4 * d, sh + 6 * d), CornerRadius(5 * d))
        drawRoundRect(Color(0xFF0D111A), Offset(w - sw, sy), Size(sw, sh), CornerRadius(sw / 2f))
        drawRoundRect(Color(0xFF00E5FF), Offset(w - maxOf(2 * d, sw / 3f), sy + sh * 0.12f), Size(maxOf(2 * d, sw / 3f), sh * 0.76f), CornerRadius(d))
    }
}

/** A show/hide checklist for one surface's tools (stored as a comma list in ArcStyle under [key]). */
@Composable
private fun ToolPicker(title: String, items: List<DeckTool>, key: String, hidden: Set<String>, onChanged: () -> Unit) {
    val ctx = LocalContext.current
    Caption(title)
    items.forEach { t ->
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
            Text("${t.emoji}  ${t.label}", modifier = Modifier.weight(1f), fontSize = 14.sp)
            Text("Show", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Checkbox(checked = t.id !in hidden, onCheckedChange = { ArcStyle.toggleIn(ctx, key, t.id); onChanged() })
        }
    }
}

@Composable
internal fun FloatingStudioCard() {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    fun change(key: String, v: String) { ArcStyle.put(ctx, key, v); tick++ }
    var scaleV by remember { mutableFloatStateOf(ArcStyle.scale.toFloat()) }
    var opacityV by remember { mutableFloatStateOf(ArcStyle.opacity.toFloat()) }
    var bubbleV by remember { mutableFloatStateOf(ArcStyle.bubbleSize.toFloat()) }
    var widthV by remember { mutableFloatStateOf(ArcStyle.deckWidth.toFloat()) }
    var radiusV by remember { mutableFloatStateOf(ArcStyle.radiusDp.toFloat()) }
    var dialRV by remember { mutableFloatStateOf(ArcStyle.dialRadius.toFloat()) }
    var dialNV by remember { mutableFloatStateOf(ArcStyle.dialCount.toFloat()) }
    var dialGV by remember { mutableFloatStateOf(ArcStyle.dialGap.toFloat()) }
    val reread = tick // re-read ArcStyle after every change

    SectionCard("Floating & Sidebar Studio") {
        Text("Style the edge spine, the Command Deck and the bubble. Changes apply to the running floating assistant straight away.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.padding(top = 10.dp)) {
            StudioPreview(ArcStyle.texture, ArcStyle.spine, scaleV / 100f, opacityV / 100f, ArcStyle.glow)

            Caption("Overlay style")
            Text("Classic keeps the Command Deck, popup grid and Mini workspace exactly as before. The Fluid Watch Dial is a spring-loaded radial ring you scrub like a watch crown. Hybrid opens the dial and adds buttons to the Grid and the Mini workspace.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ChoiceRow(ArcStyle.styleNames, ArcStyle.overlayStyle) { change("ostyle", it.toString()) }

            Caption("Accent colour")
            ChoiceRow(ArcStyle.accentNames, ArcStyle.accent) { change("accent", it.toString()) }

            Caption("Texture & surface finish")
            ChoiceRow(ArcStyle.textureNames, ArcStyle.texture) { change("tex", it.toString()) }

            Caption("Edge spine thickness & height")
            ChoiceRow(ArcStyle.spineNames, ArcStyle.spine) { change("spine", it.toString()) }

            Caption("Command Deck & bubble scale: ${scaleV.toInt()}%")
            Slider(value = scaleV, onValueChange = { scaleV = it }, valueRange = 80f..125f, onValueChangeFinished = { change("scale", scaleV.toInt().toString()) })

            Caption("Bubble / hub size: ${bubbleV.toInt()}dp")
            Slider(value = bubbleV, onValueChange = { bubbleV = it }, valueRange = 40f..72f, onValueChangeFinished = { change("bsize", bubbleV.toInt().toString()) })

            Caption("Deck & sidebar width: ${widthV.toInt()}dp")
            Slider(value = widthV, onValueChange = { widthV = it }, valueRange = 260f..360f, onValueChangeFinished = { change("dwidth", widthV.toInt().toString()) })

            Caption(if (radiusV < 8f) "Corner radius: automatic" else "Corner radius: ${radiusV.toInt()}dp")
            Slider(value = radiusV, onValueChange = { radiusV = if (it < 8f) 0f else it }, valueRange = 0f..32f, onValueChangeFinished = { change("radius", radiusV.toInt().toString()) })

            Caption("Card & dial opacity: ${opacityV.toInt()}% (cards never go see-through)")
            Slider(value = opacityV, onValueChange = { opacityV = it }, valueRange = 40f..100f, onValueChangeFinished = { change("opacity", opacityV.toInt().toString()) })

            Caption("Neon glow intensity")
            ChoiceRow(ArcStyle.glowNames, ArcStyle.glow) { change("glow", it.toString()) }

            Caption("Dock edge")
            ChoiceRow(ArcStyle.dockNames, ArcStyle.dock) { change("dock", it.toString()) }

            Caption("Idle auto-hide / dim timer")
            ChoiceRow(ArcStyle.idleChoices.map { if (it == 0) "Never" else "${it}s" }, ArcStyle.idleChoices.indexOf(ArcStyle.idleSecs).coerceAtLeast(0)) { change("idle", ArcStyle.idleChoices[it].toString()) }

            Caption("Animation feel")
            ChoiceRow(ArcStyle.animNames, ArcStyle.anim) { change("anim", it.toString()) }

            Caption("Haptic strength (taps, swipes and dial ticks)")
            ChoiceRow(ArcStyle.hapticNames, ArcStyle.hapticLevel) { change("hlevel", it.toString()) }

            Caption("Auto-collapse the deck / dial after")
            ChoiceRow(ArcStyle.collapseChoices.map { if (it == 0) "Never" else "${it}s" }, ArcStyle.collapseChoices.indexOf(ArcStyle.collapseSecs).coerceAtLeast(0)) { change("acollapse", ArcStyle.collapseChoices[it].toString()) }

            Caption("Watch Dial")
            Text("Ring radius: ${dialRV.toInt()}dp", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            Slider(value = dialRV, onValueChange = { dialRV = it }, valueRange = 110f..170f, onValueChangeFinished = { change("dradius", dialRV.toInt().toString()) })
            Text("Slices on the ring: ${dialNV.toInt()}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Slider(value = dialNV, onValueChange = { dialNV = it }, valueRange = 6f..12f, steps = 5, onValueChangeFinished = { change("dcount", dialNV.toInt().toString()) })
            Text("Gap between slices: ${dialGV.toInt()}°", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Slider(value = dialGV, onValueChange = { dialGV = it }, valueRange = 0f..10f, onValueChangeFinished = { change("dgap", dialGV.toInt().toString()) })
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                Text("Show labels under the icons", modifier = Modifier.weight(1f), fontSize = 14.sp)
                Switch(checked = ArcStyle.dialLabels, onCheckedChange = { change("dlabels", if (it) "1" else "0") })
            }

            Caption("Edge spine gestures")
            Text("Swipe inward", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            ChoiceRow(ArcStyle.gestureNames, ArcStyle.gestureIds.indexOf(ArcStyle.gIn)) { change("gin", ArcStyle.gestureIds[it]) }
            Text("Swipe up", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            ChoiceRow(ArcStyle.gestureNames, ArcStyle.gestureIds.indexOf(ArcStyle.gUp)) { change("gup", ArcStyle.gestureIds[it]) }
            Text("Swipe down", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            ChoiceRow(ArcStyle.gestureNames, ArcStyle.gestureIds.indexOf(ArcStyle.gDown)) { change("gdown", ArcStyle.gestureIds[it]) }

            Caption("Command Deck buttons")
            Text("Show or hide each tool, and pin favourites to the top of the deck.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ArcStyle.tools.forEach { t ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                    Text("${t.emoji}  ${t.label}", modifier = Modifier.weight(1f), fontSize = 14.sp)
                    Text("Show", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Checkbox(checked = t.id !in ArcStyle.hidden, onCheckedChange = { ArcStyle.toggleIn(ctx, "hidden", t.id); tick++ })
                    Text("Pin", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Checkbox(checked = t.id in ArcStyle.pinned, onCheckedChange = { ArcStyle.toggleIn(ctx, "pinned", t.id); tick++ })
                }
            }
            ToolPicker("Classic popup grid tools", ArcStyle.gridTools, "hid_grid", ArcStyle.gridHidden) { tick++ }
            ToolPicker("Mini workspace chip row", ArcStyle.miniTools, "hid_mini", ArcStyle.miniHidden) { tick++ }
            ToolPicker("Watch Dial ring tools (the first slices are used when the ring has fewer slots)", ArcStyle.dialTools, "hid_dial", ArcStyle.dialHidden) { tick++ }
            TonalButton("Reset Floating UI to Default", onClick = {
                ArcStyle.reset(ctx); scaleV = ArcStyle.scale.toFloat(); opacityV = ArcStyle.opacity.toFloat()
                bubbleV = ArcStyle.bubbleSize.toFloat(); widthV = ArcStyle.deckWidth.toFloat(); radiusV = ArcStyle.radiusDp.toFloat()
                dialRV = ArcStyle.dialRadius.toFloat(); dialNV = ArcStyle.dialCount.toFloat(); dialGV = ArcStyle.dialGap.toFloat(); tick++
            }, modifier = Modifier.fillMaxWidth().padding(top = 14.dp), color = Cyber.Amber)
        }
    }
}

@Composable
internal fun StorageCard() {
    val ctx = LocalContext.current
    var bytes by remember { mutableStateOf(StorageCleaner.cachedBytes(ctx)) }
    var note by remember { mutableStateOf("") }
    SectionCard("App storage") {
        Text(
            "Models run straight from /storage/emulated/0/protoAI/models (nothing is copied into the app). Old copies from earlier versions are removed on every start.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text("Cached model copies: ${bytes / (1024 * 1024)} MB", fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 8.dp))
        TonalButton("Free Cached Storage", onClick = {
            val freed = StorageCleaner.purge(ctx)
            bytes = StorageCleaner.cachedBytes(ctx)
            note = "Freed ${freed / (1024 * 1024)} MB."
        }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
        if (note.isNotEmpty()) Text(note, fontSize = 12.sp, color = Cyber.Cyan, modifier = Modifier.padding(top = 6.dp))
    }
}
