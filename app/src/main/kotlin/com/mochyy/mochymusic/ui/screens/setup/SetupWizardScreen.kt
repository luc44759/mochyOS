package com.mochyy.mochymusic.ui.screens.setup

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.constants.DisableBlurKey
import com.mochyy.mochymusic.ui.component.SheetHandleRow
import com.mochyy.mochymusic.ui.screens.setup.onboarding.AppTermsVersion
import com.mochyy.mochymusic.ui.screens.setup.onboarding.BlurCapability
import com.mochyy.mochymusic.ui.screens.setup.onboarding.BlurWarningPage
import com.mochyy.mochymusic.ui.screens.setup.onboarding.CardInfo
import com.mochyy.mochymusic.ui.screens.setup.onboarding.CurtainSpan
import com.mochyy.mochymusic.ui.screens.setup.onboarding.CurtainTravel
import com.mochyy.mochymusic.ui.screens.setup.onboarding.DoneStep
import com.mochyy.mochymusic.ui.screens.setup.onboarding.HelloCardStep
import com.mochyy.mochymusic.ui.screens.setup.onboarding.MusicAccessPage
import com.mochyy.mochymusic.ui.screens.setup.onboarding.Onb
import com.mochyy.mochymusic.ui.screens.setup.onboarding.ProfilePage
import com.mochyy.mochymusic.ui.screens.setup.onboarding.TermsPage
import com.mochyy.mochymusic.ui.screens.setup.onboarding.TutorialPage
import com.mochyy.mochymusic.ui.screens.setup.onboarding.WipeCurtain
import com.mochyy.mochymusic.ui.theme.RoundedCornerShape
import com.mochyy.mochymusic.ui.utils.AppMotion
import com.mochyy.mochymusic.ui.utils.HighRefreshWhile
import com.mochyy.mochymusic.utils.rememberPreference
import com.mochyy.mochymusic.viewmodels.OnboardingViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private enum class Step {
    Welcome, Terms, MusicAccess,
    Profile, Hello, BlurWarning,
    TutorialEditor, TutorialGestures, TutorialMenu,
    Done,
}

/** pages that play once and move on by themselves, back never returns to them */
private val AutoSteps = setOf(Step.Hello, Step.Done)

private val TutorialSteps = listOf(Step.TutorialEditor, Step.TutorialGestures, Step.TutorialMenu)

// eases in and out like a slow breath, so the sweep never jolts and keeps its pace through the middle
private val CurtainEasing = CubicBezierEasing(0.37f, 0f, 0.63f, 1f)

