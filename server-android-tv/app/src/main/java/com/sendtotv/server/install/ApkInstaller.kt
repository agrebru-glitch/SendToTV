package com.sendtotv.server.install

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.sendtotv.server.App
import com.sendtotv.server.Prefs
import com.sendtotv.server.R
import com.sendtotv.server.SandboxItem
import com.sendtotv.server.SandboxStore
import java.util.concurrent.Executors

/**
 * Установка APK из песочницы через PackageInstaller (сессия).
 * В отличие от ACTION_VIEW на content://, сессия работает на всех ТВ-прошивках
 * (у части нет активити для ACTION_VIEW с APK) и сообщает результат установки.
 */
object ApkInstaller {

    private val io = Executors.newSingleThreadExecutor()

    /** APK, ожидающий выдачи разрешения «неизвестные источники». */
    private var pendingId: String? = null

    fun installedVersion(context: Context, packageName: String?): String? {
        if (packageName == null) return null
        return try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        } catch (e: PackageManager.NameNotFoundException) { null }
    }

    fun launchIntent(context: Context, packageName: String?): Intent? {
        if (packageName == null) return null
        val pm = context.packageManager
        return pm.getLeanbackLaunchIntentForPackage(packageName) ?: pm.getLaunchIntentForPackage(packageName)
    }

    fun install(activity: Activity, item: SandboxItem) {
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            pendingId = item.id
            com.sendtotv.server.TvDialog.show(activity, activity.getString(R.string.install_need_permission_title),
                activity.getString(R.string.install_need_permission_text), listOf(
                    com.sendtotv.server.TvDialog.Option(R.drawable.ic_settings, activity.getString(R.string.install_open_settings)) { openUnknownSourcesSettings(activity) },
                    com.sendtotv.server.TvDialog.Option(R.drawable.ic_close, activity.getString(R.string.cancel)) { pendingId = null }
                ))
            return
        }
        startSession(activity.applicationContext, item)
    }

    /** Вызывать из onResume: если пользователь выдал разрешение — продолжаем установку. */
    fun resumePending(activity: Activity) {
        val id = pendingId ?: return
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) return
        pendingId = null
        SandboxStore.get(activity).find(id)?.let { startSession(activity.applicationContext, it) }
    }

    private fun openUnknownSourcesSettings(activity: Activity) {
        val intents = listOf(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")),
            Intent(Settings.ACTION_SECURITY_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (i in intents) {
            try { activity.startActivity(i); return } catch (e: Exception) { }
        }
        Toast.makeText(activity, R.string.install_settings_missing, Toast.LENGTH_LONG).show()
    }

    private fun startSession(context: Context, item: SandboxItem) {
        val host = App.currentActivity
        val dlg = host?.let {
            val v = com.sendtotv.server.databinding.ViewLoadingBinding.inflate(it.layoutInflater)
            v.loading.setBackgroundResource(R.drawable.bg_panel)
            com.sendtotv.server.Loading.start(v, R.drawable.ic_apps, it.getString(R.string.install_preparing))
            val pad = (40 * it.resources.displayMetrics.density).toInt()
            v.loading.setPadding(pad, pad, pad, pad)
            AlertDialog.Builder(it, R.style.Theme_SendToTV_Dialog).setView(v.root).setCancelable(false).create().also { d ->
                d.show(); d.window?.setBackgroundDrawableResource(android.R.color.transparent)
            }
        } ?: run { Toast.makeText(context, R.string.install_preparing, Toast.LENGTH_SHORT).show(); null }
        val file = SandboxStore.get(context).fileFor(item)
        io.execute {
            try {
                val installer = context.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                item.packageName?.let { params.setAppPackageName(it) }
                params.setSize(file.length())
                val sessionId = installer.createSession(params)
                installer.openSession(sessionId).use { session ->
                    file.inputStream().use { input ->
                        session.openWrite("base.apk", 0, file.length()).use { out ->
                            input.copyTo(out, 256 * 1024)
                            session.fsync(out)
                        }
                    }
                    val intent = Intent(context, InstallResultReceiver::class.java)
                        .putExtra(EXTRA_LABEL, item.displayName)
                        .putExtra(EXTRA_PACKAGE, item.packageName)
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    val pi = PendingIntent.getBroadcast(context, sessionId, intent, flags)
                    session.commit(pi.intentSender)
                }
                App.main.post { try { dlg?.dismiss() } catch (e: Exception) { } }
            } catch (e: Exception) {
                App.main.post { try { dlg?.dismiss() } catch (x: Exception) { } }
                App.main.post {
                    Toast.makeText(context, Prefs.localized(context).getString(R.string.install_failed, e.message ?: describeFailure()), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun describeFailure() = if (Prefs.languageCode == "ru") "ошибка" else "unknown error"

    const val EXTRA_LABEL = "label"
    const val EXTRA_PACKAGE = "pkg"
}

/** Получает статус сессии установки. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val label = intent.getStringExtra(ApkInstaller.EXTRA_LABEL) ?: ""
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm: Intent? = if (Build.VERSION.SDK_INT >= 33)
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                confirm?.let {
                    it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    // системный диалог «Установить?» — открываем поверх текущего экрана
                    val host = App.currentActivity
                    try { (host ?: context).startActivity(it) } catch (e: Exception) { }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                Toast.makeText(context, Prefs.localized(context).getString(R.string.install_success, label), Toast.LENGTH_LONG).show()
                com.sendtotv.server.EventBus.notifyListChanged()
            }
            PackageInstaller.STATUS_FAILURE_ABORTED ->
                Toast.makeText(Prefs.localized(context), R.string.install_aborted, Toast.LENGTH_SHORT).show()
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: describe(status)
                Toast.makeText(context, Prefs.localized(context).getString(R.string.install_failed, msg), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun describe(status: Int) = if (Prefs.languageCode == "en") when (status) {
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "conflict with installed version"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "incompatible device"
        PackageInstaller.STATUS_FAILURE_INVALID -> "invalid APK"
        PackageInstaller.STATUS_FAILURE_STORAGE -> "not enough space"
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "installation blocked"
        else -> "code $status"
    } else when (status) {
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "конфликт с установленной версией (другая подпись?)"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "несовместимо с этим устройством"
        PackageInstaller.STATUS_FAILURE_INVALID -> "повреждённый APK"
        PackageInstaller.STATUS_FAILURE_STORAGE -> "недостаточно места"
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "установка заблокирована"
        else -> "код $status"
    }
}
