package com.sendtotv.server.docs

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import com.sendtotv.server.http.ServerService
import com.sendtotv.server.player.MediaRemote
import com.sendtotv.server.player.RemoteTarget
import org.json.JSONObject

/**
 * Читалка документов на ТВ. Рендеринг — общая веб-страница /viewer.html (pdf.js, docx-preview,
 * SheetJS и др.), которую отдаёт встроенный сервер; так ТВ и браузер клиента показывают
 * документ одинаково, а APK вырос лишь на ~2,6 МБ вместо 100+ МБ нативных библиотек.
 * Кнопки пульта переводятся в команды страницы.
 */
class DocumentActivity : com.sendtotv.server.ThemedActivity(), RemoteTarget {

    private lateinit var web: WebView
    private lateinit var loading: com.sendtotv.server.databinding.ViewLoadingBinding
    private val readyPoll = object : Runnable {
        override fun run() {
            // viewer.js выставляет window.viewerReady, когда документ отрисован (или показана ошибка)
            web.evaluateJavascript("!!window.viewerReady") { r ->
                if (isFinishing || isDestroyed) return@evaluateJavascript
                if (r == "true") {
                    com.sendtotv.server.Loading.stop(loading)
                    com.sendtotv.server.Anim.fadeOut(loading.loading, 250)
                } else web.postDelayed(this, 250)
            }
        }
    }
    private var itemId: String? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.setBackgroundColor(Color.parseColor("#0E1015"))
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = false
        web.webViewClient = object : WebViewClient() {
            // ссылки из документа не уводят читалку на чужие сайты
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = !url.startsWith(base())
        }
        val frame = android.widget.FrameLayout(this)
        frame.addView(web)
        loading = com.sendtotv.server.databinding.ViewLoadingBinding.inflate(layoutInflater, frame, true)
        setContentView(frame)
        web.requestFocus()
        load(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        load(intent)
    }

    private fun base() = "http://127.0.0.1:${ServerService.HTTP_PORT}/"

    private fun load(intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ID) ?: run { finish(); return }
        itemId = id
        loading.loading.animate().cancel()
        com.sendtotv.server.Loading.start(loading, com.sendtotv.server.R.drawable.ic_doc,
            getString(com.sendtotv.server.R.string.loading_document))
        loading.loading.alpha = 1f
        loading.loading.visibility = android.view.View.VISIBLE
        web.removeCallbacks(readyPoll)
        web.loadUrl(base() + "viewer.html?tv=1&id=$id")
        web.postDelayed(readyPoll, 400)
    }

    override fun onResume() { super.onResume(); MediaRemote.target = this; web.onResume() }
    override fun onPause() {
        if (MediaRemote.target === this) MediaRemote.target = null
        web.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        web.removeCallbacks(readyPoll)
        com.sendtotv.server.Loading.stop(loading)
        web.destroy()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val cmd = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> "up"
            KeyEvent.KEYCODE_DPAD_DOWN -> "down"
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> "next"
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_REWIND -> "prev"
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> "zoomCycle"
            KeyEvent.KEYCODE_ZOOM_IN -> "zoomIn"
            KeyEvent.KEYCODE_ZOOM_OUT -> "zoomOut"
            else -> null
        } ?: return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) command(cmd)
        return true
    }

    private fun command(cmd: String) {
        web.evaluateJavascript("window.viewerCmd && window.viewerCmd('$cmd')", null)
    }

    override fun remoteState(o: JSONObject) {
        o.put("kind", "document")
        o.put("id", itemId)
        o.put("title", itemId?.let { com.sendtotv.server.SandboxStore.get(this).find(it)?.displayName } ?: web.title)
    }

    override fun remoteCommand(action: String, value: Long): Boolean {
        when (action) {
            "next", "prev", "up", "down", "zoomIn", "zoomOut", "top", "bottom" -> command(action)
            "stop" -> finish()
            else -> return false
        }
        return true
    }

    companion object {
        private const val EXTRA_ID = "id"
        fun intent(context: Context, id: String): Intent =
            Intent(context, DocumentActivity::class.java).putExtra(EXTRA_ID, id)
    }
}
