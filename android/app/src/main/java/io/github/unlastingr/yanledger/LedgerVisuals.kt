package io.github.unlastingr.yanledger

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp

internal val ledgerJade = Color(0xFF176257)
internal val ledgerNight = Color(0xFF153E3A)
internal val ledgerPaper = Color(0xFFFFFDF8)
internal val ledgerIvory = Color(0xFFF4F2E9)
internal val ledgerInk = Color(0xFF202E29)
internal val ledgerMuted = Color(0xFF56655E)
internal val ledgerRule = Color(0xFFE2E6DE)
internal val ledgerClay = Color(0xFF9A483B)

private data class MarkPalette(val background: Color, val ink: Color)

private fun markPalette(id: String): MarkPalette = when (id) {
    "food" -> MarkPalette(Color(0xFFF4E3D6), Color(0xFF914934))
    "transport" -> MarkPalette(Color(0xFFDCEFED), Color(0xFF246D68))
    "shopping" -> MarkPalette(Color(0xFFEDDFF0), Color(0xFF75517D))
    "housing" -> MarkPalette(Color(0xFFE0EEE2), Color(0xFF34674D))
    "salary" -> MarkPalette(Color(0xFFDFEAF1), Color(0xFF365C74))
    "bonus" -> MarkPalette(Color(0xFFF7EDD0), Color(0xFF775A21))
    "transfer" -> MarkPalette(Color(0xFFE1EAE8), Color(0xFF425E59))
    else -> MarkPalette(Color(0xFFE9EAE2), Color(0xFF536157))
}

@Composable
internal fun CategoryMark(id: String, diameter: Dp, selected: Boolean = false) {
    val palette = markPalette(id)
    val ink = if (selected) Color.White else palette.ink
    Box(
        Modifier.size(diameter).background(if (selected) ledgerJade else palette.background, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(diameter * .58f)) { drawCategory(id, ink) }
    }
}

private fun DrawScope.drawCategory(id: String, ink: Color) {
    val unit = size.width / 24f
    val stroke = Stroke(1.55f * unit, cap = StrokeCap.Round)
    fun point(x: Float, y: Float) = Offset(x * unit, y * unit)
    fun line(x: Float, y: Float, endX: Float, endY: Float) = drawLine(
        ink, point(x, y), point(endX, endY), stroke.width, StrokeCap.Round,
    )
    fun pen(draw: Path.() -> Unit) = drawPath(Path().apply(draw), ink, style = stroke)
    fun Path.at(x: Float, y: Float) = moveTo(x * unit, y * unit)
    fun Path.to(x: Float, y: Float) = lineTo(x * unit, y * unit)
    fun Path.bend(x: Float, y: Float, endX: Float, endY: Float) =
        quadraticTo(x * unit, y * unit, endX * unit, endY * unit)
    fun dot(x: Float, y: Float, radius: Float = 1f) = drawCircle(ink, radius * unit, point(x, y))
    fun frame(x: Float, y: Float, width: Float, height: Float) = drawRoundRect(
        ink, point(x, y), Size(width * unit, height * unit), CornerRadius(2.4f * unit), style = stroke,
    )
    when (id) {
        "food" -> {
            pen { at(3f, 11f); to(21f, 11f); bend(20f, 19f, 12f, 19f); bend(4f, 19f, 3f, 11f); close() }
            line(9f, 21f, 15f, 21f)
            pen { at(9f, 8f); bend(7f, 6f, 9f, 3f) }
            pen { at(15f, 8f); bend(13f, 6f, 15f, 3f) }
        }
        "transport" -> {
            frame(4f, 4f, 16f, 14f)
            line(4f, 12f, 20f, 12f)
            line(7f, 18f, 7f, 21f)
            line(17f, 18f, 17f, 21f)
            dot(8f, 15f); dot(16f, 15f)
        }
        "shopping" -> {
            pen { at(5f, 9f); to(19f, 9f); to(21f, 21f); to(3f, 21f); close() }
            pen { at(9f, 12f); to(9f, 6f); bend(12f, 2f, 15f, 6f); to(15f, 12f) }
        }
        "housing" -> {
            pen { at(2f, 11f); to(12f, 3f); to(22f, 11f); at(5f, 9f); to(5f, 21f); to(19f, 21f); to(19f, 9f) }
            pen { at(10f, 21f); to(10f, 15f); to(14f, 15f); to(14f, 21f) }
        }
        "salary" -> {
            frame(3f, 6f, 18f, 13f)
            line(3f, 10f, 21f, 10f)
            line(6f, 15f, 11f, 15f)
            dot(17f, 15f)
        }
        "bonus" -> {
            pen { at(12f, 2f); to(14f, 9f); to(21f, 12f); to(14f, 14f); to(12f, 22f);
                to(9f, 14f); to(2f, 12f); to(9f, 9f); close() }
        }
        "transfer" -> {
            pen { at(3f, 8f); to(20f, 8f); at(16f, 4f); to(20f, 8f); to(16f, 12f) }
            pen { at(21f, 16f); to(4f, 16f); at(8f, 12f); to(4f, 16f); to(8f, 20f) }
        }
        else -> { dot(6f, 12f, 1.6f); dot(12f, 12f, 1.6f); dot(18f, 12f, 1.6f) }
    }
}
