package com.sendtotv.server.player

import android.content.Context
import android.media.AudioManager
import com.sendtotv.server.App
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Удалённое управление тем, что сейчас показывается на ТВ (плеер, фото, документ).
 * Экран регистрирует себя в onResume и снимает регистрацию в onPause.
 * HTTP-потоки обращаются к нему через главный поток (ExoPlayer не потокобезопасен).
 */
interface RemoteTarget {
    /** Состояние для клиента; вызывается в главном потоке. */
    fun remoteState(o: JSONObject)
    /** true — команда обработана; вызывается в главном потоке. */
    fun remoteCommand(action: String, value: Long): Boolean
}

object MediaRemote {
    @Volatile var target: RemoteTarget? = null

    fun state(): JSONObject {
        val o = JSONObject()
        onMain {
            val t = target
            o.put("active", t != null)
            t?.remoteState(o)
        }
        val am = App.instance.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        o.put("volume", am.getStreamVolume(AudioManager.STREAM_MUSIC))
        o.put("maxVolume", am.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
        o.put("muted", am.isStreamMute(AudioManager.STREAM_MUSIC))
        return o
    }

    fun command(context: Context, action: String, value: Long): Boolean {
        // громкость ТВ работает всегда, даже если ничего не играет
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        when (action) {
            "volumeUp" -> { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI); return true }
            "volumeDown" -> { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI); return true }
            "mute" -> { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI); return true }
            "volume" -> {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, value.toInt().coerceIn(0, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)), AudioManager.FLAG_SHOW_UI)
                return true
            }
        }
        var handled = false
        onMain { handled = target?.remoteCommand(action, value) ?: false }
        return handled
    }

    private fun onMain(block: () -> Unit) {
        val latch = CountDownLatch(1)
        App.main.post { try { block() } finally { latch.countDown() } }
        latch.await(1500, TimeUnit.MILLISECONDS)
    }
}
