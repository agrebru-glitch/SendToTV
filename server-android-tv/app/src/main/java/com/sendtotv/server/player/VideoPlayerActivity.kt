package com.sendtotv.server.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.load
import com.sendtotv.server.Category
import com.sendtotv.server.Navigator
import com.sendtotv.server.R
import com.sendtotv.server.SandboxItem
import com.sendtotv.server.SandboxStore
import com.sendtotv.server.Ui
import com.sendtotv.server.databinding.ActivityVideoPlayerBinding
import org.json.JSONObject

/**
 * Встроенный плеер на Media3/ExoPlayer: видео и аудио.
 *  - плейлист из всех файлов той же категории (кнопки «вперёд/назад»);
 *  - внешние субтитры .srt/.vtt/.ass с тем же именем, что у видео;
 *  - управление с телефона/ПК через [MediaRemote];
 *  - при неподдерживаемом кодеке предлагает VLC.
 *
 * Исправлено относительно v1.0: плеер освобождался в onStop и больше не создавался —
 * после возврата на экран был чёрный экран; новый файл, отправленный во время
 * просмотра, игнорировался (singleTask без onNewIntent).
 */
@OptIn(UnstableApi::class)
class VideoPlayerActivity : com.sendtotv.server.ThemedActivity(), RemoteTarget {

    override val fullscreen = true

