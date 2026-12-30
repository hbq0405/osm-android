package com.onestopmedia.osm.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.pow

/**
 * OSM Emerald Glass Design Tokens — 1:1 port of `osm-ios`'s `OSMTheme.swift`.
 * Deep obsidian-pine dark canvas + OSM emerald-teal accent + OLED pure black mode.
 */
object OsmTokens {
    val Canvas = Color(0xFF0E1513)           // #0E1513 deep obsidian-pine
    val CanvasPureBlack = Color(0xFF000000)  // AMOLED pure black
    val Surface = Color(0xFF1B2522)          // #1B2522 elevated card
    val SurfaceRaised = Color(0xFF25322E)    // #25322E floating panel
    val GlassFill = Color(0xCC16201D)        // frosted translucent dark glass
    val GlassFillPureBlack = Color(0xD90E1211)
    val Emerald = Color(0xFF55C7B0)          // #55C7B0 OSM primary dark accent
    val EmeraldDeep = Color(0xFF087F70)      // #087F70 OSM primary deep
    val Amber = Color(0xFFE0AD5C)            // #E0AD5C rating / warning
    val Crimson = Color(0xFFEF7D84)          // #EF7D84 destructive / alert
    val Sky = Color(0xFF7BB9D1)              // #7BB9D1 info / HDR badge

    val TextPrimary = Color(0xFFEEF6F3)      // #EEF6F3
    val TextSecondary = Color(0xFF99AAA5)    // #99AAA5
    val Hairline = Color.White.copy(alpha = 0.11f)
    val HairlineStrong = Emerald.copy(alpha = 0.36f)

    /**
     * Parses a server hex theme color and automatically lightens it to achieve ~4.5:1 WCAG contrast
     * on the dark canvas (matching `OSMTheme.color(fromHex:)` in `osm-ios`).
     */
    fun colorFromHex(hex: String?): Color {
        val raw = hex?.trim().orEmpty()
        if (raw.isEmpty()) return Emerald
        val cleaned = raw.removePrefix("#")
        if (cleaned.length != 6) return Emerald
        val value = cleaned.toLongOrNull(16) ?: return Emerald
        var r = ((value shr 16) and 0xFF) / 255.0
        var g = ((value shr 8) and 0xFF) / 255.0
        var b = (value and 0xFF) / 255.0
        var guard = 0
        while (relativeLuminance(r, g, b) < 0.21 && guard < 40) {
            r += (1.0 - r) * 0.05
            g += (1.0 - g) * 0.05
            b += (1.0 - b) * 0.05
            guard++
        }
        return Color(r.toFloat().coerceIn(0f, 1f), g.toFloat().coerceIn(0f, 1f), b.toFloat().coerceIn(0f, 1f))
    }

    private fun relativeLuminance(r: Double, g: Double, b: Double): Double {
        fun lin(c: Double) = if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)
    }
}

data class OsmThemeConfig(
    val accent: Color = OsmTokens.Emerald,
    val pureBlack: Boolean = false,
)

val LocalOsmTheme = staticCompositionLocalOf { OsmThemeConfig() }

@Composable
fun OsmTheme(
    accentColor: Color = OsmTokens.Emerald,
    pureBlack: Boolean = false,
    content: @Composable () -> Unit,
) {
    val bg = if (pureBlack) OsmTokens.CanvasPureBlack else OsmTokens.Canvas
    val surface = if (pureBlack) Color(0xFF0A0D0C) else OsmTokens.Surface
    val surfaceVariant = if (pureBlack) Color(0xFF141918) else OsmTokens.SurfaceRaised

    val scheme = darkColorScheme(
        primary = accentColor,
        onPrimary = Color(0xFF051814),
        primaryContainer = OsmTokens.EmeraldDeep,
        onPrimaryContainer = OsmTokens.TextPrimary,
        secondary = OsmTokens.Sky,
        onSecondary = Color(0xFF07171E),
        tertiary = OsmTokens.Amber,
        background = bg,
        onBackground = OsmTokens.TextPrimary,
        surface = surface,
        onSurface = OsmTokens.TextPrimary,
        surfaceVariant = surfaceVariant,
        onSurfaceVariant = OsmTokens.TextSecondary,
        error = OsmTokens.Crimson,
        onError = Color(0xFF280609),
        outline = OsmTokens.Hairline,
    )

    CompositionLocalProvider(LocalOsmTheme provides OsmThemeConfig(accentColor, pureBlack)) {
        MaterialTheme(
            colorScheme = scheme,
            content = content,
        )
    }
}

@Composable
fun OsmAmbientBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val cfg = LocalOsmTheme.current
    val base = if (cfg.pureBlack) OsmTokens.CanvasPureBlack else OsmTokens.Canvas
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(base)
            .then(
                if (!cfg.pureBlack) {
                    Modifier
                        .background(
                            Brush.radialGradient(
                                colors = listOf(
                                    cfg.accent.copy(alpha = 0.22f),
                                    cfg.accent.copy(alpha = 0.06f),
                                    Color.Transparent,
                                ),
                                center = Offset(980f, 120f),
                                radius = 900f,
                            ),
                        )
                        .background(
                            Brush.radialGradient(
                                colors = listOf(
                                    OsmTokens.EmeraldDeep.copy(alpha = 0.16f),
                                    Color.Transparent,
                                ),
                                center = Offset(120f, 1800f),
                                radius = 860f,
                            ),
                        )
                } else {
                    Modifier
                },
            ),
        content = content,
    )
}

@Composable
fun OsmGlassSurface(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    tint: Color? = null,
    strongBorder: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val cfg = LocalOsmTheme.current
    val shape = RoundedCornerShape(cornerRadius)
    val baseFill = if (cfg.pureBlack) OsmTokens.GlassFillPureBlack else OsmTokens.GlassFill
    val borderColor = if (strongBorder) cfg.accent.copy(alpha = 0.42f) else OsmTokens.Hairline
    Box(
        modifier = modifier
            .clip(shape)
            .background(baseFill)
            .then(
                if (tint != null) {
                    Modifier.background(tint.copy(alpha = 0.13f))
                } else {
                    Modifier
                },
            )
            .border(width = 1.dp, color = borderColor, shape = shape),
        content = content,
    )
}
