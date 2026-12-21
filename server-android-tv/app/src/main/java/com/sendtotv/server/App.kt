package com.sendtotv.server

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import com.sendtotv.server.browser.BrowserActivity
import com.sendtotv.server.docs.DocumentActivity
import com.sendtotv.server.install.ApkInstaller
import com.sendtotv.server.player.VideoPlayerActivity
import com.sendtotv.server.viewer.PhotoViewerActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class App : Application() {

    override fun onCreate() {
        super.onCreate()
        instance = this
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) {
                currentActivity = a
                com.sendtotv.server.http.ServerService.onVisible(a)
            }
            override fun onActivityPaused(a: Activity) { }
            override fun onActivityDestroyed(a: Activity) { live.remove(a); if (currentActivity === a) currentActivity = null }
            override fun onActivityCreated(a: Activity, b: Bundle?) { live.add(a) }
            override fun onActivityStarted(a: Activity) { started++ }
            override fun onActivityStopped(a: Activity) {
                started--
                if (started == 0) com.sendtotv.server.http.ServerService.onHidden()
            }
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) { }
        })

        // Команды «показать на ТВ» обрабатываются на уровне приложения, а не MainActivity:
        // раньше, если MainActivity была уничтожена (или открыт плеер), команда терялась.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope.launch {
            EventBus.showRequests.collect { req ->
                if (isVisible) SandboxStore.get(this@App).find(req.id)?.let { Navigator.open(currentActivity, it, req.player, fromRemote = true) }
            }
        }
        scope.launch {
            EventBus.itemAdded.collect { item ->
                if (isVisible && Prefs.autoOpen && item.folder == null && item.category in setOf(Category.PHOTOS, Category.VIDEOS, Category.LINKS, Category.DOCS)) {
                    Navigator.open(currentActivity, item, null, fromRemote = true)
                }
            }
        }
        Cleanup.run(this)
        if (Prefs.adblock) com.sendtotv.server.browser.AdBlock.autoUpdateIfDue(this)
    }

    companion object {
        lateinit var instance: App
            private set
        val main = Handler(Looper.getMainLooper())
        /** Все созданные экраны приложения (для «закрыть всё» и замены просмотрщика). */
        val live = java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(java.util.WeakHashMap<Activity, Boolean>()))
        @Volatile var started = 0
            private set
        /** Приложение на экране (иначе Android 10+ не даст открыть просмотрщик из фона). */
        val isVisible: Boolean get() = started > 0
        @Volatile private var current = java.lang.ref.WeakReference<Activity>(null)
        var currentActivity: Activity?
            get() = current.get()
            private set(value) { current = java.lang.ref.WeakReference(value) }
    }
}

/** Пользовательские настройки. */
object Prefs {
    private val sp: SharedPreferences by lazy { App.instance.getSharedPreferences("settings", Context.MODE_PRIVATE) }

    var language: String
        get() = sp.getString("language", "") ?: ""
        set(value) { sp.edit().putString("language", value).apply() }

    val languageCode: String get() = language.ifEmpty {
        if (App.instance.resources.configuration.locales[0].language == "ru") "ru" else "en"
    }

    fun localized(base: Context): Context {
        val config = android.content.res.Configuration(base.resources.configuration)
        config.setLocale(java.util.Locale.forLanguageTag(languageCode))
        return base.createConfigurationContext(config)
    }

    var deviceName: String
        get() = sp.getString("deviceName", null)?.takeIf { it.isNotBlank() } ?: systemName()
        set(v) = sp.edit().putString("deviceName", v.trim()).apply()

    var autoOpen: Boolean
        get() = sp.getBoolean("autoOpen", false)
        set(v) = sp.edit().putBoolean("autoOpen", v).apply()

    /** ask | builtin | vlc */
    var player: String
        get() = sp.getString("player", "ask") ?: "ask"
        set(v) = sp.edit().putString("player", v).apply()

    var desktopMode: Boolean
        get() = sp.getBoolean("desktopMode", true)
        set(v) = sp.edit().putBoolean("desktopMode", v).apply()

    /** 0 — медленно, 1 — обычно, 2 — быстро */
    var cursorSpeed: Int
        get() = sp.getInt("cursorSpeed", 1)
        set(v) = sp.edit().putInt("cursorSpeed", v).apply()

