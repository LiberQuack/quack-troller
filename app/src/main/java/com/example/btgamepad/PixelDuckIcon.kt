package com.example.btgamepad

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Renders an authentic 8-bit retro pixel art yellow duck.
 * Matrix is 12 columns x 14 rows.
 * Y = Yellow, O = Orange (beak & feet), B = Black (eye), W = White (eye sparkle)
 */
@Composable
fun PixelDuckIcon(
    size: Dp = 28.dp,
    modifier: Modifier = Modifier
) {
    val pixelMap = listOf(
        "....YYYY....",
        "...YYYYYY...",
        "...YBBWYY...",
        "..YYYYYYOO..",
        "..YYYYYYOOOO",
        "...YYYYYYOO.",
        "....YYYY....",
        "..YYYYYYYY..",
        ".YYYYYYYYYY.",
        "YYYYYYYYYYYY",
        "YYYYYYYYYYYY",
        ".YYYYYYYYYY.",
        "..YYYYYYYY..",
        "...OO..OO..."
    )

    Canvas(modifier = modifier.size(size)) {
        val rows = pixelMap.size
        val cols = pixelMap[0].length
        val cellW = this.size.width / cols
        val cellH = this.size.height / rows

        for (r in 0 until rows) {
            val line = pixelMap[r]
            for (c in 0 until cols) {
                val ch = line[c]
                val color = when (ch) {
                    'Y' -> Color(0xFFFFD54F) // Duck Yellow
                    'O' -> Color(0xFFFF9800) // Orange beak/feet
                    'B' -> Color(0xFF1E1E24) // Black eye
                    'W' -> Color(0xFFFFFFFF) // White highlight
                    else -> null
                }
                if (color != null) {
                    drawRect(
                        color = color,
                        topLeft = Offset(c * cellW, r * cellH),
                        size = Size(cellW + 0.5f, cellH + 0.5f) // avoid gap artifacts
                    )
                }
            }
        }
    }
}
