package com.wearos.ancsbridge.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import com.wearos.ancsbridge.AncsApplication
import java.io.File

/** 把下載好的安裝檔交給系統。結果由 [InstallResultReceiver] 收到。 */
internal fun installApk(context: Context, apk: File) {
    val installer = context.packageManager.packageInstaller
    // 上次沒有按確認的安裝還占著空間
    installer.mySessions.forEach { installer.abandonSession(it.sessionId) }
    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
        setAppPackageName(context.packageName) // 指定之後，系統會拒絕裝成別的 App
        setSize(apk.length())
        // App 更新自己時可以不必再按確認；系統仍可能要求，所以兩種情況都要處理
        setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
    }
    val id = installer.createSession(params)
    installer.openSession(id).use { session ->
        session.openWrite("app.apk", 0, apk.length()).use { out ->
            apk.inputStream().use { it.copyTo(out) }
            session.fsync(out)
        }
        // 系統要把結果填進這個 Intent，所以必須是可以修改的
        val result = PendingIntent.getBroadcast(
            context,
            id,
            Intent(context, InstallResultReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        session.commit(result.intentSender)
    }
}

class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        (context.applicationContext as AncsApplication).updater.onInstallResult(
            intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE),
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        )
    }
}
