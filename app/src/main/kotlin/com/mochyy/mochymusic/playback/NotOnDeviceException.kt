// NotOnDeviceException.kt

package com.mochyy.mochymusic.playback

import java.io.IOException

/** A song whose audio isn't on this phone; mochy is local-only, so it's skipped instead of fetched. */
class NotOnDeviceException(
    message: String = "This song isn't on the device",
) : IOException(message)
