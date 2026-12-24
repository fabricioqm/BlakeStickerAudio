package dev.blakestickeraudio.ui.editor

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** The icon library has no eraser. */
val EraserIcon: ImageVector by lazy {
    ImageVector.Builder("Eraser", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(15.2f, 3.6f)
            curveTo(16f, 2.8f, 17.2f, 2.8f, 18f, 3.6f)
            lineTo(21.4f, 7f)
            curveTo(22.2f, 7.8f, 22.2f, 9f, 21.4f, 9.8f)
            lineTo(13.2f, 18f)
            lineTo(7f, 11.8f)
            close()
            moveTo(5.6f, 13.2f)
            lineTo(11.8f, 19.4f)
            lineTo(11.2f, 20f)
            lineTo(20f, 20f)
            curveTo(20.6f, 20f, 21f, 20.4f, 21f, 21f)
            curveTo(21f, 21.6f, 20.6f, 22f, 20f, 22f)
            lineTo(7.4f, 22f)
            curveTo(6.9f, 22f, 6.4f, 21.8f, 6f, 21.4f)
            lineTo(2.6f, 18f)
            curveTo(1.8f, 17.2f, 1.8f, 16f, 2.6f, 15.2f)
            close()
        }
    }.build()
}