    /** 0 — не удалять */
    var cleanupDays: Int
        get() = sp.getInt("cleanupDays", 0)
        set(v) = sp.edit().putInt("cleanupDays", v).apply()

    var runInBackground: Boolean
        get() = sp.getBoolean("background", false)
        set(v) {
            sp.edit().putBoolean("background", v).apply()
            App.currentActivity?.takeIf { App.isVisible }?.let { com.sendtotv.server.http.ServerService.onVisible(it) }
        }


    /** graphite | midnight | black */
    var theme: String
        get() = sp.getString("theme", "black") ?: "black"
        set(v) = sp.edit().putString("theme", v).apply()

    /** Акцент для темы «Чёрная»: Blue, Violet, Green, Orange, Pink, Red, Teal, Yellow */
    var accent: String
        get() = sp.getString("accent", "Blue") ?: "Blue"
        set(v) = sp.edit().putString("accent", v).apply()

    /** Каталог, внутри которого лежит sandbox/. null — внутренняя память приложения. */
    var sandboxPath: String?
        get() = sp.getString("sandboxPath", null)
        set(v) = sp.edit().putString("sandboxPath", v).apply()

    var adblock: Boolean
        get() = sp.getBoolean("adblock", true)
        set(v) = sp.edit().putBoolean("adblock", v).apply()

    var adblockAutoUpdate: Boolean
        get() = sp.getBoolean("adblockAuto", true)
        set(v) = sp.edit().putBoolean("adblockAuto", v).apply()

    var adblockUpdatedAt: Long
        get() = sp.getLong("adblockUpdatedAt", 0L)
        set(v) = sp.edit().putLong("adblockUpdatedAt", v).apply()

    var saver: String
        get() = sp.getString("saver", "clock") ?: "clock"
        set(v) = sp.edit().putString("saver", v).apply()

    var idleMinutes: Int
        get() = sp.getInt("idleMinutes", 3).coerceIn(1, 30)
        set(v) = sp.edit().putInt("idleMinutes", v).apply()

    var animations: Boolean
        get() = sp.getBoolean("animations", true)
        set(v) = sp.edit().putBoolean("animations", v).apply()

    var connectHintHidden: Boolean
        get() = sp.getBoolean("connectHintHidden", false)
        set(v) = sp.edit().putBoolean("connectHintHidden", v).apply()

    var browserHome: String
        get() = sp.getString("browserHome", null) ?: "http://127.0.0.1:8570/start.html"
        set(v) = sp.edit().putString("browserHome", v).apply()

    private fun systemName(): String =
        try { Settings.Global.getString(App.instance.contentResolver, "device_name") } catch (e: Exception) { null }
            ?.takeIf { it.isNotBlank() } ?: Build.MODEL ?: "Android TV"
}

/** Автоочистка старых файлов (настройка «Удалять старые файлы»). */
object Cleanup {
    fun run(context: Context) {
        val days = Prefs.cleanupDays
        if (days <= 0) return
        val border = System.currentTimeMillis() - days * 24L * 3600 * 1000
        val store = SandboxStore.get(context)
        store.list().filter { it.addedAtMs in 1 until border }.forEach { store.delete(it.id) }
    }
}

/** Открытие элемента песочницы нужным экраном. */
object Navigator {

    fun isVlcInstalled(context: Context): Boolean = try {
        context.packageManager.getPackageInfo(VLC, 0); true
    } catch (e: PackageManager.NameNotFoundException) { false }

    /**
     * [host] — текущая activity (для диалогов); если null, экраны запускаются из контекста
     * приложения (может не сработать на Android 10+, если приложение свёрнуто).
     */
    /** Можно ли сейчас показать что-то на экране ТВ. */
    fun canShow(): Boolean = App.isVisible && App.currentActivity?.isFinishing == false

    /**
     * Закрывает открытые просмотрщики (видео, фото, документ, браузер) и возвращает
     * на главный экран. [except] — класс экрана, который сейчас откроется заново.
     */
    fun closeViewers(except: Class<*>? = null) {
        App.live.toList().forEach { a ->
            if (a !is MainActivity && a !is com.sendtotv.server.settings.SettingsActivity && a.javaClass != except) a.finish()
        }
    }

