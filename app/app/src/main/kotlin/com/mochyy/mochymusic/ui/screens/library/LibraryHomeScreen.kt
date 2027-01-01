// the library tab's landing page: a collapsing title and search, then the four ways into the music on this phone (folders, artists, albums and playlists); until mochy may read the phone's music it asks for that instead, and while a scan brings files in a progress card sits on top

package com.mochyy.mochymusic.ui.screens.library

import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.lazy.items
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.navigation.NavController
import com.mochyy.mochymusic.LocalPlayerAwareWindowInsets
import com.mochyy.mochymusic.LocalPlayerConnection
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.constants.ProfilePicUriKey
import com.mochyy.mochymusic.importer.DeviceMusicScanner
import com.mochyy.mochymusic.ui.component.GlassState
import com.mochyy.mochymusic.ui.component.LocalMenuState
import com.mochyy.mochymusic.ui.screens.profiles.rememberProfilePopupAnchor
import com.mochyy.mochymusic.ui.screens.search.SearchAvatar
import com.mochyy.mochymusic.ui.screens.search.SearchColors
import com.mochyy.mochymusic.ui.screens.search.SearchHorizontalPadding
import com.mochyy.mochymusic.ui.screens.search.rememberCollapseProgress
import com.mochyy.mochymusic.utils.rememberPreference
import com.mochyy.mochymusic.viewmodels.LibraryHomeViewModel

/** the library's flat list of music folders, each one opening as a playlist */
const val LibraryFoldersRoute = "library/folders"

