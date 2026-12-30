package com.wearos.ancsbridge

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import com.wearos.ancsbridge.ancs.AncsService
import com.wearos.ancsbridge.ancs.MessageGroup
import com.wearos.ancsbridge.ble.AncsAdvertiser
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ble.PairedIPhone
import com.wearos.ancsbridge.diagnostics.Diagnostics
import com.wearos.ancsbridge.diagnostics.DiagnosticsStore
import com.wearos.ancsbridge.health.BackgroundRecording
import com.wearos.ancsbridge.health.HealthDatabase
import com.wearos.ancsbridge.health.HealthProvider
import com.wearos.ancsbridge.health.HealthServicesProvider
import com.wearos.ancsbridge.health.Recording
import com.wearos.ancsbridge.health.WorkoutController
import com.wearos.ancsbridge.health.sync.HealthSync
import com.wearos.ancsbridge.health.sync.SyncSettings
import com.wearos.ancsbridge.health.sync.SyncStatus
import com.wearos.ancsbridge.health.sync.WatchInfo
import com.wearos.ancsbridge.notification.NotificationHistory
import com.wearos.ancsbridge.notification.NotificationSettings
import com.wearos.ancsbridge.notification.NotificationSettingsStore
import com.wearos.ancsbridge.notification.VibrationStyle
import com.wearos.ancsbridge.update.ReleaseServer
import com.wearos.ancsbridge.update.UpdateJob
import com.wearos.ancsbridge.update.UpdateMode
import com.wearos.ancsbridge.update.Updater
import com.wearos.ancsbridge.update.installApk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.random.Random

/** 整個 App 共用的狀態放在這裡，服務與畫面看到的才會是同一份。 */
open class AncsApplication : Application() {

    val notificationSettings by lazy {
        NotificationSettingsStore(getSharedPreferences(NotificationSettingsStore.PREFS_NAME, MODE_PRIVATE))
    }
    val history = NotificationHistory()

    /** 用到時才讀檔：背景更新檢查等工作也會讓 App 啟動，那時用不到。 */
    @OptIn(ExperimentalCoroutinesApi::class)
    val diagnostics by lazy {
        val oneAtATime = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
        // 這個資料夾不會進入系統備份或裝置轉移
        Diagnostics(store = DiagnosticsStore(File(noBackupFilesDir, "connection_log"), oneAtATime))
    }
    val messageGroup by lazy { MessageGroup(this) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** 健康資料庫的讀寫一次只跑一件，寫入順序才不會顛倒。 */
    @OptIn(ExperimentalCoroutinesApi::class)
    val healthDispatcher = Dispatchers.IO.limitedParallelism(1)

    val advertiser by lazy { AncsAdvertiser(this) }

    val healthProvider: HealthProvider by lazy { createHealthProvider() }
    val healthDatabase by lazy { HealthDatabase(this) }
    val backgroundRecording by lazy {
        BackgroundRecording(
            getSharedPreferences("health", MODE_PRIVATE),
            capabilities = { healthProvider.capabilities() },
            register = { healthProvider.registerPassive(it) },
            unregister = { healthProvider.unregisterPassive() }
        )
    }
    val workouts by lazy { WorkoutController(healthProvider, healthDatabase, scope, healthDispatcher) }

    val healthSync by lazy {
        HealthSync(
            link = AncsService.sharedHealthLink,
            database = healthDatabase,
            settings = SyncSettings(this),
            watch = WatchInfo(
                Build.MANUFACTURER, Build.MODEL, packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
            ),
            // 沒有在記錄心率時不會有累積的資料，不必叫醒健康服務
            refresh = { if (Recording.HEART_RATE in backgroundRecording.enabled.value) healthProvider.refreshPassive() },
            record = { diagnostics.record(it) },
            scope = scope,
            io = healthDispatcher,
            newSession = { Random.nextLong(1L shl 32) }
        )
    }

    private val _isClearing = MutableStateFlow(false)

    /** 正在清除所有資料。結束後，沒有完成的話同步狀態會是 [SyncStatus.NotCleared]，App 重新啟動後仍然知道。 */
    val isClearing: StateFlow<Boolean> = _isClearing.asStateFlow()

    val updater by lazy {
        Updater(
            this,
            ReleaseServer(),
            Dispatchers.IO,
            install = { installApk(this, it) },
            mayInstall = { packageManager.canRequestPackageInstalls() },
            isBusy = { workouts.live.value != null }
        )
    }

    /** 健康資料的來源只在這裡決定，換成其他來源時不必改畫面與儲存。 */
    protected open fun createHealthProvider(): HealthProvider = HealthServicesProvider(this)

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        // 開機時 BootReceiver 也會讓這裡執行一次
        scope.launch { backgroundRecording.restore() }
        scope.launch { workouts.recover() }
        healthSync.start()
        UpdateJob.sync(this, updater.mode.value)
    }

