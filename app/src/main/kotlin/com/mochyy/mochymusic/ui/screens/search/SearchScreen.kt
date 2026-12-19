// SearchScreen.kt

package com.mochyy.mochymusic.ui.screens.search

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.ui.unit.Dp
import com.mochyy.mochymusic.ui.theme.CircleShape
import com.mochyy.mochymusic.ui.utils.stableStatusBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavController
import com.mochyy.mochymusic.ui.screens.Screens
import com.mochyy.mochymusic.module.catalog.AlbumItem
import com.mochyy.mochymusic.module.catalog.ArtistItem
import com.mochyy.mochymusic.module.catalog.PlaylistItem
import com.mochyy.mochymusic.module.catalog.SongItem
import com.mochyy.mochymusic.module.catalog.WatchEndpoint
import com.mochyy.mochymusic.module.catalog.CatalogItem
import com.mochyy.mochymusic.module.catalog.MediaUrlParser
import com.mochyy.mochymusic.LocalDatabase
import com.mochyy.mochymusic.LocalPlayerAwareWindowInsets
import com.mochyy.mochymusic.LocalPlayerConnection
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.constants.PauseSearchHistoryKey
import com.mochyy.mochymusic.constants.ProfilePicUriKey
import com.mochyy.mochymusic.db.entities.SearchHistory
import com.mochyy.mochymusic.extensions.toMediaItem
import com.mochyy.mochymusic.models.toMediaMetadata
import com.mochyy.mochymusic.playback.queues.ListQueue
import com.mochyy.mochymusic.ui.component.GlassState
import com.mochyy.mochymusic.ui.component.RevealSeenState
import com.mochyy.mochymusic.ui.component.rememberRevealSeenState
import com.mochyy.mochymusic.ui.component.revealOnAppear
import com.mochyy.mochymusic.ui.component.LocalMenuState
import com.mochyy.mochymusic.ui.component.glassRoot
import com.mochyy.mochymusic.ui.screens.profiles.rememberProfilePopupAnchor
import com.mochyy.mochymusic.utils.rememberPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.mochyy.mochymusic.ui.component.navigateToTab
import com.mochyy.mochymusic.ui.component.RemoteFocus

/** set on the search page's entry to open its field with the keyboard up */
internal const val SearchFocusKey = "focusSearch"

/** opens the search page's field, ready to type (the Search tab's double tap) */
fun NavController.requestSearchFocus() {
    runCatching { getBackStackEntry(Screens.Search.route) }.getOrNull()
        ?.savedStateHandle?.set(SearchFocusKey, true)
}

