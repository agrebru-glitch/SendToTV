package com.sendtotv.server.browser

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.Choreographer
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.sendtotv.server.App
import com.sendtotv.server.EventBus
import com.sendtotv.server.Prefs
import com.sendtotv.server.R
import com.sendtotv.server.RemoteCommand
import com.sendtotv.server.SandboxStore
import com.sendtotv.server.databinding.ActivityBrowserBinding
import com.sendtotv.server.http.TvHttpServer
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.min

/**
 * Встроенный браузер (Android WebView / Chromium) для управления пультом.
 *
 * Режим курсора (по умолчанию): стрелки двигают указатель с ускорением, OK — клик
 * (удержание — долгое нажатие / выделение, стрелки при удержании — перетаскивание),
 * у края страницы — прокрутка колесом. Наведение передаётся как события мыши, поэтому
 * работают выпадающие меню сайтов.
 * ПК-версия сайтов: User-Agent настольного Chrome и широкий viewport (1280px).
 * Пульт с телефона/ПК: тачпад, ввод текста, кнопки — через /api/remote.
 */
class BrowserActivity : com.sendtotv.server.ThemedActivity(), com.sendtotv.server.player.RemoteTarget {

    private lateinit var b: ActivityBrowserBinding
    private var cursorMode = true
    private var desktop = Prefs.desktopMode
    private var mobileUa: String? = null
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null
    private var hintJob: Job? = null
    private var lastBack = 0L

    // движение курсора
    private val held = HashSet<Int>()
    private var holdStart = 0L
    private var touchDownTime = 0L
    private var touching = false
    private var frameScheduled = false
    private val d by lazy { resources.displayMetrics.density }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityBrowserBinding.inflate(layoutInflater)
        setContentView(b.root)

