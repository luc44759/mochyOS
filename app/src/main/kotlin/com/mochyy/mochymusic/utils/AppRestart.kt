// AppRestart.kt

package com.mochyy.mochymusic.utils

import android.content.Context
import android.content.Intent
import com.mochyy.mochymusic.MainActivity
import com.mochyy.mochymusic.playback.MusicService
import java.io.File
import kotlin.system.exitProcess

// restarts mochy from scratch, for changes like a profile switch or a storage move that only take hold in a fresh process
object AppRestart {
    // folders older versions left behind while unpacking a backup; kept out of profile swaps and cleaned up with storage
    private const val StagingName = "transfer_staging"
    const val DownloadsStagingName = "transfer_staging_download"

    fun stagingDir(context: Context): File = File(context.dataDir, StagingName)

    fun restart(context: Context) {
        context.stopService(Intent(context, MusicService::class.java))
        context.startActivity(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        exitProcess(0)
    }
}