@Composable
fun SearchScreen(
    navController: NavController,
    pureBlack: Boolean,
) {
    // on its side the field and its history stay in the pane at the left (SearchSidePane), so this side shows the categories
    if (com.mochyy.mochymusic.ui.utils.isLandscapeLayout()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(SearchColors.page(pureBlack))
        ) {
            SearchBrowseContent(
                listState = rememberLazyListState(),
                navController = navController,
                columns = 3,
                topPadding = WindowInsets.stableStatusBars.asPaddingValues().calculateTopPadding() + SearchTopClearance,
            )
        }
        return
    }
    val database = LocalDatabase.current
    val coroutineScope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val playerConnection = LocalPlayerConnection.current
    val pauseSearchHistory by rememberPreference(PauseSearchHistoryKey, defaultValue = false)
    val profilePicStr by rememberPreference(ProfilePicUriKey, defaultValue = "")

    var query by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue())
    }
    var active by rememberSaveable { mutableStateOf(false) }

    val suggestionViewModel: com.mochyy.mochymusic.viewmodels.SearchSuggestionViewModel = hiltViewModel()
    val suggestionState by suggestionViewModel.viewState.collectAsState()

    LaunchedEffect(active, query.text) {
        if (active) suggestionViewModel.query.value = query.text
    }

    val browseListState = rememberLazyListState()
    val activeListState = rememberLazyListState()
    val glassState = remember { GlassState() }

    val collapse = rememberCollapseProgress(browseListState)

    val activeProgress = animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = com.mochyy.mochymusic.ui.utils.MochyMotion.Morph,
        label = "searchActive",
    )

    val progressProvider = remember(collapse, activeProgress) {
        { maxOf(collapse.value, activeProgress.value) }
    }

    // the library matches stay on screen as you type, a search is remembered when it's sent
    val commit: (String) -> Unit = remember(navController, pauseSearchHistory) {
        { raw ->
            val text = raw.trim()
            if (text.isNotEmpty()) {
                focusManager.clearFocus()
                if (!pauseSearchHistory) {
                    coroutineScope.launch(Dispatchers.IO) {
                        database.query { insert(SearchHistory(query = text)) }
                    }
                }
            }
        }
    }

    BackHandler(enabled = active) {
        active = false
        focusManager.clearFocus()
        keyboardController?.hide()
    }

    LaunchedEffect(active) {
        if (active) {
            runCatching { focusRequester.requestFocus() }
            keyboardController?.show()
        } else {
            keyboardController?.hide()
        }
    }

    // two taps on the search tab ask for the field, read from this page's own entry which the tab flags so other pages opening don't recompose the search page
    val backStackEntry = androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner.current
        as? androidx.navigation.NavBackStackEntry
    val focusAsked = remember(backStackEntry) {
        backStackEntry?.savedStateHandle?.getStateFlow(SearchFocusKey, false)
    }?.collectAsState()
    LaunchedEffect(focusAsked?.value) {
        if (focusAsked?.value != true) return@LaunchedEffect
        backStackEntry?.savedStateHandle?.set(SearchFocusKey, false)
        if (active) {
            // already open: just bring the keyboard back
            runCatching { focusRequester.requestFocus() }
            keyboardController?.show()
        } else {
            active = true
        }
    }

    // only lets go of focus this page's own field holds, a page leaving after the next one opened must not close that one's keyboard
    var fieldFocused by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose { if (fieldFocused) focusManager.clearFocus() }
    }

    val showBrowse by remember { derivedStateOf { activeProgress.value < 0.995f } }
    val showActive by remember { derivedStateOf { activeProgress.value > 0.005f } }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(SearchColors.page(pureBlack))
    ) {

        Box(
            modifier = Modifier
                .fillMaxSize()
                // recorded while scrolling too, so the bar's blur never drops out mid-scroll
                .glassRoot(glassState, isActive = { progressProvider() > 0.01f })
        ) {
            if (showBrowse) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = 1f - activeProgress.value }
                ) {
                    SearchBrowseContent(
                        listState = browseListState,
                        navController = navController,
                    )
                }
            }
            if (showActive) {
                val density = androidx.compose.ui.platform.LocalDensity.current
                val titleTravelPx = remember(density) { with(density) { SearchTitleBlockHeight.toPx() } }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val p = activeProgress.value.coerceIn(0f, 1f)
                            alpha = p
                            // ride locked beneath the morphing search pill as it glides up to the top
                            translationY = (1f - p) * titleTravelPx
                            scaleX = 0.94f + 0.06f * p
                            scaleY = 0.96f + 0.04f * p
                            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0f)
                        }
                ) {
                    SearchActiveContent(
                        listState = activeListState,
                        query = query.text,
                        state = suggestionState,
                        onFill = { text ->
                            query = TextFieldValue(text, TextRange(text.length))
                        },
                        onSubmit = commit,
                        onDeleteHistory = { entry ->
                            coroutineScope.launch(Dispatchers.IO) {
                                database.query { delete(entry) }
                            }
                        },
                        navController = navController,
                    )
                }
            }
        }

        SearchGlassTopBar(
            glassState = glassState,
            progressProvider = progressProvider,
            pureBlack = pureBlack,
            title = stringResource(R.string.search),
            trailing = {
                val menuState = LocalMenuState.current
                val (anchorMod, openPopup) = rememberProfilePopupAnchor(
                    anchorId = "search",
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
        ) {
            SearchField(
                value = query,
                onValueChange = { query = it },
                onSearch = commit,
                placeholder = stringResource(R.string.search_tracks_placeholder),
                focused = active,
                leading = if (active) {
                    {
                        Icon(
                            painter = painterResource(R.drawable.arrow_back),
                            contentDescription = null,
                            tint = SearchColors.Secondary,
                            modifier = Modifier
                                .size(20.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = RemoteFocus,
                                ) {
                                    active = false
                                    focusManager.clearFocus()
                                },
                        )
                    }
                } else {
                    null
                },
                trailing = if (query.text.isNotEmpty()) {
                    {
                        Icon(
                            painter = painterResource(R.drawable.close),
                            contentDescription = null,
                            tint = SearchColors.Secondary,
                            modifier = Modifier
                                .size(20.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = RemoteFocus,
                                ) { query = TextFieldValue("") },
                        )
                    }
                } else {
                    null
                },
                focusRequester = focusRequester,
                onFocusChanged = { focused ->
                    fieldFocused = focused
                    if (focused) active = true
                },
                readOnlyClick = if (!active) {
                    { active = true }
                } else {
                    null
                },
            )
        }
    }
}

