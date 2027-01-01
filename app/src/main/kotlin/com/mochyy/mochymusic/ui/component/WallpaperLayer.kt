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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.mochyy.mochymusic.constants.WallpaperKey
import com.mochyy.mochymusic.utils.rememberPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** the picked wallpaper, or null when none is set */
@Composable
fun rememberWallpaper(): ImageBitmap? {
    val (stored) = rememberPreference(WallpaperKey, defaultValue = "")
    var image by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(stored) {
        image = if (stored.isBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                runCatching {
                    val path = stored.substringBefore('|')
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeFile(path, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                    var sampleSize = 1
                    while (bounds.outWidth / sampleSize > 2048 || bounds.outHeight / sampleSize > 2048) {
                        sampleSize *= 2
                    }
                    val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = sampleSize }
                    android.graphics.BitmapFactory.decodeFile(path, options)?.asImageBitmap()
                }.getOrNull()
            }
        }
    }
    return image
}

/** the wallpaper over the whole screen, darkened so text stays readable */
@Composable
fun WallpaperLayer(modifier: Modifier = Modifier) {
    val wallpaper = rememberWallpaper() ?: return
    Box(modifier.fillMaxSize()) {
        Image(bitmap = wallpaper, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)))
    }
}
