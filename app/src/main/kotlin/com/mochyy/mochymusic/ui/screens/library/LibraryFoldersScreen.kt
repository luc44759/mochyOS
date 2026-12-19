// the library's folders: every folder on the phone that holds music, in one flat list like a music player's folder view, each with just its name and how many songs it has; they're drawn and opened exactly like playlists

package com.mochyy.mochymusic.ui.screens.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavController
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.viewmodels.LibraryHomeViewModel

@Composable
fun LibraryFoldersScreen(
    navController: NavController,
    modifier: Modifier = Modifier,
    pureBlack: Boolean = false,
) {
    val viewModel: LibraryHomeViewModel = hiltViewModel()
    val folders by viewModel.localFolders.collectAsState()
    val resources = LocalContext.current.resources

    LibraryEntityListScreen(
        title = stringResource(R.string.lib_folders),
        subtitle = stringResource(R.string.lib_folders_subtitle),
        searchPlaceholder = stringResource(R.string.lib_folders_search),
        items = folders.flat,
        idOf = { it.path },
        // only the folder's own name, never the path above it
        nameOf = { it.name },
        subtitleOf = { resources.getQuantityString(R.plurals.lib_song_count, it.songCount, it.songCount) },
        thumbnailOf = { it.covers.firstOrNull { cover -> cover != null } },
        onClick = { folder -> navController.navigate(localFolderRoute(folder.path)) },
        // a folder is the files on the phone as they are, so there's no menu to edit it
        onLongClick = { folder -> navController.navigate(localFolderRoute(folder.path)) },
        modifier = modifier,
        pureBlack = pureBlack,
    )
}