/** the onboarding flow: welcome, terms, reading the music on this phone, profile card, hello, warnings, the tutorial, done */
@Composable
fun SetupWizardScreen(
    onComplete: (String, Uri?) -> Unit,
    onDrag: (Float) -> Unit,
    onDragRelease: () -> Unit,
) {
    val vm: OnboardingViewModel = hiltViewModel()
    val scope = rememberCoroutineScope()

    // empty until setup knows whether it's carrying on after a restore, so the welcome never flashes first
    val history = remember { mutableStateListOf<Step>() }
    var forward by remember { mutableStateOf(true) }
    // set for the one change the welcome's wipe makes while it covers the page, which needs no slide of its own
    var cutUnderWipe by remember { mutableStateOf(false) }
    val step = history.lastOrNull()

    fun go(next: Step, replaceCurrent: Boolean = false) {
        forward = true
        if (replaceCurrent && history.size > 1) history.removeAt(history.lastIndex)
        history.add(next)
    }

    // ---- profile ----
    var username by rememberSaveable { mutableStateOf("") }
    var profilePicUri by remember { mutableStateOf<Uri?>(null) }
    var selectedUncroppedUri by remember { mutableStateOf<Uri?>(null) }
    var lastPickedUri by remember { mutableStateOf<Uri?>(null) }
    var prefilled by remember { mutableStateOf(false) }
    var isLeavingWelcome by remember { mutableStateOf(false) }
    // after a restore the profile came back with the backup, and the card at the end shows it as it was
    var resumed by remember { mutableStateOf(false) }
    var restoredCard by remember { mutableStateOf<CardInfo?>(null) }

    LaunchedEffect(Unit) {
        vm.reset()
        if (!vm.resumingAfterRestore()) {
            history.add(Step.Welcome)
            return@LaunchedEffect
        }
        resumed = true
        val profile = vm.restoredProfile()
        username = profile.username
        restoredCard = CardInfo(
            username = profile.username,
            photo = profile.photo,
            cardNumber = profile.cardNumber ?: vm.cardNumber,
            joinedText = vm.joinedText(profile.joinedEpochDay),
        )
        history.add(Step.TutorialEditor)
    }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { picked ->
        if (picked != null) {
            lastPickedUri = picked
            selectedUncroppedUri = picked
        }
    }
    fun openPhotoPicker() = photoPicker.launch(
        androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
    )

    // ---- reading the music on this phone ----
    var musicAccess by remember { mutableStateOf(vm.hasMusicAccess()) }
    val musicPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        musicAccess = granted
        vm.onMusicAccessResult()
        // allowed: the library fills in while the rest of setup runs, so setup moves straight on
        if (granted) go(Step.Profile)
    }

    fun back() {
        if (history.size <= 1 || step == null || step in AutoSteps) return
        forward = false
        history.removeAt(history.lastIndex)
    }

    // ---- the wipe from the welcome to the terms ----
    val wipe = remember { Animatable(0f) }
    var wiping by remember { mutableStateOf(false) }
    // the curtain only draws, and android 15+ drops a draw-only sweep to 60hz unless something asks
    HighRefreshWhile { wiping }

    fun leaveWelcome() {
        // a second tap while she's on her way out would skip a page
        if (isLeavingWelcome) return
        isLeavingWelcome = true
        if (!AppMotion.enabled) {
            go(Step.Terms)
            isLeavingWelcome = false
            return
        }
        scope.launch {
            wiping = true
            wipe.snapTo(0f)
            // one unbroken sweep; the curtain is wider than the page, so the terms swap in while it covers everything and it never has to stop
            val sweep = launch { wipe.animateTo(CurtainTravel, tween(780, easing = CurtainEasing)) }
            snapshotFlow { wipe.value >= 1f }.first { it }
            cutUnderWipe = true
            go(Step.Terms)
            isLeavingWelcome = false
            // two frames for the terms to come up under the curtain before its left edge gets there
            withFrameNanos { }
            withFrameNanos { }
            cutUnderWipe = false
            sweep.join()
            wiping = false
        }
    }

    // the account's own name and picture start the profile, once
    LaunchedEffect(step) {
        if (step != Step.Profile || prefilled) return@LaunchedEffect
        prefilled = true
        // a profile made from "Create new profile" already has a name and maybe a picture
        com.mochyy.mochymusic.profiles.Profiles.active()?.let { made ->
            if (username.isBlank() && made.name.isNotBlank()) username = made.name
            if (profilePicUri == null) made.avatarPath?.let { profilePicUri = Uri.fromFile(java.io.File(it)) }
        }
    }

    // ---- settings the last pages flip ----
    val (disableBlur, onDisableBlurChange) = rememberPreference(DisableBlurKey, defaultValue = false)

    val card = restoredCard ?: CardInfo(username = username, photo = profilePicUri, cardNumber = vm.cardNumber, joinedText = stringResource(R.string.profile_joined_at, vm.joinedDateText))

    fun afterSettings(replaceCurrent: Boolean = false) {
        go(Step.TutorialEditor, replaceCurrent = replaceCurrent)
    }

    // after hello: the blur warning only on a phone that struggles with it, then on to the packs
    fun afterHello() {
        if (vm.blur?.verdict == BlurCapability.Verdict.Laggy) go(Step.BlurWarning, replaceCurrent = true) else afterSettings(replaceCurrent = true)
    }

    BackHandler {
        if (selectedUncroppedUri != null) selectedUncroppedUri = null else back()
    }

    PhotoCropperContainer(
        uri = selectedUncroppedUri,
        onDone = { cropped ->
            profilePicUri = cropped
            selectedUncroppedUri = null
        },
        onCancel = { selectedUncroppedUri = null },
        onSelectNewImage = { openPhotoPicker() },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp))
                .background(Onb.Page),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (step != null) {
                    AnimatedContent(
                        targetState = step,
                        transitionSpec = {
                            val auto = targetState in AutoSteps || initialState in AutoSteps
                            when {
                                cutUnderWipe -> EnterTransition.None togetherWith ExitTransition.None
                                auto -> (fadeIn(tween(420)) + scaleIn(tween(520), initialScale = 0.96f)) togetherWith fadeOut(tween(260))
                                forward -> slideInHorizontally(tween(380)) { it / 3 } + fadeIn(tween(320)) togetherWith
                                    slideOutHorizontally(tween(380)) { -it / 4 } + fadeOut(tween(220))
                                else -> slideInHorizontally(tween(380)) { -it / 3 } + fadeIn(tween(320)) togetherWith
                                    slideOutHorizontally(tween(380)) { it / 4 } + fadeOut(tween(220))
                            }.using(SizeTransform(clip = false))
                        },
                        label = "onboardingStep",
                        modifier = Modifier.fillMaxSize(),
                    ) { current ->
                        when (current) {
                            // the welcome page runs to the top of the sheet under the handle, a tap anywhere on it moves on
                            Step.Welcome -> WelcomeStep(isHiding = isLeavingWelcome, onNext = ::leaveWelcome)

                            Step.Terms -> TermsPage(
                                entrance = { if (wiping) (wipe.value - CurtainSpan).coerceIn(0f, 1f) else 1f },
                                onAgree = {
                                    vm.acceptTerms(AppTermsVersion)
                                    go(Step.MusicAccess)
                                },
                            )

                            Step.MusicAccess -> MusicAccessPage(
                                granted = musicAccess,
                                onAllow = { musicPermission.launch(com.mochyy.mochymusic.importer.DeviceMusicScanner.permission) },
                                onContinue = { go(Step.Profile) },
                            )

                            Step.Profile -> ProfilePage(
                                username = username,
                                onUsernameChange = { username = it },
                                photo = profilePicUri,
                                onPhotoClick = {
                                    val existing = lastPickedUri
                                    if (existing != null) selectedUncroppedUri = existing else openPhotoPicker()
                                },
                                cardNumber = vm.cardNumber,
                                joinedText = stringResource(R.string.profile_joined_at, vm.joinedDateText),
                                onNext = { if (username.isNotBlank()) go(Step.Hello) },
                            )

                            Step.Hello -> HelloCardStep(
                                card = card,
                                onProbe = vm::onBlurProbe,
                                onFinished = ::afterHello,
                            )

                            Step.BlurWarning -> BlurWarningPage(
                                disableBlur = disableBlur,
                                onDisableBlurChange = onDisableBlurChange,
                                detected = vm.blur?.summary,
                                onContinue = { afterSettings() },
                            )

                            Step.TutorialEditor, Step.TutorialGestures, Step.TutorialMenu -> {
                                val page = TutorialSteps.indexOf(current)
                                val next = TutorialSteps.getOrNull(page + 1) ?: Step.Done
                                TutorialPage(
                                    page = page,
                                    onNext = { go(next) },
                                    onSkip = { go(next) },
                                )
                            }

                            Step.Done -> DoneStep(
                                card = card,
                                onFinished = {
                                    if (resumed) {
                                        // the card, the name and the photo came back with the backup and stay as they were
                                        vm.acceptTerms(AppTermsVersion)
                                        vm.finishResume()
                                        onComplete(username.trim(), null)
                                    } else {
                                        vm.saveCard()
                                        onComplete(username.trim(), profilePicUri)
                                    }
                                },
                            )
                        }
                    }
                }
            }

            // the curtain between the welcome and the terms, drawn over everything while it sweeps
            if (wiping) WipeCurtain(progress = { wipe.value })

            // the onboarding sheet's own handle; dragging it only rubber-bands the sheet, so its bar never turns into an arrow
            SheetHandleRow(
                bend = { 0f },
                fade = { Onb.Page },
                modifier = Modifier
                    .height(40.dp)
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onVerticalDrag = { change, amount ->
                                change.consume()
                                onDrag(amount)
                            },
                            onDragEnd = onDragRelease,
                            onDragCancel = onDragRelease,
                        )
                    },
            )
        }
    }
}