    /** Нажатие клавиши пульта в текущий экран SendToTV (тачпад клиента вне браузера). */
    fun injectKey(key: String): Boolean {
        val code = when (key) {
            "up" -> android.view.KeyEvent.KEYCODE_DPAD_UP
            "down" -> android.view.KeyEvent.KEYCODE_DPAD_DOWN
            "left" -> android.view.KeyEvent.KEYCODE_DPAD_LEFT
            "right" -> android.view.KeyEvent.KEYCODE_DPAD_RIGHT
            "ok", "enter" -> android.view.KeyEvent.KEYCODE_DPAD_CENTER
            "back" -> android.view.KeyEvent.KEYCODE_BACK
            "menu" -> android.view.KeyEvent.KEYCODE_MENU
            "playpause" -> android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            else -> return false
        }
        if (!App.isVisible) return false
        App.main.post {
            val a = App.currentActivity ?: return@post
            if (a is MainActivity && code == android.view.KeyEvent.KEYCODE_BACK && a.isMenuFocused() && !IdleScreen.active) return@post
            val now = android.os.SystemClock.uptimeMillis()
            a.dispatchKeyEvent(android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_DOWN, code, 0))
            a.dispatchKeyEvent(android.view.KeyEvent(now, now + 30, android.view.KeyEvent.ACTION_UP, code, 0))
        }
        return true
    }

    fun goHome() {
        closeViewers()
        val ctx: Context = App.currentActivity ?: App.instance
        start(ctx, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    fun open(host0: Activity?, item: SandboxItem, player: String?, fromRemote: Boolean) {
        // новый файл заменяет открытый, а не ложится стопкой поверх (было: фото → видео → «стоп» → снова фото)
        val target: Class<*>? = when (item.category) {
            Category.PHOTOS -> PhotoViewerActivity::class.java
            Category.DOCS -> DocumentActivity::class.java
            Category.LINKS -> BrowserActivity::class.java
            Category.VIDEOS, Category.AUDIO -> VideoPlayerActivity::class.java
            Category.APPS -> null
        }
        if (target != null) closeViewers(except = target)
        // если хост — закрываемый просмотрщик, диалоги и запуск делаем от главного экрана
        val host = host0?.takeUnless { it.isFinishing } ?: App.live.firstOrNull { it is MainActivity && !it.isFinishing }
        val ctx: Context = host ?: App.instance
        when (item.category) {
            Category.PHOTOS -> start(ctx, PhotoViewerActivity.intent(ctx, item.id))
            Category.DOCS -> start(ctx, DocumentActivity.intent(ctx, item.id))
            Category.LINKS -> item.url?.let { start(ctx, BrowserActivity.intent(ctx, it)) }
            Category.APPS -> if (host != null) ApkInstaller.install(host, item)
            Category.VIDEOS, Category.AUDIO -> {
                val choice = player ?: Prefs.player
                when {
                    choice == "vlc" && isVlcInstalled(ctx) -> openInVlc(ctx, item)
                    choice == "ask" && host != null && isVlcInstalled(ctx) -> chooser(host, item)
                    else -> start(ctx, VideoPlayerActivity.intent(ctx, item.id))
                }
            }
        }
    }

    /** «Чем открыть?» с флажком «Запомнить выбор» — выбор сохраняется в настройках (их можно поменять там). */
    private fun chooser(host: Activity, item: SandboxItem) {
        val remember = TvDialog.Remember(host.getString(R.string.remember_choice))
        TvDialog.show(host, host.getString(R.string.open_with_title), item.displayName, listOf(
            TvDialog.Option(R.drawable.ic_play, host.getString(R.string.player_builtin)) {
                if (remember.checked) Prefs.player = "builtin"
                start(host, VideoPlayerActivity.intent(host, item.id))
            },
            TvDialog.Option(R.drawable.ic_vlc, host.getString(R.string.player_vlc)) {
                if (remember.checked) Prefs.player = "vlc"
                openInVlc(host, item)
            }
        ), remember = remember)
    }

    fun openInVlc(ctx: Context, item: SandboxItem) {
        val file = SandboxStore.get(ctx).fileFor(item)
        val uri: Uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, item.mime ?: "video/*")
            setPackage(VLC)
            putExtra("title", item.displayName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try { start(ctx, intent) } catch (e: Exception) {
            Toast.makeText(ctx, R.string.vlc_not_installed, Toast.LENGTH_LONG).show()
        }
    }

    private fun start(ctx: Context, intent: Intent) {
        if (ctx !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(intent)
    }

    private const val VLC = "org.videolan.vlc"
}
