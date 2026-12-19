// the app-icon squircle as a shape, for clipping (moved here from the old onboarding provider icons)

package com.mochyy.mochymusic.ui.theme

import androidx.compose.foundation.shape.GenericShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path

/** the app-icon squircle as a shape, for clipping */
internal val SquircleShape = GenericShape { size, _ -> addPath(squirclePath(size)) }

/** continuous-corner squircle (superellipse, n = 5), the shape app icons use */
private fun squirclePath(size: Size): Path {
    val path = Path()
    val cx = size.width / 2f
    val cy = size.height / 2f
    val rx = size.width / 2f
    val ry = size.height / 2f
    val n = 5.0
    val steps = 72
    for (i in 0..steps) {
        val t = 2 * Math.PI * i / steps
        val cos = Math.cos(t)
        val sin = Math.sin(t)
        val x = cx + rx * Math.signum(cos) * Math.pow(Math.abs(cos), 2.0 / n)
        val y = cy + ry * Math.signum(sin) * Math.pow(Math.abs(sin), 2.0 / n)
        if (i == 0) path.moveTo(x.toFloat(), y.toFloat()) else path.lineTo(x.toFloat(), y.toFloat())
    }
    path.close()
    return path
}