    /**
     * 只給測試收尾用。手錶上系統不會呼叫，行程會直接結束，所以正式的行為不能依賴它。
     * 測試時很多個 App 先後在同一個行程，舊的不停止就會搶走後面測試的健康通道。
     */
    override fun onTerminate() {
        super.onTerminate()
        scope.cancel()
    }

    /** 離開更新頁之後，檢查與下載仍然要繼續，所以不跟著畫面結束。 */
    fun update(action: suspend Updater.() -> Unit) {
        scope.launch { updater.action() }
    }

    fun setUpdateMode(mode: UpdateMode) {
        updater.setMode(mode)
        UpdateJob.sync(this, mode)
    }

    /** @param then 做完 [block] 之後才在主執行緒執行 */
    fun onHealthThread(then: () -> Unit = {}, block: () -> Unit) {
        scope.launch(healthDispatcher) {
            block()
            withContext(Dispatchers.Main) { then() }
        }
    }

    fun stopRecording(item: Recording) {
        scope.launch { if (!backgroundRecording.disable(setOf(item))) backgroundRecording.restore() }
    }

    /** 使用者收回其中一項權限時，系統會停掉整個註冊；還有權限的項目要重新註冊。 */
    fun stopRecordingsWithoutPermission() {
        val lost = Recording.entries.filter { item ->
            item.permissions.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        }
        scope.launch {
            backgroundRecording.disable(lost.toSet())
            backgroundRecording.restore()
        }
    }

