package com.opentv.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.SportsSoccer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** [CountryBadge] codes for the two choices that are not a country. */
const val BADGE_ALL = "ALL"
const val BADGE_SPORTS = "SPORTS"

/**
 * A round flag (drawn, so it looks the same on every phone), or an icon for "All" and for the sports of other countries.
 */
@Composable
fun CountryBadge(code: String, size: Dp, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val round = modifier.size(size).clip(CircleShape)
    when (code) {
        "BD", "IN", "US", "PK" -> Canvas(round.border(size / 40, cs.outlineVariant, CircleShape)) {
            when (code) {
                "BD" -> bangladesh()
                "IN" -> india()
                "US" -> unitedStates()
                else -> pakistan()
            }
        }
        BADGE_ALL, BADGE_SPORTS -> Box(round.background(cs.surfaceContainerHighest), contentAlignment = Alignment.Center) {
            Icon(
                if (code == BADGE_ALL) Icons.Filled.Public else Icons.Filled.SportsSoccer,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(0.66f),
                tint = cs.primary,
            )
        }
        else -> Box(round.background(cs.surfaceContainerHighest), contentAlignment = Alignment.Center) {
            Text(flagEmoji(code), fontSize = (size.value * 0.5f).sp)
        }
    }
}

private fun DrawScope.bangladesh() {
    drawRect(Color(0xFF006A4E))
    drawCircle(Color(0xFFF42A41), radius = size.width * 0.29f, center = Offset(size.width * 0.47f, size.height * 0.5f))
}

private fun DrawScope.india() {
    val third = size.height / 3f
    val navy = Color(0xFF000080)
    drawRect(Color.White)
    drawRect(Color(0xFFFF9933), size = Size(size.width, third))
    drawRect(Color(0xFF138808), topLeft = Offset(0f, third * 2f), size = Size(size.width, third))
    val radius = size.width * 0.13f
    drawCircle(navy, radius = radius, style = Stroke(size.width * 0.028f))
    for (i in 0 until 12) {
        val angle = i * PI / 12
        val reach = Offset((cos(angle) * radius).toFloat(), (sin(angle) * radius).toFloat())
        drawLine(navy, center - reach, center + reach, strokeWidth = size.width * 0.012f)
    }
}

private fun DrawScope.unitedStates() {
    val stripe = size.height / 13f
    drawRect(Color.White)
    for (i in 0 until 13 step 2) {
        drawRect(Color(0xFFB22234), topLeft = Offset(0f, i * stripe), size = Size(size.width, stripe))
    }
    drawRect(Color(0xFF3C3B6E), size = Size(size.width * 0.56f, stripe * 7f))
    for (row in 0 until 4) {
        for (column in 0 until 4) {
            drawCircle(
                Color.White,
                radius = size.width * 0.024f,
                center = Offset(size.width * (0.16f + column * 0.11f), size.height * (0.15f + row * 0.11f)),
            )
        }
    }
}

private fun DrawScope.pakistan() {
    val green = Color(0xFF01411C)
    drawRect(green)
    drawRect(Color.White, size = Size(size.width * 0.27f, size.height))
    // the crescent: a white disc with a green one laid over its upper right
    drawCircle(Color.White, radius = size.width * 0.21f, center = Offset(size.width * 0.61f, size.height * 0.53f))
    drawCircle(green, radius = size.width * 0.18f, center = Offset(size.width * 0.67f, size.height * 0.47f))
    val star = Path()
    val cx = size.width * 0.73f
    val cy = size.height * 0.36f
    for (i in 0 until 10) {
        val radius = size.width * (if (i % 2 == 0) 0.085f else 0.035f)
        val angle = -PI / 2 + i * PI / 5
        val x = cx + (cos(angle) * radius).toFloat()
        val y = cy + (sin(angle) * radius).toFloat()
        if (i == 0) star.moveTo(x, y) else star.lineTo(x, y)
    }
    star.close()
    drawPath(star, Color.White)
}
