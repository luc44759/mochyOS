package com.mochyy.mochymusic.ui.component

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import android.app.WallpaperManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.mochyy.mochymusic.constants.WallpaperKey
import com.mochyy.mochymusic.constants.WallpaperSourceKey
import com.mochyy.mochymusic.constants.WallpaperOverlayAlphaKey
import com.mochyy.mochymusic.constants.WallpaperBlurRadiusKey
import com.mochyy.mochymusic.utils.rememberPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Loads the selected custom image or the current Android system wallpaper. */
@Composable
fun rememberWallpaper(): ImageBitmap? {
    val context = LocalContext.current
    val (stored) = rememberPreference(WallpaperKey, defaultValue = "")
    val (source) = rememberPreference(WallpaperSourceKey, defaultValue = "custom")
    var refresh by remember { mutableStateOf(0) }
    var image by remember { mutableStateOf<ImageBitmap?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }
    LaunchedEffect(stored, source, refresh) {
        image = withContext(Dispatchers.IO) {
            runCatching {
                if (source == "device") {
                    val drawable = WallpaperManager.getInstance(context).drawable ?: return@runCatching null
                    val bitmap = if (drawable is BitmapDrawable && drawable.bitmap != null) drawable.bitmap else {
                        val originalWidth = drawable.intrinsicWidth.coerceAtLeast(1)
                        val originalHeight = drawable.intrinsicHeight.coerceAtLeast(1)
                        val scale = minOf(1f, 2048f / originalWidth, 2048f / originalHeight)
                        val width = (originalWidth * scale).toInt().coerceAtLeast(1)
                        val height = (originalHeight * scale).toInt().coerceAtLeast(1)
                        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { target ->
                            val canvas = Canvas(target)
                            drawable.setBounds(0, 0, width, height)
                            drawable.draw(canvas)
                        }
                    }
                    bitmap.asImageBitmap()
                } else {
                    if (stored.isBlank()) return@runCatching null
                    val path = stored.substringBefore('|')
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeFile(path, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                    var sampleSize = 1
                    while (bounds.outWidth / sampleSize > 2048 || bounds.outHeight / sampleSize > 2048) sampleSize *= 2
                    android.graphics.BitmapFactory.decodeFile(path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sampleSize })?.asImageBitmap()
                }
            }.getOrNull()
        }
    }
    return image
}

/** the wallpaper over the whole screen, darkened so text stays readable */
@Composable
fun WallpaperLayer(modifier: Modifier = Modifier) {
    val wallpaper = rememberWallpaper() ?: return
    val (overlayAlpha) = rememberPreference(WallpaperOverlayAlphaKey, defaultValue = 0.45f)
    val (blurRadius) = rememberPreference(WallpaperBlurRadiusKey, defaultValue = 0f)
    Box(modifier.fillMaxSize()) {
        Image(
            bitmap = wallpaper,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().then(if (blurRadius > 0f) Modifier.blur(blurRadius.dp) else Modifier),
        )
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = overlayAlpha.coerceIn(0f, 0.85f))))
    }
}