    /** 切換手錶語言時，更新系統設定裡顯示的頻道名稱。 */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        createNotificationChannels()
    }

    fun setVibration(style: VibrationStyle) {
        notificationSettings.update { it.copy(vibration = style) }
        createNotificationChannels()
        // 刪除原本的頻道時，系統會一併清掉它的訊息，而且不會告訴 App
        messageGroup.checkLater()
    }

    fun changeNotificationSettings(changed: NotificationSettings) {
        // 隱藏得比原本多時，已經以完整內容記下的通知也要清掉，不能還留在「最近的通知」裡
        val hidesMore = changed.privacy > notificationSettings.settings.value.privacy
        notificationSettings.update { changed }
        if (hidesMore || !changed.keepHistory) history.clear()
    }

    /**
     * 刪除這個 App 存下的所有資料，包括記住的 iPhone 位址。系統的藍牙配對要由使用者自己解除。
     * 健康資料要等一下才會刪完，畫面關掉也會繼續，結果見 [isClearing]。還在清除時再呼叫沒有作用。
     */
    fun clearAllData() {
        if (_isClearing.value) return
        _isClearing.value = true
        // 先中斷連線：還連著的話，服務會馬上把 iPhone 位址存回去。
        // 沒有藍牙權限時服務不可能連著，而且系統不允許它啟動，硬要啟動會閃退
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
            startService(Intent(this, AncsService::class.java).setAction(AncsService.ACTION_DISCONNECT))
        }
        history.clear()
        diagnostics.clear()
        notificationSettings.clear()
        PairedIPhone.forget(this)
        updater.clear()
        UpdateJob.sync(this, updater.mode.value)
        // 停止記錄要等系統回應，這段時間 App 可能被結束，所以先記下還沒完成；同步也要現在就停，不能等到要刪除時
        SyncSettings(this).startClearing()
        healthSync.disable()
        scope.launch {
            try {
                // 先停止量測再刪除，否則剛刪完又寫進新的一筆
                backgroundRecording.disable(Recording.entries.toSet())
                workouts.discard()
                // 一定要在裡面刪除，見 HealthSync.clear
                healthSync.clear { healthDatabase.clear() }
            } finally {
                _isClearing.value = false
            }
        }
        createNotificationChannels()
        messageGroup.checkLater() // 理由同 setVibration：震動方式回到預設，原本的頻道會被刪除
    }

    private fun createNotificationChannels() {
        val manager = getSystemService(NotificationManager::class.java)

        // Delete ALL old channel versions so settings take effect.
        // Android caches channel settings permanently once created.
        val oldVersions = listOf("", "_v2", "_v3", "_v4", "_v5", "_v6")
        val channelNames = listOf(
            "ancs_service", "ancs_incoming_call", "ancs_messages",
            "ancs_email", "ancs_social", "ancs_schedule", "ancs_other"
        )
        for (v in oldVersions) {
            for (name in channelNames) {
                manager.deleteNotificationChannel("$name$v")
            }
        }

        fun channel(id: String, name: Int, description: Int, importance: Int) =
            NotificationChannel(id, getString(name), importance).also { it.description = getString(description) }

        val high = NotificationManager.IMPORTANCE_HIGH
        val low = NotificationManager.IMPORTANCE_LOW

        manager.createNotificationChannel(
            channel(CHANNEL_SERVICE, R.string.channel_service, R.string.channel_service_desc, low)
        )
        manager.createNotificationChannel(
            channel(CHANNEL_INCOMING_CALL, R.string.channel_calls, R.string.channel_calls_desc, high).apply {
                setBypassDnd(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
        )
        manager.createNotificationChannel(
            channel(CHANNEL_MEDIA, R.string.channel_media, R.string.channel_media_desc, low)
        )
        manager.createNotificationChannel(
            channel(CHANNEL_QUIET, R.string.channel_quiet, R.string.channel_quiet_desc, low)
        )

        manager.createNotificationChannel(
            channel(CHANNEL_WORKOUT, R.string.channel_workout, R.string.channel_workout_desc, low)
        )

        // Channels use system defaults for vibration and sound — this ensures
        // the app respects the user's watch-level vibration/sound settings and
        // gets proper heads-up/overlay display.
        // 只有使用者選了自訂震動時才指定節奏。頻道建立後震動就不能改，所以每種節奏用不同的頻道 ID。
        val selected = notificationSettings.settings.value.vibration
        val alerting = listOf(
            Triple(CHANNEL_MESSAGES, R.string.channel_messages, R.string.channel_messages_desc),
            Triple(CHANNEL_EMAIL, R.string.channel_email, R.string.channel_email_desc),
            Triple(CHANNEL_SOCIAL, R.string.channel_social, R.string.channel_social_desc),
            Triple(CHANNEL_SCHEDULE, R.string.channel_schedule, R.string.channel_schedule_desc),
            Triple(CHANNEL_OTHER, R.string.channel_other, R.string.channel_other_desc)
        )
        for ((base, name, description) in alerting) {
            VibrationStyle.entries.filter { it != selected }.forEach { other ->
                manager.deleteNotificationChannel(alertChannelId(base, other))
            }
            manager.createNotificationChannel(
                channel(alertChannelId(base, selected), name, description, high).apply {
                    if (base == CHANNEL_SCHEDULE) setBypassDnd(true)
                    selected.pattern?.let {
                        enableVibration(true)
                        vibrationPattern = it
                    }
                }
            )
        }
    }

    companion object {
        // Channel IDs are versioned — bump the suffix when changing channel settings
        // because Android caches channel settings permanently once created.
        private const val CHANNEL_VERSION = "v7"
        const val CHANNEL_SERVICE = "ancs_service_$CHANNEL_VERSION"
        const val CHANNEL_INCOMING_CALL = "ancs_incoming_call_$CHANNEL_VERSION"
        const val CHANNEL_MESSAGES = "ancs_messages_$CHANNEL_VERSION"
        const val CHANNEL_EMAIL = "ancs_email_$CHANNEL_VERSION"
        const val CHANNEL_SOCIAL = "ancs_social_$CHANNEL_VERSION"
        const val CHANNEL_SCHEDULE = "ancs_schedule_$CHANNEL_VERSION"
        const val CHANNEL_OTHER = "ancs_other_$CHANNEL_VERSION"
        const val CHANNEL_MEDIA = "ancs_media_$CHANNEL_VERSION"
        const val CHANNEL_WORKOUT = "ancs_workout_$CHANNEL_VERSION"
        const val CHANNEL_QUIET = "ancs_quiet_$CHANNEL_VERSION"

        fun alertChannelId(base: String, vibration: VibrationStyle): String =
            if (vibration == VibrationStyle.SYSTEM) base else "${base}_${vibration.name.lowercase()}"

        fun channelForCategory(categoryId: Int): String = when (categoryId) {
            AncsConstants.CATEGORY_INCOMING_CALL -> CHANNEL_INCOMING_CALL
            AncsConstants.CATEGORY_MISSED_CALL -> CHANNEL_MESSAGES
            AncsConstants.CATEGORY_VOICEMAIL -> CHANNEL_MESSAGES
            AncsConstants.CATEGORY_SOCIAL -> CHANNEL_SOCIAL
            AncsConstants.CATEGORY_SCHEDULE -> CHANNEL_SCHEDULE
            AncsConstants.CATEGORY_EMAIL -> CHANNEL_EMAIL
            AncsConstants.CATEGORY_NEWS -> CHANNEL_OTHER
            AncsConstants.CATEGORY_HEALTH_FITNESS -> CHANNEL_OTHER
            AncsConstants.CATEGORY_BUSINESS_FINANCE -> CHANNEL_OTHER
            AncsConstants.CATEGORY_LOCATION -> CHANNEL_OTHER
            AncsConstants.CATEGORY_ENTERTAINMENT -> CHANNEL_OTHER
            else -> CHANNEL_OTHER
        }
    }
}
