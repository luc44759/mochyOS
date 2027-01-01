package com.mochyy.mochymusic.ui.screens.launcher

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.mochyy.mochymusic.importer.DeviceMusicScanner

/** Requests the standard runtime permissions together on first initialization, without showing the old setup wizard. */
@Composable
fun RequestStartupPermissions() {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    LaunchedEffect(Unit) {
        val preferences = context.getSharedPreferences("mochyos_initialization", Context.MODE_PRIVATE)
        if (preferences.getBoolean("runtime_permissions_requested", false)) return@LaunchedEffect

        val permissions = buildList {
            add(DeviceMusicScanner.permission)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
        }.distinct().filter { permission ->
            ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED
        }

        preferences.edit().putBoolean("runtime_permissions_requested", true).apply()
        if (permissions.isNotEmpty()) launcher.launch(permissions.toTypedArray())
    }
}
