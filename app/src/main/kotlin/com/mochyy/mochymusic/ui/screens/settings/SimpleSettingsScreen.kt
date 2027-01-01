package com.mochyy.mochymusic.ui.screens.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.constants.WallpaperKey
import com.mochyy.mochymusic.utils.rememberPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun SimpleSettingsScreen(navController: NavController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val (wallpaper, setWallpaper) = rememberPreference(WallpaperKey, defaultValue = "")
    // the picked picture is copied into the app, so it stays even if the original is deleted
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                val saved = withContext(Dispatchers.IO) {
                    runCatching {
                        val out = File(context.filesDir, "wallpaper_" + System.currentTimeMillis() + ".img")
                        val input = context.contentResolver.openInputStream(uri)
                            ?: error("The selected image could not be opened")
                        input.use { source -> out.outputStream().use { destination -> source.copyTo(destination) } }
                        check(out.exists() && out.length() > 0L) { "The selected image was empty" }
                        out.absolutePath
                    }.getOrNull()
                }
                if (saved != null) {
                    if (wallpaper.isNotBlank()) File(wallpaper.substringBefore('|')).delete()
                    setWallpaper(saved + "|" + System.currentTimeMillis())
                }
            }
        }
    }
    val rows = listOf(
        stringResource(R.string.settings_audio_lab_category) to "audio_lab",
        stringResource(R.string.settings_playback_category) to PlaybackSettingsRoute,
        stringResource(R.string.settings_now_playing) to NowPlayingSettingsRoute,
        stringResource(R.string.settings_customisation_category) to "customisation_settings",
    )
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())) {
        Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { navController.navigateUp() }) {
                Icon(painterResource(R.drawable.arrow_back), contentDescription = "Back")
            }
            Text(stringResource(R.string.settings), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }
        rows.forEach { (title, route) ->
            SettingsRow(title) { navController.navigate(route) }
        }
        SettingsRow("Wallpaper") { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        if (wallpaper.isNotBlank()) {
            SettingsRow("Remove wallpaper") {
                File(wallpaper.substringBefore('|')).delete()
                setWallpaper("")
            }
        }
    }
}

@Composable
private fun SettingsRow(title: String, onClick: () -> Unit) {
    Text(
        title,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 16.dp),
    )
    HorizontalDivider(Modifier.padding(start = 20.dp))
}