    private lateinit var binding: ActivityVideoPlayerBinding
    private lateinit var store: SandboxStore
    private var player: ExoPlayer? = null
    private var playlist: List<SandboxItem> = emptyList()
    private var startIndex = 0
    private var startPosition = 0L
    private var playWhenReady = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityVideoPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        store = SandboxStore.get(this)
        binding.playerView.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v ->
            binding.topBar.animate().alpha(if (v == View.VISIBLE) 1f else 0f).setDuration(200).start()
        })
        if (!load(intent)) finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (load(intent)) {
            releasePlayer(savePosition = false)
            startPosition = 0
            playWhenReady = true
            initPlayer()
        } else finish()
    }

    private fun load(intent: Intent): Boolean {
        val id = intent.getStringExtra(EXTRA_ID) ?: return false
        val item = store.find(id) ?: return false
        playlist = store.list(item.category).reversed()  // в порядке получения
            .filter { it.folder == item.folder && store.fileFor(it).exists() }
        startIndex = playlist.indexOfFirst { it.id == id }
        return startIndex >= 0
    }

    override fun onStart() {
        super.onStart()
        initPlayer()
    }

    override fun onResume() {
        super.onResume()
        MediaRemote.target = this
    }

    override fun onPause() {
        if (MediaRemote.target === this) MediaRemote.target = null
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        releasePlayer()
    }

    private fun initPlayer() {
        if (player != null || playlist.isEmpty()) return
        val renderers = DefaultRenderersFactory(this)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            .setEnableDecoderFallback(true)  // если аппаратный декодер не справился — пробуем другой
        val p = ExoPlayer.Builder(this, renderers).build()
        player = p
        binding.playerView.player = p
        p.setMediaItems(playlist.map { mediaItem(it) }, startIndex, startPosition)
        p.playWhenReady = playWhenReady
        p.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                updateInfo()
                if (p.playbackState != Player.STATE_READY) showLoader()
            }
            override fun onPlayerError(error: PlaybackException) { onError(error) }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) hideLoader()
                if (state == Player.STATE_ENDED && !p.hasNextMediaItem()) finish()
            }
        })
        p.prepare()
        updateInfo()
        showLoader()
    }

    private fun mediaItem(item: SandboxItem): MediaItem {
        val subs = if (item.category == Category.VIDEOS) store.subtitlesFor(item).mapIndexed { i, f ->
            val mime = when (f.extension.lowercase()) {
                "vtt" -> MimeTypes.TEXT_VTT
                "ass", "ssa" -> MimeTypes.TEXT_SSA
                else -> MimeTypes.APPLICATION_SUBRIP
            }
            // movie.ru.srt → язык «ru»
            val lang = f.nameWithoutExtension.substringAfterLast('.', "").takeIf { it.length in 2..3 }
            MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(f))
                .setMimeType(mime)
                .setLanguage(lang)
                .setLabel(lang?.uppercase() ?: f.name)
                .setSelectionFlags(if (i == 0) C.SELECTION_FLAG_DEFAULT else 0)
                .build()
        } else emptyList()
        return MediaItem.Builder()
            .setMediaId(item.id)
            .setUri(Uri.fromFile(store.fileFor(item)))
            .setSubtitleConfigurations(subs)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(item.displayName).setArtist(item.subtitle).build())
            .build()
    }

    private fun current(): SandboxItem? {
        val id = player?.currentMediaItem?.mediaId ?: return playlist.getOrNull(startIndex)
        return playlist.firstOrNull { it.id == id }
    }

    private fun updateInfo() {
        val item = current() ?: return
        binding.tvPlayerTitle.text = item.displayName
        binding.tvPlayerSub.text = item.subtitle ?: ""
        val audio = item.category == Category.AUDIO
        binding.audioPane.visibility = if (audio) View.VISIBLE else View.GONE
        // для аудио панель управления видна всегда
        binding.playerView.controllerShowTimeoutMs = if (audio) 0 else 4000
        binding.playerView.controllerHideOnTouch = !audio
        if (audio) {
            binding.playerView.showController()
            binding.topBar.visibility = View.GONE
            binding.audioTitle.text = item.displayName
            binding.audioArtist.text = item.subtitle ?: ""
            val thumb = store.thumbFile(item.id)
            binding.audioCover.background = Ui.gradient(this, Category.AUDIO)
            if (item.hasThumb && thumb.exists()) binding.audioCover.load(thumb)
            else binding.audioCover.setImageResource(R.drawable.ic_audio)
        } else {
            binding.topBar.visibility = View.VISIBLE
        }
    }

    private fun showLoader() {
        val item = current() ?: return
        val audio = item.category == Category.AUDIO
        com.sendtotv.server.Loading.start(binding.loadingBox,
            if (audio) R.drawable.ic_audio else R.drawable.ic_video,
            getString(if (audio) R.string.loading_audio else R.string.loading_video), item.displayName)
        binding.loadingBox.loading.animate().cancel()
        binding.loadingBox.loading.alpha = 1f
        binding.loadingBox.loading.visibility = View.VISIBLE
    }

    private fun hideLoader() {
        if (binding.loadingBox.loading.visibility != View.VISIBLE) return
        com.sendtotv.server.Anim.fadeOut(binding.loadingBox.loading, 250)
        com.sendtotv.server.Loading.stop(binding.loadingBox)
    }

    private fun onError(error: PlaybackException) {
        hideLoader()
        val item = current() ?: return
        android.util.Log.w("STV", "Playback failed: " + error.errorCodeName)
        val msg = getString(R.string.player_error)
        if (Navigator.isVlcInstalled(this)) {
            com.sendtotv.server.TvDialog.show(this, getString(R.string.player_error_title),
                msg + "\n" + getString(R.string.player_try_vlc), listOf(
                    com.sendtotv.server.TvDialog.Option(R.drawable.ic_vlc, getString(R.string.player_vlc)) { Navigator.openInVlc(this, item); finish() },
                    com.sendtotv.server.TvDialog.Option(R.drawable.ic_close, getString(R.string.cancel)) { finish() }
                ), cancelable = false)
        } else {
            Toast.makeText(this, msg + "\n" + getString(R.string.player_install_vlc), Toast.LENGTH_LONG).show()
            if (player?.hasNextMediaItem() == true) { player?.seekToNextMediaItem(); player?.prepare() } else finish()
        }
    }

    private fun releasePlayer(savePosition: Boolean = true) {
        com.sendtotv.server.Loading.stop(binding.loadingBox)
        player?.let {
            if (savePosition) {
                startIndex = it.currentMediaItemIndex
                startPosition = it.currentPosition.coerceAtLeast(0)
                playWhenReady = it.playWhenReady
            }
            it.release()
        }
        player = null
        binding.playerView.player = null
    }

    // ---------- удалённое управление ----------

    override fun remoteState(o: JSONObject) {
        val p = player ?: return
        val item = current()
        o.put("kind", if (item?.category == Category.AUDIO) "audio" else "video")
        o.put("id", item?.id)
        o.put("title", item?.displayName)
        o.put("subtitle", item?.subtitle)
        o.put("hasThumb", item?.hasThumb == true)
        o.put("playing", p.isPlaying)
        o.put("positionMs", p.currentPosition.coerceAtLeast(0))
        o.put("durationMs", p.duration.takeIf { it != C.TIME_UNSET } ?: 0L)
        o.put("hasNext", p.hasNextMediaItem())
        o.put("hasPrev", p.hasPreviousMediaItem())
    }

    override fun remoteCommand(action: String, value: Long): Boolean {
        val p = player ?: return false
        when (action) {
            "toggle" -> if (p.isPlaying) p.pause() else p.play()
            "play" -> p.play()
            "pause" -> p.pause()
            "stop" -> finish()
            "seek" -> p.seekTo(value.coerceAtLeast(0))
            "seekBy" -> {
                val target = (p.currentPosition + value).coerceAtLeast(0)
                p.seekTo(if (p.duration != C.TIME_UNSET && p.duration > 0) target.coerceAtMost(p.duration) else target)
            }
            "next" -> if (p.hasNextMediaItem()) p.seekToNextMediaItem()
            "prev" -> if (p.hasPreviousMediaItem()) p.seekToPreviousMediaItem()
            else -> return false
        }
        if (action != "stop") binding.playerView.showController()
        return true
    }

    companion object {
        private const val EXTRA_ID = "id"
        fun intent(context: Context, id: String): Intent =
            Intent(context, VideoPlayerActivity::class.java).putExtra(EXTRA_ID, id)
    }
}