        val w = b.webView
        mobileUa = w.settings.userAgentString
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)  // target=_blank открывается в этой же вкладке
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        applyUserAgent()
        w.settings.cacheMode = WebSettings.LOAD_DEFAULT
        w.settings.allowFileAccess = false
        if (Prefs.adblock) AdBlock.preload(this)
        w.webViewClient = Client()
        w.webChromeClient = Chrome()
        w.setDownloadListener { url, ua, disposition, mime, _ -> downloadToSandbox(url, ua, disposition, mime) }

        setupToolbar()
        setCursorMode(true, announce = false)
        lifecycleScope.launch { EventBus.remote.collect { onRemote(it) } }

        com.sendtotv.server.Loading.start(b.loadingBox, R.drawable.ic_globe, getString(R.string.loading_page),
            intent.getStringExtra(EXTRA_URL)?.let { Uri.parse(it).host?.removePrefix("www.") })
        val url = intent.getStringExtra(EXTRA_URL)
        loadPage(url ?: Prefs.browserHome)
        showHint(getString(R.string.browser_hint), 6000)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_URL)?.let { loadPage(it) }
    }

    override fun onResume() {
        super.onResume(); b.webView.onResume()
        com.sendtotv.server.player.MediaRemote.target = this
    }
    override fun onPause() {
        if (com.sendtotv.server.player.MediaRemote.target === this) com.sendtotv.server.player.MediaRemote.target = null
        b.webView.onPause(); super.onPause()
    }

    override fun onDestroy() {
        b.webView.stopLoading()
        b.webView.destroy()
        super.onDestroy()
    }

    // ---------- панель ----------

    private fun setupToolbar() {
        b.btnBack.setOnClickListener { if (b.webView.canGoBack()) b.webView.goBack() }
        b.btnForward.setOnClickListener { if (b.webView.canGoForward()) b.webView.goForward() }
        b.btnReload.setOnClickListener { b.webView.reload() }
        b.btnHome.setOnClickListener { loadPage(Prefs.browserHome) }
        b.btnZoomIn.setOnClickListener { b.webView.zoomBy(1.2f) }
        b.btnZoomOut.setOnClickListener { b.webView.zoomBy(1 / 1.2f) }
        b.btnDesktop.setOnClickListener { toggleDesktop() }
        b.btnCursor.setOnClickListener { setCursorMode(!cursorMode, announce = true) }
        b.btnKeyboard.setOnClickListener { showKeyboard() }
        b.btnFullscreen.setOnClickListener { setToolbarVisible(false) }
        b.btnClose.setOnClickListener { finish() }
        b.btnDesktop.isActivated = desktop
        b.urlField.setOnEditorActionListener { v, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO || event?.keyCode == KeyEvent.KEYCODE_ENTER) {
                navigate(v.text.toString()); hideKeyboard(); b.webView.requestFocus(); true
            } else false
        }
    }

    private fun navigate(input: String) {
        val t = input.trim()
        if (t.isEmpty()) return
        val url = when {
            t.startsWith("http://", true) || t.startsWith("https://", true) -> t
            !t.contains(' ') && Regex("^[\\w.-]+\\.[a-z]{2,}(:\\d+)?(/.*)?$", RegexOption.IGNORE_CASE).matches(t) -> "https://$t"
            !t.contains(' ') && Regex("^\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?(/.*)?$").matches(t) -> "http://$t"
            else -> "https://www.google.com/search?q=" + URLEncoder.encode(t, "UTF-8")
        }
        loadPage(url)
    }

    private fun setToolbarVisible(show: Boolean) {
        b.toolbar.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) showHint(getString(R.string.browser_toolbar_hidden), 3000)
    }

    private fun toggleDesktop() {
        desktop = !desktop
        Prefs.desktopMode = desktop
        b.btnDesktop.isActivated = desktop
        applyUserAgent()
        showHint(getString(if (desktop) R.string.browser_desktop_on else R.string.browser_desktop_off), 2500)
        b.webView.reload()
    }

    private fun applyUserAgent() {
        val s = b.webView.settings
        if (desktop) {
            val chrome = Regex("Chrome/([\\d.]+)").find(mobileUa ?: "")?.groupValues?.get(1) ?: "124.0.0.0"
            s.userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chrome Safari/537.36"
        } else {
            s.userAgentString = null  // системный (мобильный)
        }
    }

    /** Сайты с viewport=device-width на ТВ (960dp) получили бы планшетную вёрстку — расширяем до 1280. */
    private fun injectDesktopViewport(view: WebView) {
        if (!desktop) return
        view.evaluateJavascript(
            "(function(){var m=document.querySelector('meta[name=viewport]');" +
                "if(!m){m=document.createElement('meta');m.name='viewport';(document.head||document.documentElement).appendChild(m);}" +
                "m.setAttribute('content','width=1100');})()", null)
    }

    private fun setCursorMode(on: Boolean, announce: Boolean) {
        cursorMode = on
        b.cursor.visibility = if (on) View.VISIBLE else View.GONE
        b.btnCursor.isActivated = on
        if (!on) { held.clear(); if (touching) touchUp() }
        b.webView.requestFocus()
        if (announce) showHint(getString(if (on) R.string.browser_cursor_on else R.string.browser_cursor_off), 2500)
    }

    private fun showKeyboard() {
        b.webView.requestFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(b.webView, InputMethodManager.SHOW_FORCED)
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(b.urlField.windowToken, 0)
    }

    private fun showHint(text: String, ms: Long) {
        b.hint.text = text
        b.hint.animate().alpha(1f).setDuration(150).start()
        hintJob?.cancel()
        hintJob = lifecycleScope.launch { delay(ms); b.hint.animate().alpha(0f).setDuration(300).start() }
    }

    private var mainUrl: String? = null

    private fun loadPage(url: String) {
        // Certificate rejection can precede onPageStarted, especially on older TV WebViews.
        mainUrl = url
        hidePageError()
        b.webView.loadUrl(url)
    }

    /** Понятное сообщение вместо пустой страницы. */
    private fun showPageError(title: String, reason: String) {
        hideLoaderNow()
        val v = b.loadingBox
        com.sendtotv.server.Loading.stop(v)
        v.loadingSpinner.visibility = View.GONE
        v.loadingHalo.visibility = View.GONE
        v.loadingIcon.setImageResource(R.drawable.ic_globe)
        v.loadingText.text = title
        v.loadingSub.text = reason + "\n" + getString(R.string.browser_err_hint)
        v.loadingSub.visibility = View.VISIBLE
        v.loading.alpha = 1f
        com.sendtotv.server.Anim.fadeIn(v.loading, 200)
        b.progress.visibility = View.GONE
    }

    private fun hidePageError() {
        val v = b.loadingBox
        if (v.loadingSpinner.visibility == View.GONE) {
            v.loading.visibility = View.GONE
            v.loadingSpinner.visibility = View.VISIBLE
            v.loadingHalo.visibility = View.VISIBLE
        }
    }

    private fun hideLoaderNow() { b.loadingBox.loading.animate().cancel() }

    private fun hideLoader() {
        // WebView can finish the navigation after reporting an error in the same overlay.
        if (b.loadingBox.loadingSpinner.visibility == View.GONE) return
        val l = b.loadingBox.loading
        if (l.visibility != View.VISIBLE) return
        com.sendtotv.server.Anim.fadeOut(l, 300)
        com.sendtotv.server.Loading.stop(b.loadingBox)
    }

    // ---------- клавиши ----------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN

        // общие для обоих режимов
        when (code) {
            KeyEvent.KEYCODE_MENU -> { if (down) setToolbarVisible(b.toolbar.visibility != View.VISIBLE); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_BUTTON_Y -> {
                if (down && customView == null) { setCursorMode(!cursorMode, announce = true); return true }
            }
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> { if (down) b.webView.pageUp(false); return true }
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> { if (down) b.webView.pageDown(false); return true }
            KeyEvent.KEYCODE_BACK -> { if (down && event.repeatCount == 0) onBackKey(); return true }
        }

        // в адресной строке стрелки и OK работают как обычно
        if (!cursorMode || currentFocus === b.urlField) return super.dispatchKeyEvent(event)

        val dir = when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> code
            else -> null
        }
        if (dir != null) {
            if (down) {
                if (dir == KeyEvent.KEYCODE_DPAD_UP && event.repeatCount == 0) {
                    val now = SystemClock.uptimeMillis()
                    if (now - lastUpPress < 380) toToolbar = true  // дважды ↑ — на панель браузера
                    lastUpPress = now
                }
                if (held.isEmpty()) holdStart = SystemClock.uptimeMillis()
                held.add(dir)
                scheduleFrame()
            } else {
                held.remove(dir)
                if (dir == KeyEvent.KEYCODE_DPAD_UP) toToolbar = false
            }
            return true
        }
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (down && event.repeatCount == 0) touchDown()
            else if (!down) touchUp()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun onBackKey() {
        when {
            customView != null -> b.webView.webChromeClient?.onHideCustomView()
            b.toolbar.visibility != View.VISIBLE -> setToolbarVisible(true)
            currentFocus === b.urlField -> b.webView.requestFocus()
            b.webView.canGoBack() -> b.webView.goBack()
            SystemClock.uptimeMillis() - lastBack < 2000 -> finish()
            else -> { lastBack = SystemClock.uptimeMillis(); showHint(getString(R.string.browser_exit_hint), 2000) }
        }
    }

    // ---------- курсор ----------

    private fun speedFactor() = when (Prefs.cursorSpeed) { 0 -> 0.6f; 2 -> 1.6f; else -> 1f }

    private fun scheduleFrame() {
        if (frameScheduled) return
        frameScheduled = true
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private val frame = Choreographer.FrameCallback {
        frameScheduled = false
        if (held.isEmpty()) return@FrameCallback
        // ускорение: 3 → 22 dp за кадр за ~0,7 с удержания
        val t = (SystemClock.uptimeMillis() - holdStart) / 700f
        val v = (3f + 19f * min(1f, t * t)) * d * speedFactor()
        var dx = 0f; var dy = 0f
        if (KeyEvent.KEYCODE_DPAD_LEFT in held) dx -= v
        if (KeyEvent.KEYCODE_DPAD_RIGHT in held) dx += v
        if (KeyEvent.KEYCODE_DPAD_UP in held) dy -= v
        if (KeyEvent.KEYCODE_DPAD_DOWN in held) dy += v
        moveCursor(dx, dy, edgeScroll = true)
        scheduleFrame()
    }

    private fun webRect(): IntArray {
        val loc = IntArray(2); b.webView.getLocationInWindow(loc)
        val root = IntArray(2); b.cursor.getLocationInWindow(root)
        return intArrayOf(loc[0] - root[0], loc[1] - root[1], b.webView.width, b.webView.height)
    }

    private val hideCursor = Runnable { if (cursorMode && !touching) b.cursor.animate().alpha(0f).setDuration(400).start() }
    private fun wakeCursor() {
        b.cursor.removeCallbacks(hideCursor)
        if (b.cursor.alpha < 1f) { b.cursor.animate().cancel(); b.cursor.alpha = 1f }
        b.cursor.postDelayed(hideCursor, 5000)
    }

    private var lastUpPress = 0L
    private var toToolbar = false

    /**
     * Курсор с пульта. У краёв страницы — прокрутка колесом под курсором:
     *  - вверху: пока страницу есть куда крутить, курсор не уходит на панель, а страница едет вверх
     *    (видна полоса «Вверх»); на панель — когда страница в самом верху или по двойному ↑;
     *  - внизу: страница едет вниз (полоса «Вниз»); по бокам — горизонтальная прокрутка.
     */
    private fun moveCursor(dx: Float, dy: Float, edgeScroll: Boolean) {
        wakeCursor()
        val c = b.cursor
        var nx = c.cx + dx; var ny = c.cy + dy
        if (edgeScroll) {
            val r = webRect()
            val top = r[1].toFloat(); val bottom = (r[1] + r[3]).toFloat()
            var sy = 0f
            if (dy < 0 && c.cy >= top && ny < top + 2) {
                val toolbarShown = b.toolbar.visibility == View.VISIBLE
                val canUp = b.webView.canScrollVertically(-1)
                if (canUp && !(toolbarShown && toToolbar)) { ny = top + 1; sy = dy; showZone(b.zoneUp) }
                else if (!toolbarShown) ny = top + 1
                // иначе страница в начале (или дважды ↑) — курсор уходит на панель
            } else if (dy > 0 && ny > bottom - 3) {
                ny = bottom - 2; sy = dy
                if (b.webView.canScrollVertically(1)) showZone(b.zoneDown)
            }
            val sx = when { nx <= 1 && dx < 0 -> dx; nx >= c.width - 2 && dx > 0 -> dx; else -> 0f }
            if (sy != 0f || sx != 0f) wheel(-sx / (12 * d), -sy / (12 * d))
        }
        c.moveTo(nx, ny)
        if (touching) sendTouch(MotionEvent.ACTION_MOVE) else hover()
    }

    private val hideZones = Runnable {
        listOf(b.zoneUp, b.zoneDown).forEach { z -> if (z.visibility == View.VISIBLE) com.sendtotv.server.Anim.fadeOut(z, 250) }
    }

    private fun showZone(z: View) {
        if (z.visibility != View.VISIBLE || z.alpha < 1f) { z.animate().cancel(); com.sendtotv.server.Anim.fadeIn(z, 160) }
        b.zoneUp.removeCallbacks(hideZones)
        b.zoneUp.postDelayed(hideZones, 600)
    }

    /** Координаты курсора относительно WebView или null, если курсор вне страницы. */
    private fun cursorInWeb(): Pair<Float, Float>? {
        val r = webRect()
        val x = b.cursor.cx - r[0]; val y = b.cursor.cy - r[1]
        return if (x in 0f..r[2].toFloat() && y in 0f..r[3].toFloat()) x to y else null
    }

    private fun mouseEvent(action: Int, x: Float, y: Float, axisV: Float = 0f, axisH: Float = 0f): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            this.x = x; this.y = y; pressure = 1f; size = 1f
            setAxisValue(MotionEvent.AXIS_VSCROLL, axisV)
            setAxisValue(MotionEvent.AXIS_HSCROLL, axisH)
        })
        val now = SystemClock.uptimeMillis()
        return MotionEvent.obtain(now, now, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
    }

    private fun hover() {
        val (x, y) = cursorInWeb() ?: return
        val ev = mouseEvent(MotionEvent.ACTION_HOVER_MOVE, x, y)
        b.webView.dispatchGenericMotionEvent(ev)
        ev.recycle()
    }

    private fun wheel(h: Float, v: Float) {
        val (x, y) = cursorInWeb() ?: (b.webView.width / 2f to b.webView.height / 2f)
        val ev = mouseEvent(MotionEvent.ACTION_SCROLL, x, y, axisV = v, axisH = h)
        b.webView.dispatchGenericMotionEvent(ev)
        ev.recycle()
    }

    /** Клик — касание в точке курсора; отправляется в корневой View, поэтому работает и для панели. */
    private fun touchDown() {
        wakeCursor()
        touchDownTime = SystemClock.uptimeMillis()
        touching = true
        b.cursor.clicking = true
        sendTouch(MotionEvent.ACTION_DOWN)
    }

    private fun touchUp() {
        if (!touching) return
        sendTouch(MotionEvent.ACTION_UP)
        touching = false
        b.cursor.clicking = false
    }

    private fun sendTouch(action: Int) {
        val ev = MotionEvent.obtain(touchDownTime, SystemClock.uptimeMillis(), action, b.cursor.cx, b.cursor.cy, 0)
        ev.source = InputDevice.SOURCE_TOUCHSCREEN
        b.browserRoot.dispatchTouchEvent(ev)
        ev.recycle()
    }

    // ---------- пульт с телефона/ПК ----------

    private fun onRemote(cmd: RemoteCommand) {
        if (!cursorMode) setCursorMode(true, announce = false)
        when (cmd) {
            // движения копим и применяем раз в кадр — курсор едет плавно при любой частоте сети
            is RemoteCommand.Move -> { remoteDx += cmd.dx; remoteDy += cmd.dy; scheduleRemoteFrame() }
            is RemoteCommand.Scroll -> wheel(-cmd.dx / 40f, -cmd.dy / 40f)
            is RemoteCommand.Click -> { flushRemote(); touchDown(); App.main.postDelayed({ touchUp() }, 40) }
            is RemoteCommand.Down -> { flushRemote(); if (!touching) touchDown() }
            is RemoteCommand.Up -> { flushRemote(); touchUp() }
            is RemoteCommand.LongPress -> { flushRemote(); touchDown(); App.main.postDelayed({ touchUp() }, 650) }
            is RemoteCommand.Text -> insertText(cmd.text)
            is RemoteCommand.Key -> when (cmd.key) {
                "back" -> onBackKey()
                "forward" -> if (b.webView.canGoForward()) b.webView.goForward()
                "reload" -> b.webView.reload()
                "home" -> loadPage(Prefs.browserHome)
                "desktop" -> toggleDesktop()
                "zoomIn" -> b.webView.zoomBy(1.2f)
                "zoomOut" -> b.webView.zoomBy(1 / 1.2f)
                "pageUp" -> b.webView.pageUp(false)
                "pageDown" -> b.webView.pageDown(false)
                "toolbar" -> setToolbarVisible(b.toolbar.visibility != View.VISIBLE)
                "close" -> finish()
                else -> keyToPage(cmd.key)
            }
        }
    }

    private var remoteDx = 0f
    private var remoteDy = 0f
    private var remoteFrame = false
    private fun scheduleRemoteFrame() {
        if (remoteFrame) return
        remoteFrame = true
        Choreographer.getInstance().postFrameCallback { remoteFrame = false; flushRemote() }
    }
    private fun flushRemote() {
        if (remoteDx == 0f && remoteDy == 0f) return
        // 1 px тачпада ≈ 1,5 px экрана ТВ × скорость курсора из настроек
        val k = 1.5f * speedFactor()
        moveCursor(remoteDx * k, remoteDy * k, edgeScroll = false)
        remoteDx = 0f; remoteDy = 0f
    }

    // ----- «Сейчас на ТВ»: браузер виден на клиенте, его можно закрыть оттуда -----
    override fun remoteState(o: JSONObject) {
        o.put("kind", "browser")
        o.put("title", b.webView.title ?: "")
        o.put("subtitle", b.webView.url ?: "")
        o.put("hasPrev", b.webView.canGoBack())
        o.put("hasNext", b.webView.canGoForward())
    }

    override fun remoteCommand(action: String, value: Long): Boolean {
        when (action) {
            "stop" -> finish()
            "prev" -> if (b.webView.canGoBack()) b.webView.goBack()
            "next" -> if (b.webView.canGoForward()) b.webView.goForward()
            "reload" -> b.webView.reload()
            else -> return false
        }
        return true
    }

    private fun keyToPage(key: String) {
        val code = when (key) {
            "enter" -> KeyEvent.KEYCODE_ENTER
            "backspace" -> KeyEvent.KEYCODE_DEL
            "tab" -> KeyEvent.KEYCODE_TAB
            "escape" -> KeyEvent.KEYCODE_ESCAPE
            "up" -> KeyEvent.KEYCODE_DPAD_UP
            "down" -> KeyEvent.KEYCODE_DPAD_DOWN
            "left" -> KeyEvent.KEYCODE_DPAD_LEFT
            "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
            "space" -> KeyEvent.KEYCODE_SPACE
            else -> return
        }
        val target: View = if (currentFocus === b.urlField) b.urlField else b.webView
        target.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        target.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun insertText(text: String) {
        if (currentFocus === b.urlField) {
            b.urlField.text.replace(b.urlField.selectionStart.coerceAtLeast(0), b.urlField.selectionEnd.coerceAtLeast(0), text)
            return
        }
        val js = "(function(t){var e=document.activeElement;" +
            "if(e&&(e.isContentEditable||/^(input|textarea)$/i.test(e.tagName))){" +
            "if(!document.execCommand('insertText',false,t)){e.value=(e.value||'')+t;e.dispatchEvent(new Event('input',{bubbles:true}));}" +
            "return true;}return false;})(" + JSONObject.quote(text) + ")"
        b.webView.evaluateJavascript(js) { r ->
            if (r != "true") showHint(getString(R.string.browser_no_field), 2500)
        }
    }

    // ---------- загрузки → песочница ----------

    private fun downloadToSandbox(url: String, ua: String?, disposition: String?, mime: String?) {
        if (!url.startsWith("http")) return
        val name = URLUtil.guessFileName(url, disposition, mime)
        val type = TvHttpServer.guessMime(name)
        if (com.sendtotv.server.Category.forMime(type) == null && !SandboxStore.get(this).isSubtitle(name)) {
            showHint(getString(R.string.browser_download_unsupported, name), 3500); return
        }
        showHint(getString(R.string.browser_download_started, name), 3000)
        val cookies = CookieManager.getInstance().getCookie(url)
        val ctx = applicationContext
        Thread {
            try {
                val c = URL(url).openConnection() as HttpURLConnection
                c.setRequestProperty("User-Agent", ua ?: b.webView.settings.userAgentString)
                if (cookies != null) c.setRequestProperty("Cookie", cookies)
                c.connectTimeout = 10000; c.readTimeout = 30000
                val len = c.contentLengthLong
                c.inputStream.use { SandboxStore.get(ctx).addStream(it, len, name, type, null) }
                App.main.post { Toast.makeText(ctx, ctx.getString(R.string.browser_download_done, name), Toast.LENGTH_LONG).show() }
            } catch (e: Exception) {
                App.main.post { Toast.makeText(ctx, ctx.getString(R.string.browser_download_failed, e.message ?: ""), Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    // ---------- WebView ----------

    private inner class Client : WebViewClient() {
        /** Блокировщик рекламы: запросы к рекламным доменам гасим до отправки в сеть. */
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): android.webkit.WebResourceResponse? {
            if (Prefs.adblock && !request.isForMainFrame && AdBlock.shouldBlock(request.url)) return AdBlock.emptyResponse()
            return null
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val uri = request.url
            val scheme = uri.scheme?.lowercase()
            if (request.isForMainFrame && (scheme == "http" || scheme == "https")) mainUrl = uri.toString()
            if (scheme == "http" || scheme == "https" || scheme == "about" || scheme == "data" || scheme == "blob") return false
            // intent:, market:, tel: и т.п. — пробуем внешним приложением
            try {
                val intent = if (scheme == "intent") Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
                else Intent(Intent.ACTION_VIEW, uri)
                intent.addCategory(Intent.CATEGORY_BROWSABLE)
                intent.component = null; intent.selector = null
                startActivity(intent)
            } catch (e: Exception) {
                // у intent:// бывает запасной http-адрес
                val fallback = Regex("S\\.browser_fallback_url=([^;]+)").find(uri.toString())?.groupValues?.get(1)
                if (fallback != null) loadPage(Uri.decode(fallback))
            }
            return true
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            mainUrl = url
            hidePageError()
            if (currentFocus !== b.urlField) b.urlField.setText(url)
            b.progress.visibility = View.VISIBLE
        }

        override fun onPageCommitVisible(view: WebView, url: String) {
            if (Prefs.adblock) view.evaluateJavascript(AdBlock.COSMETIC_JS, null)
            injectDesktopViewport(view)
            hideLoader()
        }

        override fun onPageFinished(view: WebView, url: String) {
            injectDesktopViewport(view)
            hideLoader()
            b.progress.visibility = View.GONE
            if (currentFocus !== b.urlField) b.urlField.setText(url)
            b.btnBack.alpha = if (view.canGoBack()) 1f else 0.4f
            b.btnForward.alpha = if (view.canGoForward()) 1f else 0.4f
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (!request.isForMainFrame) return
            if (error.errorCode == ERROR_FAILED_SSL_HANDSHAKE && b.loadingBox.loadingSpinner.visibility == View.GONE) return
            val reason = when (error.errorCode) {
                ERROR_HOST_LOOKUP -> getString(R.string.browser_err_dns)
                ERROR_CONNECT, ERROR_TIMEOUT -> getString(R.string.browser_err_connect)
                else -> error.description?.toString() ?: ""
            }
            showPageError(getString(R.string.browser_load_error), reason)
        }

        override fun onReceivedSslError(view: WebView, handler: android.webkit.SslErrorHandler, error: android.net.http.SslError) {
            // Validate the actual connection through Android's network security config.
            // A second connection to the same host could use a different certificate or port.
            handler.cancel()
            val uri = Uri.parse(error.url)
            val host = uri.host ?: return
            val page = Uri.parse(mainUrl ?: "")
            if (uri.host.equals(page.host, ignoreCase = true) && uri.port == page.port &&
                uri.path.orEmpty().ifEmpty { "/" } == page.path.orEmpty().ifEmpty { "/" }) {
                showPageError(getString(R.string.browser_err_cert_title), getString(R.string.browser_err_cert, host))
            }
        }
    }

    private inner class Chrome : WebChromeClient() {
        /** DRM-видео (Widevine) разрешаем, камеру/микрофон — нет: у ТВ их обычно нет. */
        override fun onPermissionRequest(request: android.webkit.PermissionRequest) {
            val ok = request.resources.filter { it == android.webkit.PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }
            if (ok.isNotEmpty()) request.grant(ok.toTypedArray()) else request.deny()
        }

        override fun onProgressChanged(view: WebView, newProgress: Int) { b.progress.progress = newProgress }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (customView != null) { callback.onCustomViewHidden(); return }
            customView = view
            customCallback = callback
            b.fullscreenContainer.addView(view)
            b.fullscreenContainer.visibility = View.VISIBLE
            setCursorMode(cursorMode, announce = false)
        }

        override fun onHideCustomView() {
            val v = customView ?: return
            b.fullscreenContainer.removeView(v)
            b.fullscreenContainer.visibility = View.GONE
            customView = null
            customCallback?.onCustomViewHidden()
            customCallback = null
        }
    }

    companion object {
        private const val EXTRA_URL = "url"

        /** Открыт ли браузер на экране (для /api/remote). */
        val isOpen: Boolean get() = com.sendtotv.server.player.MediaRemote.target is BrowserActivity

        fun intent(context: Context, url: String?): Intent =
            Intent(context, BrowserActivity::class.java).apply { if (url != null) putExtra(EXTRA_URL, url) }

        fun openFromRemote(url: String) {
            App.main.post {
                if (!com.sendtotv.server.Navigator.canShow()) return@post
                val host = App.currentActivity ?: return@post
                host.startActivity(intent(host, url))
                com.sendtotv.server.Navigator.closeViewers(except = BrowserActivity::class.java)
            }
        }
    }
}

