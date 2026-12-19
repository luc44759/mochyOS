package com.mochyy.mochymusic.ui.screens.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import com.mochyy.mochymusic.LocalPlayerAwareWindowInsets
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.ui.screens.settings.SettingsListRoute
import com.mochyy.mochymusic.viewmodels.LibraryHomeViewModel

private val SideMargin = 20.dp
private val CoverShape = RoundedCornerShape(5.dp)

private class LibraryRowEntry(val title: String, val icon: Int, val route: String)

/** the library home as plain rows, like Apple Music's, each opening its own page */
@Composable
fun SimpleLibraryScreen(navController: NavController) {
    val viewModel: LibraryHomeViewModel = hiltViewModel()
    val albums by viewModel.albums.collectAsState()
    val bottom = LocalPlayerAwareWindowInsets.current.asPaddingValues().calculateBottomPadding()
    // folders are what this app calls playlists, and the ones made by hand come last
    val rows = listOf(
        LibraryRowEntry("Playlists", R.drawable.queue_music, LibraryFoldersRoute),
        LibraryRowEntry("Artists", R.drawable.artist, "library/artists"),
        LibraryRowEntry("Albums", R.drawable.album, "library/albums"),
        LibraryRowEntry("Songs", R.drawable.music_note, "library/songs"),
        LibraryRowEntry("Created Playlists", R.drawable.playlist_play, "library/playlists"),
    )
    val recent = albums.take(10).chunked(2)

    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = bottom + 16.dp)) {
        item(key = "top") {
            // the settings icon sits in its own row, so it never meets the heading
            Row(Modifier.fillMaxWidth().padding(end = 8.dp), horizontalArrangement = Arrangement.End) {
                IconButton(onClick = { navController.navigate(SettingsListRoute) }) {
                    Icon(painterResource(R.drawable.settings), contentDescription = "Settings")
                }
            }
            Text(
                "Library",
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = SideMargin, top = 12.dp, bottom = 12.dp),
            )
            HorizontalDivider(Modifier.padding(start = SideMargin), thickness = 0.5.dp)
        }
        items(rows, key = { it.route }) { row ->
            Row(
                Modifier.fillMaxWidth().clickable { navController.navigate(row.route) }.padding(start = SideMargin, end = 12.dp).height(52.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painterResource(row.icon), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                Text(row.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 16.dp).weight(1f))
                Icon(painterResource(R.drawable.navigate_next), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            HorizontalDivider(Modifier.padding(start = SideMargin + 40.dp), thickness = 0.5.dp)
        }
        if (recent.isNotEmpty()) {
            item(key = "recent_title") {
                Text(
                    "Recently Added",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.fillMaxWidth().clickable { navController.navigate("library/added") }
                        .padding(start = SideMargin, top = 28.dp, bottom = 12.dp),
                )
            }
            items(recent, key = { pair -> pair.first().id }) { pair ->
                Row(Modifier.fillMaxWidth().padding(horizontal = SideMargin).padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    pair.forEach { album ->
                        Column(Modifier.weight(1f).clickable { navController.navigate("album/${album.id}") }) {
                            AsyncImage(
                                model = album.album.thumbnailUrl,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(CoverShape)
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                            )
                            Text(album.album.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                            Text(
                                album.artists.joinToString { it.name },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}
