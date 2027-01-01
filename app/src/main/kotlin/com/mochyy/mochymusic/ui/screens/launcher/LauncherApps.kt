package com.mochyy.mochymusic.ui.screens.launcher

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.app.role.RoleManager
import android.os.Build
import android.provider.Settings
import android.graphics.drawable.Drawable
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class LauncherApp(
    val packageName: String,
    val label: String,
    val icon: Drawable,
)

/** Small local store for the packages pinned to the Library. */
object PinnedAppsStore {
    private const val PreferencesName = "mochyos_launcher"
    private const val PinnedPackagesKey = "pinned_packages"
    private val packages = MutableStateFlow<List<String>>(emptyList())

    fun observe() = packages.asStateFlow()

    fun refresh(context: Context) {
        val saved = context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
            .getString(PinnedPackagesKey, "")
            .orEmpty()
            .split('\n')
            .filter(String::isNotBlank)
            .distinct()
        packages.value = saved
    }

    fun setPinned(context: Context, packageName: String, pinned: Boolean) {
        val current = packages.value.toMutableList()
        if (pinned) {
            if (packageName !in current) current += packageName
        } else {
            current.removeAll { it == packageName }
        }
        packages.value = current
        context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
            .edit()
            .putString(PinnedPackagesKey, current.joinToString("\n"))
            .apply()
    }
}

internal fun loadLauncherApps(context: Context): List<LauncherApp> {
    val packageManager = context.packageManager
    val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return runCatching {
        packageManager.queryIntentActivities(launcherIntent, 0)
            .asSequence()
            .filter { it.activityInfo.packageName != context.packageName }
            .distinctBy { it.activityInfo.packageName }
            .mapNotNull { resolved ->
                val appInfo = resolved.activityInfo.applicationInfo
                runCatching {
                    LauncherApp(
                        packageName = appInfo.packageName,
                        label = packageManager.getApplicationLabel(appInfo).toString(),
                        icon = packageManager.getApplicationIcon(appInfo),
                    )
                }.getOrNull()
            }
            .sortedBy { it.label.lowercase() }
            .toList()
    }.getOrDefault(emptyList())
}

internal fun findLauncherApp(context: Context, packageName: String): LauncherApp? {
    val packageManager = context.packageManager
    return runCatching {
        val info = packageManager.getApplicationInfo(packageName, 0)
        LauncherApp(
            packageName = packageName,
            label = packageManager.getApplicationLabel(info).toString(),
            icon = packageManager.getApplicationIcon(info),
        )
    }.getOrNull()
}

internal fun launchApp(context: Context, packageName: String) {
    val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

internal fun openAppInfo(context: Context, packageName: String) {
    val intent = Intent(
        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", packageName, null),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

internal fun requestUninstall(context: Context, packageName: String) {
    val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

private fun isDefaultHomeApp(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
        runCatching {
            context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_HOME) == true
        }.getOrDefault(false)

private fun requestDefaultHomeApp(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val roleManager = context.getSystemService(RoleManager::class.java)
        if (roleManager?.isRoleAvailable(RoleManager.ROLE_HOME) == true &&
            !roleManager.isRoleHeld(RoleManager.ROLE_HOME)
        ) {
            runCatching { context.startActivity(roleManager.createRequestRoleIntent(RoleManager.ROLE_HOME)) }
        }
    } else {
        runCatching { context.startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}

@Composable
fun AppsScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var apps by remember { mutableStateOf(emptyList<LauncherApp>()) }
    var isDefaultHome by remember { mutableStateOf(isDefaultHomeApp(context)) }
    var selectedApp by remember { mutableStateOf<LauncherApp?>(null) }
    val pinned by PinnedAppsStore.observe().collectAsState()

    fun reload() {
        apps = loadLauncherApps(context)
        isDefaultHome = isDefaultHomeApp(context)
        PinnedAppsStore.refresh(context)
    }

    LaunchedEffect(Unit) { reload() }
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) reload()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 28.dp, bottom = 12.dp)) {
            Text(
                text = "Apps",
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Installed applications",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (!isDefaultHome) {
                TextButton(
                    onClick = { requestDefaultHomeApp(context) },
                    modifier = Modifier.padding(top = 6.dp),
                ) {
                    Text("Set as default launcher")
                }
            }
        }
        if (apps.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No launchable apps found", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 140.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(apps, key = { it.packageName }) { app ->
                    LauncherAppRow(
                        app = app,
                        subtitle = app.packageName,
                        onClick = { launchApp(context, app.packageName) },
                        onLongClick = { selectedApp = app },
                    )
                }
            }
        }
    }

    selectedApp?.let { app ->
        val isPinned = app.packageName in pinned
        AlertDialog(
            onDismissRequest = { selectedApp = null },
            title = { Text(app.label) },
            text = { Text(app.packageName, color = MaterialTheme.colorScheme.onSurfaceVariant) },
            confirmButton = {
                TextButton(onClick = {
                    PinnedAppsStore.setPinned(context, app.packageName, !isPinned)
                    selectedApp = null
                }) { Text(if (isPinned) "Unpin" else "Pin") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = {
                        openAppInfo(context, app.packageName)
                        selectedApp = null
                    }) { Text("App info") }
                    TextButton(onClick = {
                        requestUninstall(context, app.packageName)
                        selectedApp = null
                    }) { Text("Uninstall") }
                }
            },
        )
    }
}

@Composable
internal fun LauncherAppRow(
    app: LauncherApp,
    subtitle: String? = null,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val iconBitmap = remember(app.packageName, app.icon) {
        runCatching { app.icon.toBitmap(96, 96).asImageBitmap() }.getOrNull()
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (iconBitmap != null) {
            Image(bitmap = iconBitmap, contentDescription = null, modifier = Modifier.size(42.dp))
        } else {
            Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                Text(app.label.take(1), fontWeight = FontWeight.Bold)
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = app.label,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun PinnedAppsSection(onAppLongPress: (LauncherApp) -> Unit) {
    val context = LocalContext.current
    val pinned by PinnedAppsStore.observe().collectAsState()
    val apps = remember(pinned) { pinned.mapNotNull { findLauncherApp(context, it) } }

    // Drop entries for applications that were uninstalled outside MochyOS.
    LaunchedEffect(pinned, apps.size) {
        val valid = apps.map { it.packageName }.toSet()
        pinned.filterNot { it in valid }.forEach { PinnedAppsStore.setPinned(context, it, false) }
    }

    if (apps.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "Pinned apps",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 6.dp),
            )
            apps.forEach { app ->
                LauncherAppRow(
                    app = app,
                    onClick = { launchApp(context, app.packageName) },
                    onLongClick = { onAppLongPress(app) },
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }
        }
    }
}

@Composable
internal fun PinnedAppActionsDialog(app: LauncherApp?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val pinned by PinnedAppsStore.observe().collectAsState()
    if (app == null) return
    val isPinned = app.packageName in pinned
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(app.label) },
        text = { Text(app.packageName, color = MaterialTheme.colorScheme.onSurfaceVariant) },
        confirmButton = {
            TextButton(onClick = { PinnedAppsStore.setPinned(context, app.packageName, !isPinned); onDismiss() }) {
                Text(if (isPinned) "Unpin" else "Pin")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { openAppInfo(context, app.packageName); onDismiss() }) { Text("App info") }
                TextButton(onClick = { requestUninstall(context, app.packageName); onDismiss() }) { Text("Uninstall") }
            }
        },
    )
}
