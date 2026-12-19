// offline mode state shared across playback and lyrics: mochy is a local-only player, so it is always on

package com.mochyy.mochymusic.utils

object OfflineMode {
    // nothing in the app reaches the network; code that used to check this keeps working and never goes online
    val isOn: Boolean get() = true
}
