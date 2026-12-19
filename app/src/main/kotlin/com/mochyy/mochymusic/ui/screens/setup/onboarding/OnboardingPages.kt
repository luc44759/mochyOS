// every page after the welcome screen as stateless composables, OnboardingFlow picks the page and wires the view model

package com.mochyy.mochymusic.ui.screens.setup.onboarding

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.mochyy.mochymusic.ui.component.rememberDeviceTilt
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.remember
import com.mochyy.mochymusic.ui.component.BlurDirection
import com.mochyy.mochymusic.ui.component.GlassState
import com.mochyy.mochymusic.ui.component.ProgressiveGlassBackground
import com.mochyy.mochymusic.ui.component.glassRoot
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.ui.theme.CircleShape
import com.mochyy.mochymusic.ui.theme.RoundedCornerShape

// ---- 1. the music on this phone ----

// mochy plays the songs already on the phone, so setup asks to read them; once allowed, the library fills in by itself
@Composable
internal fun MusicAccessPage(granted: Boolean, onAllow: () -> Unit, onContinue: () -> Unit) {
    OnboardingPage(
        badge = { PageBadge(painterResource(if (granted) R.drawable.check else R.drawable.library_music)) },
        title = stringResource(R.string.onb_music_access_title),
        subtitle = stringResource(if (granted) R.string.onb_music_access_granted else R.string.onb_music_access_subtitle),
        footer = {
            if (granted) {
                OnbButton(stringResource(R.string.onb_continue_button), onClick = onContinue)
            } else {
                OnbButton(stringResource(R.string.onb_music_access_allow), onClick = onAllow)
                OnbButton(stringResource(R.string.onb_skip), onClick = onContinue, style = OnbButtonStyle.Secondary)
            }
        },
    )
}

// ---- 7. profile ----

@Composable
internal fun ProfilePage(
    username: String,
    onUsernameChange: (String) -> Unit,
    photo: Any?,
    onPhotoClick: () -> Unit,
    cardNumber: String,
    joinedText: String,
    onNext: () -> Unit,
) {
    OnboardingPage(
        badge = { PageBadge(painterResource(R.drawable.person)) },
        title = stringResource(R.string.onb_profile_title),
        footer = {
            Text(
                stringResource(R.string.onb_never_store),
                color = Onb.Faint,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 4.dp),
            )
            OnbButton(stringResource(R.string.onb_next), onClick = onNext, enabled = username.isNotBlank())
        },
    ) {
        Text(stringResource(R.string.onb_username_prompt), color = Onb.Muted, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        OnbTextField(value = username, onValueChange = { onUsernameChange(it.take(32)) }, placeholder = stringResource(R.string.onb_username_hint))
        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.onb_set_photo), color = Onb.Muted, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        val deviceTilt = rememberDeviceTilt()
        ProfileIdCard(
            username = username,
            photo = photo,
            cardNumber = cardNumber,
            joinedText = joinedText,
            onPhotoClick = onPhotoClick,
            modifier = Modifier.graphicsLayer {
                rotationX = deviceTilt.rotationX
                rotationY = deviceTilt.rotationY
                cameraDistance = 14f * density
            },
        )
    }
}

@Composable
internal fun BlurWarningPage(
    disableBlur: Boolean,
    onDisableBlurChange: (Boolean) -> Unit,
    detected: String?,
    onContinue: () -> Unit,
) {
    val glass = remember { GlassState() }
    val navBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val side = rememberSidePadding(maxWidth)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .glassRoot(glass),
        ) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .widthIn(max = Onb.MaxContentWidth)
                    .fillMaxSize()
                    .padding(top = Onb.TopClearance + 18.dp),
            ) {
                Column(modifier = Modifier.padding(horizontal = side)) {
                    PageBadge(painterResource(R.drawable.warning))
                    Spacer(Modifier.height(22.dp))
                    Text(stringResource(R.string.onb_warning), color = Onb.Title, fontSize = 34.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold, letterSpacing = OnbTitleTracking)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        stringResource(R.string.onb_blur_warning_body),
                        color = Onb.Subtitle,
                        fontSize = 18.sp,
                        lineHeight = 23.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = OnbSubtitleTracking,
                    )
                    Spacer(Modifier.height(22.dp))
                    OnbToggleCard(
                        title = stringResource(R.string.onb_disable_blur),
                        description = detected?.let { stringResource(R.string.onb_measured, it) } ?: "",
                        checked = disableBlur,
                        onCheckedChange = onDisableBlurChange,
                        leading = { Box(Modifier.size(22.dp).clip(CircleShape).background(Onb.Badge)) },
                    )
                    Spacer(Modifier.height(18.dp))
                }
                Image(
                    painter = painterResource(R.drawable.onboarding_phone_internals),
                    contentDescription = null,
                    contentScale = ContentScale.FillWidth,
                    alignment = Alignment.TopCenter,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = side + 6.dp),
                )
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(132.dp + navBar),
        ) {
            ProgressiveGlassBackground(
                state = glass,
                maxBlurRadius = { 30f },
                direction = BlurDirection.TopToBottom,
                steps = 3,
                modifier = Modifier.matchParentSize(),
            )
            val progressiveBar = com.mochyy.mochymusic.ui.component.rememberProgressiveBlur()
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        if (progressiveBar) {
                            Brush.verticalGradient(0f to Color.Transparent, 0.5f to Onb.Page.copy(alpha = 0.7f), 1f to Onb.Page)
                        } else {
                            androidx.compose.ui.graphics.SolidColor(Onb.Page.copy(alpha = 0.6f))
                        },
                    ),
            )
            OnbButton(
                text = if (disableBlur) stringResource(R.string.onb_continue) else stringResource(R.string.onb_no_continue),
                onClick = onContinue,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .widthIn(max = Onb.MaxContentWidth)
                    .navigationBarsPadding()
                    .padding(horizontal = side, vertical = 18.dp),
            )
        }
    }
}
