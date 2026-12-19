package com.screenai.assistant

import android.content.Context
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

class Palette(val id: String, val label: String, val a: Int, val b: Int)

/** Accent colour palettes shared by the app screens and the floating panels. */
object Themes {
    val all = listOf(
        Palette("cyber", "Electric Cyan", 0xFF00E5FF.toInt(), 0xFF7DF3FF.toInt()),
        Palette("violet", "Violet", 0xFF5B4BDB.toInt(), 0xFF9B6DFF.toInt()),
        Palette("ocean", "Ocean", 0xFF1E6FD9.toInt(), 0xFF29C5E6.toInt()),
        Palette("sunset", "Sunset", 0xFFE5532D.toInt(), 0xFFFF9A44.toInt()),
        Palette("forest", "Forest", 0xFF1E8E5A.toInt(), 0xFF4CC38A.toInt()),
        Palette("rose", "Rose", 0xFFD6336C.toInt(), 0xFFFF7EB3.toInt()),
        Palette("graphite", "Graphite", 0xFF3A3F4B.toInt(), 0xFF7B8494.toInt())
    )

    @Volatile var current: Palette = all[0]
    @Volatile var mode: String = "auto"
    @Volatile var version: Int = 0

    /** True when the screens are drawing the Light scheme (set by ScreenAITheme from Light / Dark / Auto). */
    @Volatile var isLight: Boolean = false

    /** Resolves the owner's Light / Dark / Auto choice; [systemDark] is the phone's current dark-mode state. */
    fun resolveLight(systemDark: Boolean): Boolean = when (mode) {
        "light" -> true
        "dark" -> false
        else -> !systemDark
    }

    /** Accent that stays readable on the current background (darkened on Light). */
    fun accent(c: Int): Color = if (isLight) lerp(Color(c), Color.Black, 0.38f) else Color(c)

    /** The palette the owner picked in Settings (before any live "evolve" override). */
    @Volatile private var base: Palette = all[0]

    fun load(context: Context) {
        base = all.firstOrNull { it.id == Prefs.themeId(context) } ?: all[0]
        current = base
        mode = Prefs.themeMode(context)
        version++
        com.screenai.assistant.evolve.Evolution.reapply()
    }

    /** Feature #42: swaps the accent colours live (null = back to the picked palette). Bumps [version] only when something changed. */
    fun applyEvolution(a: Int?, b: Int?) {
        val target = if (a == null && b == null) base else Palette("evolved", "Evolved", a ?: base.a, b ?: base.b)
        if (target.a == current.a && target.b == current.b) return
        current = target
        version++
    }
}

/** Light: #F5F7FA background, #FFFFFF cards, #0F172A text, #E2E8F0 borders. */
internal fun lightScheme(accent: Color, accent2: Color): ColorScheme = lightColorScheme(
    primary = accent, onPrimary = Color(0xFFF5F7FA),
    primaryContainer = Color(0xFFE2E8F0), onPrimaryContainer = Color(0xFF0F172A),
    secondary = accent2, onSecondary = Color(0xFFF5F7FA),
    background = Color(0xFFF5F7FA), onBackground = Color(0xFF0F172A),
    surface = Color(0xFFFFFFFF), onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFEEF2F7), onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFFE2E8F0), outlineVariant = Color(0xFFE2E8F0),
    error = Color(0xFFDC2626), onError = Color.White
)

/** Dark: #0B0D12 background, #141821 cards, #F1F5F9 text. */
internal fun darkScheme(accent: Color, accent2: Color): ColorScheme = darkColorScheme(
    primary = accent, onPrimary = Color(0xFF0B0D12),
    primaryContainer = Color(0xFF1B2130), onPrimaryContainer = Color(0xFFF1F5F9),
    secondary = accent2, onSecondary = Color(0xFF0B0D12),
    background = Color(0xFF0B0D12), onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF141821), onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF1B2130), onSurfaceVariant = Color(0xFF8A94A8),
    outline = Color(0xFF232A3B), outlineVariant = Color(0xFF232A3B),
    error = Color(0xFFFF3D57), onError = Color.White
)
