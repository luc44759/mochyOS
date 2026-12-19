// OnboardingViewModel.kt

package com.mochyy.mochymusic.viewmodels

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mochyy.mochymusic.constants.AppTermsAcceptedKey
import com.mochyy.mochymusic.constants.ProfileCardNumberKey
import com.mochyy.mochymusic.constants.ProfileJoinedEpochDayKey
import com.mochyy.mochymusic.constants.ProfilePicUriKey
import com.mochyy.mochymusic.constants.UsernameKey
import com.mochyy.mochymusic.importer.LocalLibraryScanner
import com.mochyy.mochymusic.ui.screens.setup.onboarding.BlurCapability
import com.mochyy.mochymusic.utils.dataStore
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject
import kotlin.random.Random

/** the profile an earlier run left, for the card at the end of setup */
data class RestoredProfile(val username: String, val photo: String?, val cardNumber: String?, val joinedEpochDay: Long?)

// setup: the terms, reading the music on this phone, the profile card and the tutorial; nothing here goes online
@HiltViewModel
class OnboardingViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scanner: LocalLibraryScanner,
) : ViewModel() {

    /** Set on the Hello page from its frame timings. */
    var blur by mutableStateOf<BlurCapability.Result?>(null)
        private set

    val cardNumber: String = (10_000_000_000L + Random.nextLong(89_999_999_999L)).toString()
    val joinedDateText: String = LocalDate.now().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))

    /** Onboarding can be run again from Settings; start each run clean. */
    fun reset() {
        blur = null
    }

    // ---- the music on this phone ----

    /** true once Mochy may read the phone's audio */
    fun hasMusicAccess(): Boolean = scanner.hasPermission()

    /** the permission was just answered: the library starts filling in straight away when it was allowed */
    fun onMusicAccessResult() {
        scanner.onPermissionChanged()
    }

    // ---- profile ----

    fun saveCard() {
        viewModelScope.launch(Dispatchers.IO) {
            context.dataStore.edit { prefs ->
                prefs[ProfileCardNumberKey] = cardNumber
                prefs[ProfileJoinedEpochDayKey] = LocalDate.now().toEpochDay()
            }
        }
    }

    // ---- terms ----

    fun acceptTerms(version: Int) {
        viewModelScope.launch(Dispatchers.IO) { context.dataStore.edit { it[AppTermsAcceptedKey] = version } }
    }

    // ---- carrying on after a restart part way through setup ----

    // older versions restarted mochy part way through setup, and this file says setup should carry on where it left off instead of starting over
    private val resumeMarker get() = File(context.noBackupFilesDir, ResumeMarkerName)

    /** true when the last run restarted part way through setup */
    suspend fun resumingAfterRestore(): Boolean = withContext(Dispatchers.IO) { resumeMarker.exists() }

    fun finishResume() {
        viewModelScope.launch(Dispatchers.IO) { runCatching { resumeMarker.delete() } }
    }

    suspend fun restoredProfile(): RestoredProfile = withContext(Dispatchers.IO) {
        val prefs = context.dataStore.data.first()
        RestoredProfile(
            username = prefs[UsernameKey].orEmpty(),
            photo = prefs[ProfilePicUriKey]?.takeIf { it.isNotBlank() },
            cardNumber = prefs[ProfileCardNumberKey]?.takeIf { it.isNotBlank() },
            joinedEpochDay = prefs[ProfileJoinedEpochDayKey],
        )
    }

    fun joinedText(epochDay: Long?): String =
        epochDay?.let { LocalDate.ofEpochDay(it).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)) } ?: joinedDateText

    // ---- blur ----

    fun onBlurProbe(probe: BlurCapability.Probe) {
        blur = BlurCapability.decide(context, probe)
    }

    companion object {
        private const val ResumeMarkerName = "onboarding_after_restore"

        /** true when setup was left part way by a restart, so the app opens setup again to finish it */
        fun isResumingAfterRestore(context: Context): Boolean = File(context.noBackupFilesDir, ResumeMarkerName).exists()
    }
}
