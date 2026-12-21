package com.sendtotv.server.viewer

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import coil.load
import com.sendtotv.server.Category
import com.sendtotv.server.R
import com.sendtotv.server.SandboxItem
import com.sendtotv.server.SandboxStore
import com.sendtotv.server.databinding.ActivityPhotoViewerBinding
import com.sendtotv.server.player.MediaRemote
import com.sendtotv.server.player.RemoteTarget
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Полноэкранный просмотр фото.
 * ←/→ — листать, OK — показать/скрыть подпись, ⏯ — слайд-шоу (5 с).
 */
class PhotoViewerActivity : com.sendtotv.server.ThemedActivity(), RemoteTarget {

    override val fullscreen = true

    private lateinit var binding: ActivityPhotoViewerBinding
    private lateinit var store: SandboxStore
    private var photos: List<SandboxItem> = emptyList()
    private var index = 0
    private var slideshow: Job? = null
    private var hideInfo: Job? = null
    private var loader: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPhotoViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        store = SandboxStore.get(this)
        if (!load(intent)) { finish(); return }
        lifecycleScope.launch {
            com.sendtotv.server.EventBus.listChanged.collect {
                val current = photos.getOrNull(index) ?: return@collect
                val updated = store.list(Category.PHOTOS).asReversed().filter { it.folder == current.folder }
                if (updated == photos) return@collect
                if (updated.isEmpty()) { finish(); return@collect }
                photos = updated
                index = updated.indexOfFirst { it.id == current.id }.takeIf { it >= 0 } ?: index.coerceAtMost(updated.lastIndex)
                if (updated.size < 2) stopSlideshow()
                showCurrent()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!load(intent)) finish()
    }

    private fun load(intent: Intent): Boolean {
        val id = intent.getStringExtra(EXTRA_ID) ?: return false
        stopSlideshow()
        val selected = store.find(id) ?: return false
        photos = store.list(Category.PHOTOS).asReversed().filter { it.folder == selected.folder }
        index = photos.indexOfFirst { it.id == id }
        if (index < 0) return false
        showCurrent()
        return true
    }

    override fun onResume() { super.onResume(); MediaRemote.target = this }
    override fun onPause() {
        if (MediaRemote.target === this) MediaRemote.target = null
        stopSlideshow()
        super.onPause()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { step(1); return true }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND -> { step(-1); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (binding.info.alpha > 0.5f) setInfo(false) else flashInfo(); return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> { toggleSlideshow(); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun step(d: Int) {
        val n = index + d
        if (n in photos.indices) { index = n; showCurrent() }
    }

    private fun showCurrent() {
        val item = photos[index]
        // заглушка, пока большое фото декодируется (показываем, только если ждать дольше 300 мс)
        val box = binding.loadingBox.loading
        box.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        loader?.cancel()
        box.animate().cancel()
        box.visibility = View.GONE
        com.sendtotv.server.Loading.stop(binding.loadingBox)
        val pending = lifecycleScope.launch {
            delay(300)
            com.sendtotv.server.Loading.start(binding.loadingBox, R.drawable.ic_photo, getString(R.string.loading_photo))
            com.sendtotv.server.Anim.fadeIn(box)
        }
        loader = pending
        fun loaded() {
            if (loader !== pending) return
            pending.cancel()
            box.visibility = View.GONE
            com.sendtotv.server.Loading.stop(binding.loadingBox)
        }
        binding.ivPhoto.load(store.fileFor(item)) {
            crossfade(if (com.sendtotv.server.Anim.on) 250 else 0)
            listener(onSuccess = { _, _ -> loaded() }, onError = { _, _ ->
                loaded()
                android.widget.Toast.makeText(this@PhotoViewerActivity, R.string.photo_failed, android.widget.Toast.LENGTH_SHORT).show()
            })
        }
        binding.tvPhotoTitle.text = item.displayName
        binding.tvPhotoMeta.text = listOfNotNull(item.folder, "${index + 1} / ${photos.size}", item.subtitle,
            if (slideshow != null) getString(R.string.slideshow_on) else getString(R.string.photo_hint)).joinToString("   •   ")
        flashInfo()
    }

    private fun flashInfo() {
        setInfo(true)
        hideInfo?.cancel()
        hideInfo = lifecycleScope.launch { delay(3500); setInfo(false) }
    }

    private fun setInfo(show: Boolean) {
        binding.info.animate().alpha(if (show) 1f else 0f).setDuration(com.sendtotv.server.Anim.d(200)).start()
    }

    private fun toggleSlideshow() { if (slideshow != null) stopSlideshow() else startSlideshow() }

    private fun startSlideshow() {
        if (slideshow != null || photos.size < 2) return
        slideshow = lifecycleScope.launch {
            while (true) {
                delay(5000)
                index = if (index < photos.size - 1) index + 1 else 0
                showCurrent()
            }
        }
        showCurrent()
    }

    private fun stopSlideshow() {
        if (slideshow == null) return
        slideshow?.cancel()
        slideshow = null
        binding.tvPhotoMeta.text = binding.tvPhotoMeta.text.toString()
            .replace(getString(R.string.slideshow_on), getString(R.string.photo_hint))
    }

    override fun onDestroy() {
        loader?.cancel()
        com.sendtotv.server.Loading.stop(binding.loadingBox)
        super.onDestroy()
    }

    override fun remoteState(o: JSONObject) {
        val item = photos.getOrNull(index) ?: return
        o.put("kind", "photo")
        o.put("folder", item.folder)
        o.put("count", photos.size)
        o.put("index", index + 1)
        o.put("id", item.id)
        o.put("title", item.displayName)
        o.put("subtitle", "${index + 1} / ${photos.size}")
        o.put("hasThumb", item.hasThumb)
        o.put("playing", slideshow != null)
        o.put("hasNext", index < photos.size - 1)
        o.put("hasPrev", index > 0)
    }

    override fun remoteCommand(action: String, value: Long): Boolean {
        when (action) {
            "next" -> step(1)
            "prev" -> step(-1)
            "toggle", "play", "pause" -> {
                if (action == "toggle" || (action == "play") != (slideshow != null)) toggleSlideshow()
            }
            "stop" -> finish()
            else -> return false
        }
        return true
    }

    companion object {
        private const val EXTRA_ID = "id"
        fun intent(context: Context, id: String): Intent =
            Intent(context, PhotoViewerActivity::class.java).putExtra(EXTRA_ID, id)
    }
}

