package com.mochyy.mochymusic.ui.screens.settings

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.mochyy.mochymusic.R

@Composable
fun SimpleSettingsScreen(navController: NavController) {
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
        SettingsRow("Wallpaper") { navController.navigate(WallpaperSettingsRoute) }
    }
}

@Composable
internal fun SettingsRow(title: String, onClick: () -> Unit) {
    Text(
        title,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 16.dp),
    )
    HorizontalDivider(Modifier.padding(start = 20.dp))
}


const val WallpaperSettingsRoute = "wallpaper_settings"