// before typing, the page just says what search looks through: the music on this phone
@Composable
private fun SearchBrowseContent(
    listState: LazyListState,
    @Suppress("UNUSED_PARAMETER") navController: NavController,
    // kept for the wide pane's call; there are no tiles to lay out
    @Suppress("UNUSED_PARAMETER") columns: Int = 2,
    topPadding: Dp = searchTopBarHeight(withTitle = true),
) {
    val bottomInset = LocalPlayerAwareWindowInsets.current
        .asPaddingValues()
        .calculateBottomPadding()

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = topPadding,
            bottom = bottomInset + 24.dp,
        ),
    ) {
        item(key = "library_search_hint") {
            Box(
                modifier = Modifier.fillMaxWidth().padding(horizontal = SearchHorizontalPadding, vertical = 48.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.search_tracks_placeholder),
                    style = MaterialTheme.typography.bodyMedium,
                    color = SearchColors.Secondary,
                )
            }
        }
    }
}

@Composable
internal fun SearchActiveContent(
    listState: LazyListState,
    query: String,
    state: com.mochyy.mochymusic.viewmodels.SearchSuggestionViewState,
    onFill: (String) -> Unit,
    onSubmit: (String) -> Unit,
    onDeleteHistory: (SearchHistory) -> Unit,
    navController: NavController,
    topPadding: Dp = searchActiveTopPadding(),
) {
    val playerConnection = LocalPlayerConnection.current
    val database = LocalDatabase.current
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    // the matches are library songs: they play from the phone
    val playFromLibrary: (SongItem) -> Unit = { picked ->
        coroutineScope.launch {
            val ids = state.items.filterIsInstance<SongItem>().map { it.id }
            val found = database.getSongsByIds(ids).associateBy { it.id }
            val items = ids.mapNotNull { found[it]?.toMediaItem() }
            val start = items.indexOfFirst { it.mediaId == picked.id }
            if (start >= 0) {
                playerConnection?.playQueue(
                    ListQueue(title = context.getString(R.string.queue_searched_songs), items = items, startIndex = start),
                )
            }
        }
    }
    val revealSeen = rememberRevealSeenState()
    val bottomInset = LocalPlayerAwareWindowInsets.current
        .asPaddingValues()
        .calculateBottomPadding()

    // keep recommendations & live suggestions fixed to the top whenever query changes or new top sections prepend
    LaunchedEffect(query) {
        listState.scrollToItem(0)
    }
    val topAnchorKey = remember(query, state) {
        if (query.isEmpty()) {
            state.history.firstOrNull()?.query ?: state.recommendedSongs.firstOrNull()?.id
        } else {
            state.topMatches.firstOrNull()?.id
                ?: state.suggestions.firstOrNull()
                ?: state.items.firstOrNull()?.id
                ?: state.recommendedSongs.firstOrNull()?.id
        }
    }
    LaunchedEffect(topAnchorKey) {
        if (!listState.isScrollInProgress && listState.firstVisibleItemIndex <= 2) {
            listState.scrollToItem(0)
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = topPadding,
            bottom = bottomInset + 24.dp,
        ),
    ) {
        if (query.isEmpty()) {
            var renderedEmptySection = false
            if (state.history.isNotEmpty()) {
                item(key = "history_header") {
                    SearchSectionHeader(
                        title = stringResource(R.string.search_history),
                        ruleAbove = false,
                    )
                }
                renderedEmptySection = true
                items(
                    items = state.history.take(5),
                    key = { "history_${it.query}" },
                    contentType = { "history" },
                ) { entry ->
                    SearchSimpleRow(
                        text = entry.query,
                        leadingIcon = R.drawable.history,
                        onClick = { onSubmit(entry.query) },
                        trailing = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RowGlyph(R.drawable.close) { onDeleteHistory(entry) }
                                Spacer(modifier = Modifier.width(4.dp))
                                RowGlyph(R.drawable.arrow_top_left) { onFill(entry.query) }
                            }
                        },
                    )
                }
            }
            if (state.recommendedSongs.isNotEmpty()) {
                val ruleAbove = renderedEmptySection
                item(key = "empty_recs_header") {
                    if (ruleAbove) Spacer(modifier = Modifier.height(10.dp))
                    SearchSectionHeader(
                        title = stringResource(R.string.search_recommended_for_you),
                        ruleAbove = ruleAbove,
                    )
                }
                items(
                    items = state.recommendedSongs,
                    key = { "empty_rec_${it.id}" },
                    contentType = { "ytItem" },
                ) { song ->
                    SuggestionResultRow(
                        item = song,
                        onClick = {
                            playFromLibrary(song)
                        },
                    )
                }
            }
        } else {
            var renderedSection = false

            // the top is the songs that match and what people type next; recommendations sit at the bottom
            if (state.topMatches.isNotEmpty()) {
                val ruleAbove = renderedSection
                renderedSection = true
                item(key = "top_matches_header") {
                    ArrivingRow("top_matches_header", revealSeen) {
                        if (ruleAbove) Spacer(modifier = Modifier.height(10.dp))
                        SearchSectionHeader(
                            title = stringResource(R.string.search_top_matches),
                            ruleAbove = ruleAbove,
                        )
                    }
                }
                items(
                    items = state.topMatches,
                    key = { "top_match_${it.id}" },
                    contentType = { "topMatch" },
                ) { song ->
                    ArrivingRow("top_match_${song.id}", revealSeen) {
                        TopMatchSongPill(
                            song = song,
                            onClick = {
                                playFromLibrary(song)
                            },
                        )
                    }
                }
            }

            if (state.suggestions.isNotEmpty()) {
                val ruleAbove = renderedSection
                renderedSection = true
                item(key = "suggestion_header") {
                    ArrivingRow("suggestion_header", revealSeen) {
                        if (ruleAbove) Spacer(modifier = Modifier.height(10.dp))
                        SearchSectionHeader(
                            title = stringResource(R.string.suggestions),
                            ruleAbove = ruleAbove,
                        )
                    }
                }
                items(
                    items = state.suggestions.take(5),
                    key = { "suggestion_$it" },
                    contentType = { "suggestion" },
                ) { suggestion ->
                    ArrivingRow("suggestion_$suggestion", revealSeen) {
                        SearchSimpleRow(
                            text = suggestion,
                            pill = true,
                            onClick = { onSubmit(suggestion) },
                            trailing = { RowGlyph(R.drawable.arrow_top_left) { onFill(suggestion) } },
                        )
                    }
                }
            }

            if (state.items.isNotEmpty()) {
                val ruleAbove = renderedSection
                renderedSection = true
                item(key = "top_result_header") {
                    ArrivingRow("top_result_header", revealSeen) {
                        if (ruleAbove) Spacer(modifier = Modifier.height(10.dp))
                        SearchSectionHeader(
                            title = stringResource(R.string.search_top_result),
                            ruleAbove = ruleAbove,
                        )
                    }
                }
                items(
                    items = state.items,
                    key = { "item_${it.id}" },
                    contentType = { "ytItem" },
                ) { item ->
                    ArrivingRow("item_${item.id}", revealSeen) {
                        SuggestionResultRow(
                            item = item,
                            onClick = {
                                when (item) {
                                    is SongItem -> playFromLibrary(item)

                                    is AlbumItem -> navController.navigate("album/${item.id}")
                                    is ArtistItem -> navController.navigate("artist/${item.id}")
                                    is PlaylistItem -> navController.navigate("local_playlist/${item.id}")
                                }
                            },
                        )
                    }
                }
            }

            if (state.recommendedSongs.isNotEmpty()) {
                val ruleAbove = renderedSection
                renderedSection = true
                item(key = "song_recs_header") {
                    ArrivingRow("song_recs_header", revealSeen) {
                        if (ruleAbove) Spacer(modifier = Modifier.height(10.dp))
                        SearchSectionHeader(
                            title = stringResource(R.string.search_recommended_songs),
                            ruleAbove = ruleAbove,
                        )
                    }
                }
                items(
                    items = state.recommendedSongs,
                    key = { "song_rec_${it.id}" },
                    contentType = { "ytItem" },
                ) { song ->
                    ArrivingRow("song_rec_${song.id}", revealSeen) {
                        SuggestionResultRow(
                            item = song,
                            onClick = {
                                playFromLibrary(song)
                            },
                        )
                    }
                }
            }

            if (state.suggestions.isEmpty() && state.items.isEmpty() && state.topMatches.isEmpty() && state.recommendedSongs.isEmpty()) {
                item(key = "suggest_loading") {
                    run {
                        Box(
                            modifier = Modifier.fillMaxWidth().height(160.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.search_offline_no_matches),
                                color = SearchColors.Secondary,
                                fontSize = 13.sp,
                            )
                        }
                    }
                }
            }
        }
    }
}

