package com.wearos.ancsbridge.ui

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ancs.AncsService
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

@Suppress("DEPRECATION") // 只查得到自己的服務，正好夠用
private fun Context.isServiceRunning() = getSystemService(ActivityManager::class.java).getRunningServices(Int.MAX_VALUE)
    .any { it.service.className == AncsService::class.java.name }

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

    /** 點了「有新版本」，還沒切換到更新頁。 */
    private var updateRequested by mutableStateOf(false)

    /** 按錶冠離開；按返回或右滑離開時是 false。 */
    private var leftByCrown = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 畫面因語言等設定改變而重建時，拿到的還是同一個 Intent，不能又跳回更新頁
        updateRequested = savedInstanceState == null && intent.has(EXTRA_SHOW_UPDATE)

        requestPermissionsIfNeeded()
        keepWorkoutInForeground()

        setContent {
            AncsBridgeTheme {
                MainScreen(
                    viewModel = viewModel,
                    updateRequested = updateRequested,
                    onUpdateShown = { updateRequested = false },
                    onDisconnect = {
                        disconnected = true
                        viewModel.disconnect()
                    },
                    onReconnect = {
                        disconnected = false
                        viewModel.reconnect()
                    },
                    onPairWithoutApp = ::requestAdvertisePermissionAndPair,
                    onFixPermissions = ::openAppSettings
                )
            }
        }
    }

    /**
     * App 已經開著時，點通知或從清單打開會進到這裡，不會執行 onCreate。
     *
     * 點通知時，按過「中斷連線」或服務沒在執行才要求連線。其他時候服務本來就在等 iPhone，每多要求一次就多
     * 主動連一次，小米 Watch 5 連續太多次沒有回應，藍牙會卡住。
     *
     * 從清單回來時，按過「中斷連線」而且當初由通知打開的畫面才重新連線，和 1.0.12 一樣。那時這種畫面
     * 按返回就會關閉，下一個由清單打開；現在會留著，所以要換掉記住的 Intent。按錶冠離開則不會關閉。
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.has(EXTRA_FROM_NOTIFICATION)) {
            if (disconnected || !isServiceRunning()) requestPermissionsIfNeeded()
        } else if (this.intent.has(EXTRA_FROM_NOTIFICATION)) {
            if (disconnected) requestPermissionsIfNeeded()
            if (!leftByCrown) setIntent(intent)
        }
        if (intent.has(EXTRA_SHOW_UPDATE)) updateRequested = true
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        leftByCrown = true
    }

    private fun Intent.has(extra: String) = getBooleanExtra(extra, false)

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
        leftByCrown = false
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
        if (canStartService(missing)) {
            disconnected = false
            viewModel.startService()
        }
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
        /**
         * 使用者按了「中斷連線」，之後還沒有要求重新連線。連線狀態看不出來：關過藍牙就不是 Idle 了。
         * 不必存檔：行程結束後，服務重新啟動時本來就會自己重新連線。
         */
        private var disconnected = false

        private const val EXTRA_FROM_NOTIFICATION = "from_notification"
        private const val EXTRA_SHOW_UPDATE = "show_update"

        /**
         * 通知用來打開 App 的 Intent，內容和 App 清單用的相同，系統才會回到原本的畫面。
         * 不同的話，權限視窗蓋在上面時會再疊一個畫面。
         *
         * @param showUpdate 直接打開更新頁。系統比對時不看附加資料，所以這種 PendingIntent 要用自己的編號
         */
        fun openIntent(context: Context, showUpdate: Boolean = false): Intent =
            Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .putExtra(EXTRA_FROM_NOTIFICATION, true)
                .apply { if (showUpdate) putExtra(EXTRA_SHOW_UPDATE, true) }
    }
}
