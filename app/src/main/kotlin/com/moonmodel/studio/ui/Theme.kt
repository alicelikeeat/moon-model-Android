package com.moonmodel.studio.ui

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private val MoonDark = darkColorScheme(
    primary = Color(0xFFB9C8FF), secondary = Color(0xFFF4E7B8), tertiary = Color(0xFFFFB38A),
    background = Color(0xFF0E1018), surface = Color(0xFF151824),
)
private val MoonLight = lightColorScheme(primary = Color(0xFF3E4FB0), secondary = Color(0xFF7A6420), tertiary = Color(0xFFB0552A))

/** Material 3 + 动态取色（Android 12+）。 */
@Composable
fun MoonTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> MoonDark
        else -> MoonLight
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

/** 玻璃感卡片（对应 iOS Liquid Glass）：半透明表面 + 细描边 + 大圆角。 */
@Composable
fun GlassCard(modifier: Modifier = Modifier, padding: PaddingValues = PaddingValues(14.dp), content: @Composable ColumnScope.() -> Unit) {
    val cs = MaterialTheme.colorScheme
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerHigh.copy(alpha = 0.72f)),
        border = BorderStroke(1.dp, cs.onSurface.copy(alpha = 0.10f)),
    ) {
        androidx.compose.foundation.layout.Column(Modifier.padding(padding), content = content)
    }
}
