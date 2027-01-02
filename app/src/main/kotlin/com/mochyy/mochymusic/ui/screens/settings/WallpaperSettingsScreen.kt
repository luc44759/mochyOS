package com.mochyy.mochymusic.ui.screens.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.mochyy.mochymusic.constants.*
import com.mochyy.mochymusic.utils.rememberPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun WallpaperSettingsScreen(navController: NavController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val (wallpaper, setWallpaper) = rememberPreference(WallpaperKey, defaultValue = "")
    val (overlay, setOverlay) = rememberPreference(WallpaperOverlayAlphaKey, defaultValue = 0.45f)
    val (blur, setBlur) = rememberPreference(WallpaperBlurRadiusKey, defaultValue = 0f)
    val (showInPlayer, setShowInPlayer) = rememberPreference(ShowWallpaperInPlayerKey, defaultValue = false)
    val (showInMenus, setShowInMenus) = rememberPreference(ShowWallpaperInMenusKey, defaultValue = false)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val out = File(context.filesDir, "wallpaper_${System.currentTimeMillis()}.img")
                    val input = context.contentResolver.openInputStream(uri) ?: error("Could not open image")
                    input.use { stream -> out.outputStream().use { stream.copyTo(it) } }
                    check(out.exists() && out.length() > 0L)
                    out.absolutePath
                }.getOrNull()
            }
            if (saved != null) {
                if (wallpaper.isNotBlank()) File(wallpaper.substringBefore('|')).delete()
                setWallpaper("$saved|${System.currentTimeMillis()}")
            }
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
            Text("‹", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.clickable { navController.navigateUp() }.padding(end = 16.dp))
            Text("Wallpaper", style = MaterialTheme.typography.headlineSmall)
        }
        SettingsRow("Choose wallpaper") { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        if (wallpaper.isNotBlank()) SettingsRow("Remove custom wallpaper") {
            File(wallpaper.substringBefore('|')).delete()
            setWallpaper("")
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = wallpaper.isNotBlank()) { setShowInPlayer(!showInPlayer) }
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Show wallpaper in Now Playing", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Use the selected wallpaper behind the expanded player, with the same blur and dark overlay.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = showInPlayer,
                onCheckedChange = setShowInPlayer,
                enabled = wallpaper.isNotBlank(),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = wallpaper.isNotBlank()) { setShowInMenus(!showInMenus) }
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Show wallpaper in menus", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Use the wallpaper behind library, album, and playlist screens. Album cover headers and their color gradients are hidden while enabled.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = showInMenus,
                onCheckedChange = setShowInMenus,
                enabled = wallpaper.isNotBlank(),
            )
        }
        Spacer(Modifier.height(22.dp))
        Text("Appearance", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(12.dp))
        Text("Dark overlay · ${(overlay * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium)
        Slider(value = overlay, onValueChange = setOverlay, valueRange = 0f..0.85f)
        Text("Keeps the current default at 45%. Lower values reveal more of the wallpaper.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(18.dp))
        Text("Blur · ${blur.toInt()} dp", style = MaterialTheme.typography.bodyMedium)
        Slider(value = blur, onValueChange = setBlur, valueRange = 0f..24f)
        Text("Blur is applied independently of the dark overlay.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(24.dp))
    }
}
