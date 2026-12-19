// DeviceKind.kt

package com.mochyy.mochymusic.utils

import android.content.Context

// a tv runs the big-screen app
fun Context.isTelevision(): Boolean {
    val modeType = (getSystemService(Context.UI_MODE_SERVICE) as? android.app.UiModeManager)?.currentModeType
    return modeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION ||
        packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
}

// budget android tv sticks and 1-2 gb boxes report themselves as low-ram; tv uses this to trim caches and backdrop sizes
fun Context.isLowRamDevice(): Boolean =
    (getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager)?.isLowRamDevice == true