// results morph smoothly out of the search pill as they arrive while typing, and items that stay slide cleanly into place
@Composable
private fun LazyItemScope.ArrivingRow(key: String, seen: RevealSeenState, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .animateItem(fadeInSpec = null, fadeOutSpec = null)
            .pillMorphIn(key, seen, cascade = true),
    ) {
        content()
    }
}

@Composable
private fun RowGlyph(icon: Int, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = SearchColors.Secondary,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun TopMatchSongPill(
    song: SongItem,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = SearchHorizontalPadding, vertical = 5.dp)
            .clip(com.mochyy.mochymusic.ui.theme.RoundedCornerShape(18.dp))
            .background(SearchColors.Tile)
            .searchCardBorder(18.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SearchArtwork(
            url = song.thumbnail,
            size = 48.dp,
            circle = false,
            sharedElementKey = com.mochyy.mochymusic.ui.component.coverTransitionKey(song),
        )
        Spacer(modifier = Modifier.width(13.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.2).sp,
                ),
                color = SearchColors.Primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = song.artists.joinToString { it.name },
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                color = SearchColors.Secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.play),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun SuggestionResultRow(
    item: CatalogItem,
    onClick: () -> Unit,
) {
    val subtitle = when (item) {
        is SongItem -> item.artists.joinToString { it.name }
        is AlbumItem -> "Album" + (item.artists?.takeIf { it.isNotEmpty() }
            ?.let { " • " + it.joinToString { a -> a.name } } ?: "")

        is ArtistItem -> "Artist"
        is PlaylistItem -> "Playlist" + (item.author?.name?.let { " • $it" } ?: "")
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = SearchHorizontalPadding, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SearchArtwork(
            url = item.thumbnail,
            size = 44.dp,
            circle = item is ArtistItem,
            sharedElementKey = com.mochyy.mochymusic.ui.component.coverTransitionKey(item),
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = SearchColors.Primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = SearchColors.Secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
