package com.opentv.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A titled card that holds the settings of one subject. [glass]: it is shown on top of the video. */
@Composable
internal fun SettingsGroup(
    title: String,
    icon: ImageVector,
    c: PanelColors,
    glass: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier.padding(start = 24.dp, end = 16.dp, top = 18.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = c.accent)
        Text(title, color = c.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
    val card = if (glass) Modifier.clip(shape).background(Color.White.copy(alpha = 0.08f)) else Modifier.cardStyle(shape = shape)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).then(card).padding(vertical = 6.dp),
        content = content,
    )
}
