package com.wearos.ancsbridge.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.health.WorkoutService
import com.wearos.ancsbridge.ui.theme.AncsBridgeTheme
import com.wearos.ancsbridge.viewmodel.MainViewModel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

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
        keepWorkoutInForeground()

        setContent {
            AncsBridgeTheme {
                MainScreen(
                    viewModel = viewModel,
                    startRoute = UPDATE_ROUTE.takeIf { intent.action == ACTION_SHOW_UPDATE && savedInstanceState == null },
                    onPairWithoutApp = ::requestAdvertisePermissionAndPair,
                    onFixPermissions = ::openAppSettings
                )
            }
        }
    }

    /**
     * 運動進行中要有前景服務，關掉螢幕後才收得到資料。系統只允許畫面看得到時啟動它，所以由畫面負責；
     * App 在運動途中被關閉後重開，也會從這裡補上。
     */
    private fun keepWorkoutInForeground() {
        val workouts = (application as AncsApplication).workouts
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                workouts.live.map { it != null }.distinctUntilChanged().collect { running ->
                    if (running) WorkoutService.start(this@MainActivity)
                }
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
        // 點開通知會進到這裡，系統隨後移除那則通知，但不會告訴 App。
        // 使用者可能一直停在畫面上，等到離開才檢查就太晚了
        (application as AncsApplication).messageGroup.checkLater()
    }

    /** 停在畫面上的期間，也可能從通知清單清掉訊息。 */
    override fun onStop() {
        super.onStop()
        (application as AncsApplication).messageGroup.checkLater()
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

    companion object {
        /** 點「有新版本」通知時直接打開更新頁。 */
        const val ACTION_SHOW_UPDATE = "com.wearos.ancsbridge.SHOW_UPDATE"
    }
}
