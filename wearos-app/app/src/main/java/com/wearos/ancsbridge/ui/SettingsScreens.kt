package com.wearos.ancsbridge.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import androidx.wear.compose.navigation.composable
import com.wearos.ancsbridge.R

internal const val SETTINGS_ROUTE = "settings"
private const val ABOUT = "settings/about"

/** 設定相關的所有頁面。 */
internal fun NavGraphBuilder.settingsScreens(nav: NavHostController) {
    composable(SETTINGS_ROUTE) { SettingsMenu(onOpen = nav::navigate) }
    composable(ABOUT) {
        val context = LocalContext.current
        val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
        AboutScreen(version)
    }
}

@Composable
fun SettingsMenu(onOpen: (String) -> Unit) {
    val entries = listOf(
        R.string.settings_about to ABOUT
    )
    WearList(stringResource(R.string.settings)) {
        items(entries) { (label, route) ->
            FilledTonalButton(
                onClick = { onOpen(route) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(label)) }
            )
        }
    }
}

internal fun appDetailsIntent(context: Context) =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))

@Composable
fun AboutScreen(version: String) {
    WearList(stringResource(R.string.settings_about)) {
        listOf(R.string.about_privacy, R.string.about_license).forEach { message(it) }
        item {
            Text(
                stringResource(R.string.about_version, version),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

internal fun ScalingLazyListScope.message(text: Int) = item {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(8.dp)
    )
}
