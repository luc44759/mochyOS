// GoogleTranslateEngine.kt

package com.mochyy.mochymusic.lyrics

// mochy is local-only, so there is no online translator: every ask comes back empty and the lyrics stay as they are
object GoogleTranslateEngine {
    @Suppress("UNUSED_PARAMETER")
    suspend fun translate(
        lines: List<String>,
        targetLanguage: String,
        sourceLanguage: String = "auto",
    ): List<String>? = null
}
