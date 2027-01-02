package com.riverking.mobile.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// Same 24-unit paths as the web and Telegram clients.
enum class RiverGlyph(val data: String) {
    Down("M5 9l7 7 7-7"),
    Right("M9 5l7 7-7 7"),
    X("M5 5l14 14M19 5L5 19"),
    Game("M8 5h8q4 0 5 6l1 6q0 5-4 2l-3-3H9l-3 3q-4 3-4-2l1-6q1-6 5-6zM6 11h4M8 9v4M15 12h.3M18 9h.3"),
    Trophy("M6 3h12v6a6 6 0 0 1-12 0ZM6 5H2q0 7 5 7M18 5h4q0 7-5 7M12 15v6m-5 0h10"),
    Book("M12 6Q7 3 2 5v15q5-2 10 1 5-3 10-1V5q-5-2-10 1v15"),
    People("M2 20v-1a7 5 0 0 1 14 0v1M13 7a4 4 0 1 1-8 0 4 4 0 1 1 8 0M16 4a3.5 3.5 0 0 1 0 7m1 4q5 0 5 5"),
    Bag("M4 8h16l1 13H3ZM8 10V6a4 4 0 0 1 8 0v4"),
    Fire("M12 22C2 22 2 12 6 8q0 4 3 4Q13 8 10 2q7 2 6 10l3-5q6 14-7 15Z"),
    Coin("M3 6a9 3.5 0 1 1 18 0 9 3.5 0 1 1-18 0M3 6v12a9 3.5 0 0 0 18 0V6M3 12a9 3.5 0 0 0 18 0"),
    Flag("M4 22V3q4-2 8 0t8 0v11q-4 2-8 0t-8 0"),
    Edit("M3 21l5-1L21 7q1-2-4-5L4 15zM14 5l5 5"),
    Chart("M3 21V11h4v10m3 0V6h4v15m3 0V2h4v19H2"),
    Send("M2 11L22 3l-4 18-7-6-3 4v-6l11-8-9 10z"),
    Add("M2 21a7 6 0 0 1 14 0M13 8a4 4 0 1 1-8 0 4 4 0 1 1 8 0M16 12h6m-3-3v6"),
    Settings("M3 6h4m4 0h10M3 18h10m4 0h4M9 3a3 3 0 1 0 0 6 3 3 0 1 0 0-6M15 15a3 3 0 1 0 0 6 3 3 0 1 0 0-6"),
    Globe("M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0M2 12h20M12 2q-8 10 0 20 8-10 0-20"),
    Chat("M4 17a10 9 0 1 1 5 3l-6 2zM8 12h.2M12 12h.2M16 12h.2"),
    Lock("M12 2l8 4v6q0 6-8 10-8-4-8-10V6zM8.5 12l2.5 2.5 4.5-5"),
    Exit("M10 3H3v18h7m-1-9h13l-5-5m5 5-5 5"),
    Trash("M3 6h18m-16 0 1 15h12l1-15M9 6V3h6v3m-5 4v7m4-7v7"),
    Calendar("M3 5h18v16H3zM3 10h18M8 3v4m8-4v4"),
}

@Composable
internal fun RiverIcon(glyph: RiverGlyph, size: Dp = 22.dp, fill: Color? = null, modifier: Modifier = Modifier, stroke: Color = RiverMist) {
    val path = remember(glyph) { PathParser().parsePathString(glyph.data).toPath() }
    Canvas(modifier.size(size)) {
        scale(this.size.minDimension / 24f, pivot = Offset.Zero) {
            if (fill != null) drawPath(path, fill)
            drawPath(path, stroke, style = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}