@Composable
fun LibraryHomeScreen(
    navController: NavController,
    modifier: Modifier = Modifier,
    pureBlack: Boolean = false,
    initialQuery: String = "",
) {
    val viewModel: LibraryHomeViewModel = hiltViewModel()
    val playerConnection = LocalPlayerConnection.current
    val menuState = LocalMenuState.current
    val context = LocalContext.current

    val songs by viewModel.songs.collectAsState()
    val artists by viewModel.artists.collectAsState()
    val albums by viewModel.albums.collectAsState()
    val playlists by viewModel.playlists.collectAsState()
    val playlistScope = androidx.compose.runtime.rememberCoroutineScope()
    val folders by viewModel.localFolders.collectAsState()
    val scan by viewModel.scanState.collectAsState()
    val localImports by viewModel.localImports.collectAsState()

    // permission -> scan -> library: opening the library looks for new, moved or removed files, and so does coming back to the app
    LaunchedEffect(Unit) { viewModel.requestScan() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.onPermissionChanged() }

    // a "no" that android won't ask about again needs the app's settings page instead
    var askedOnce by rememberSaveable { mutableStateOf(false) }
    var blocked by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        askedOnce = true
        blocked = !granted && (context as? Activity)?.let {
            !ActivityCompat.shouldShowRequestPermissionRationale(it, DeviceMusicScanner.permission)
        } == true
        viewModel.onPermissionChanged()
    }
    val openAppSettings = {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    val profilePicStr by rememberPreference(ProfilePicUriKey, defaultValue = "")

    // a search sent from elsewhere (the search bar's enter key, a module's search action) opens here already filled in
    var query by remember { mutableStateOf(TextFieldValue(initialQuery, TextRange(initialQuery.length))) }
    // filtered off the main thread so typing in a large library never stalls the keyboard frame
    val results by produceState(
        initialValue = emptyList(),
        query.text,
        songs,
        artists,
        albums,
        playlists,
    ) {
        val q = query.text.trim()
        if (q.isBlank()) {
            value = emptyList()
            return@produceState
        }
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            searchLibrary(q, songs, artists, albums, playlists)
        }
    }

    val listState = rememberLazyListState()
    val glassState = remember { GlassState() }
    val collapse = rememberCollapseProgress(listState)
    val bottomInset = LocalPlayerAwareWindowInsets.current.asPaddingValues().calculateBottomPadding()

    Box(modifier = modifier.fillMaxSize()) {
        LibraryScaffold(
            title = stringResource(R.string.filter_library),
            subtitle = null,
            searchPlaceholder = stringResource(R.string.library_all_search),
            query = query,
            onQueryChange = { query = it },
            listState = listState,
            glassState = glassState,
            collapseProvider = { collapse.value },
            pureBlack = pureBlack,
            trailing = {
                val (anchorMod, openPopup) = rememberProfilePopupAnchor(
                    anchorId = "library",
                    navController = navController,
                    popupSheets = menuState,
                    showEditHome = false,
                )
                SearchAvatar(
                    imageUrl = profilePicStr.ifBlank { null },
                    onClick = openPopup,
                    modifier = anchorMod,
                )
            },
            bottomInset = bottomInset,
        ) {
            if (!scan.hasPermission) {
                item(key = "music_access") {
                    LibraryMusicAccessPrompt(
                        blocked = blocked && askedOnce,
                        onAllow = { permission.launch(DeviceMusicScanner.permission) },
                        onOpenSettings = openAppSettings,
                    )
                }
                return@LibraryScaffold
            }

            if (query.text.isNotBlank()) {
                librarySearchResults(
                    results = results,
                    query = query.text,
                    onOpen = { item -> openLibraryItem(item, navController, playerConnection, songs) },
                )
                return@LibraryScaffold
            }

            // files coming in from the phone during a scan
            if (localImports.items.isNotEmpty()) {
                item(key = "scan_progress") {
                    Column(modifier = Modifier.padding(horizontal = SearchHorizontalPadding)) {
                        LibraryProgressCard(stringResource(TransferKind.LocalImport.title), localImports, onClick = {})
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                }
            }

            val empty = songs.isEmpty() && albums.isEmpty() && artists.isEmpty() && playlists.isEmpty() && folders.flat.isEmpty()
            if (empty) {
                item(key = "empty") {
                    LibraryEmptyState(
                        text = stringResource(
                            if (scan.scanning || !scan.scannedOnce) R.string.lib_scanning else R.string.lib_no_music_found,
                        ),
                    )
                }
                return@LibraryScaffold
            }

            // the library's four sections, in the same cards the library has always used
            item(key = "categories") {
                LibraryCardGrid(
                    listOf(
                        LibraryCardEntry(
                            stringResource(R.string.lib_folders),
                            folders.flat.size,
                            folders.flat.take(4).flatMap { it.covers.take(1) },
                            { navController.navigate(LibraryFoldersRoute) },
                        ),
                        LibraryCardEntry(
                            stringResource(R.string.artists),
                            artists.size,
                            artists.take(4).map { it.artist.thumbnailUrl },
                            { navController.navigate("library/artists") },
                            roundCovers = true,
                        ),
                        LibraryCardEntry(
                            stringResource(R.string.albums),
                            albums.size,
                            albums.take(4).map { it.album.thumbnailUrl },
                            { navController.navigate("library/albums") },
                        ),
                        LibraryCardEntry(
                            stringResource(R.string.playlists),
                            playlists.size,
                            playlists.take(2).flatMap { it.thumbnails },
                            { navController.navigate("library/playlists") },
                        ),
                    ),
                )
                Spacer(modifier = Modifier.height(10.dp))
            }

            // the playlists themselves, so they are on this page and not behind a card
            if (playlists.isNotEmpty()) {
                item(key = "home_playlists_title") {
                    Text(
                        text = stringResource(R.string.playlists),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth().padding(start = SearchHorizontalPadding, end = SearchHorizontalPadding, top = 14.dp, bottom = 6.dp),
                    )
                }
                items(playlists, key = { "home_playlist_${it.id}" }) { playlist ->
                    LibraryListRow(
                        title = playlist.playlist.name,
                        subtitle = androidx.compose.ui.res.pluralStringResource(R.plurals.lib_song_count, playlist.songCount, playlist.songCount),
                        thumbnailUrl = playlist.thumbnails.firstOrNull(),
                        onClick = { navController.navigate("local_playlist/${playlist.id}") },
                        onLongClick = {
                            menuState.show {
                                com.mochyy.mochymusic.ui.menu.PlaylistMenu(
                                    playlist = playlist,
                                    coroutineScope = playlistScope,
                                    onDismiss = menuState::dismiss,
                                    navController = navController,
                                )
                            }
                        },
                    )
                }
            }

            if (scan.scanning) {
                item(key = "scanning_note") {
                    Text(
                        text = stringResource(R.string.lib_scanning),
                        color = SearchColors.Secondary,
                        fontSize = 13.sp,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = SearchHorizontalPadding, vertical = 12.dp),
                    )
                }
            }
        }
    }
}

// asks for the phone's audio in the library's own look: a short note and the small pill buttons the library uses
@Composable
private fun LibraryMusicAccessPrompt(
    blocked: Boolean,
    onAllow: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = SearchHorizontalPadding, vertical = 48.dp),
    ) {
        Text(
            text = stringResource(R.string.lib_access_title),
            color = SearchColors.Primary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(if (blocked) R.string.lib_access_denied else R.string.lib_access_subtitle),
            color = SearchColors.Secondary,
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(4.dp))
        if (blocked) {
            LibraryManagePill(text = stringResource(R.string.lib_access_open_settings), onClick = onOpenSettings)
        } else {
            LibraryManagePill(text = stringResource(R.string.lib_access_allow), onClick = onAllow)
        }
    }
}
