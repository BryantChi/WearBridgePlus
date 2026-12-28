package com.wearos.ancsbridge.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import com.wearos.ancsbridge.ui.theme.AncsBridgeTheme
import com.wearos.ancsbridge.viewmodel.MainViewModel

internal val STARTUP_REQUIRED_PERMISSIONS = listOf(
    Manifest.permission.BLUETOOTH_CONNECT,
    Manifest.permission.BLUETOOTH_SCAN,
    Manifest.permission.POST_NOTIFICATIONS,
)

/** 沒有通知權限仍然可以連線（來電畫面照常運作），只有缺少藍牙權限時才不能啟動。 */
internal fun canStartService(missing: List<String>): Boolean =
    missing.all { it == Manifest.permission.POST_NOTIFICATIONS }

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        startIfPossible()
    }

    private val advertisePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) viewModel.pairWithoutApp()
        else viewModel.showPairWithoutAppPermissionDenied()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestPermissionsIfNeeded()

        setContent {
            AncsBridgeTheme {
                MainScreen(
                    viewModel = viewModel,
                    onPairWithoutApp = ::requestAdvertisePermissionAndPair,
                    onFixPermissions = ::openAppSettings
                )
            }
        }
    }

    /**
     * 使用者可能剛從系統設定回來，權限有變動才重新啟動。
     * 不能每次回到前景都啟動：那會讓「中斷連線」在螢幕重新亮起時失效。
     */
    override fun onResume() {
        super.onResume()
        if (missingPermissions() != viewModel.missingPermissions.value) startIfPossible()
    }

    private fun missingPermissions() = STARTUP_REQUIRED_PERMISSIONS.filter {
        ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
    }

    private fun requestPermissionsIfNeeded() {
        startIfPossible()
        val missing = missingPermissions()
        if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
    }

    private fun startIfPossible() {
        val missing = missingPermissions()
        viewModel.setMissingPermissions(missing)
        if (canStartService(missing)) viewModel.startService()
    }

    /** 拒絕過兩次之後系統不會再跳出授權視窗，所以直接帶到這個 App 的系統設定頁。 */
    private fun openAppSettings() {
        startActivity(appDetailsIntent(this))
    }

    private fun requestAdvertisePermissionAndPair() {
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.BLUETOOTH_ADVERTISE
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            viewModel.pairWithoutApp()
        } else {
            advertisePermissionLauncher.launch(Manifest.permission.BLUETOOTH_ADVERTISE)
        }
    }
}
