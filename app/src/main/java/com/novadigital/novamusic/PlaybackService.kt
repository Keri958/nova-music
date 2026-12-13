package com.novadigital.novamusic

import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Virtualizer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import org.json.JSONArray
import kotlin.math.max

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null
    private val timerHandler = Handler(Looper.getMainLooper())
    private var timerTask: Runnable? = null
    private val prefs by lazy { getSharedPreferences("nova_music", MODE_PRIVATE) }

    companion object {
        @Volatile var activeAudioSessionId: Int = 0
            private set
        @Volatile private var serviceInstance: PlaybackService? = null
        private var equalizer: Equalizer? = null
        private var bass: BassBoost? = null
        private var virtualizer: Virtualizer? = null
        private var loudness: LoudnessEnhancer? = null

        private fun prepareEffects(sessionId: Int) {
            if (sessionId <= 0 || activeAudioSessionId == sessionId && equalizer != null) return
            releaseEffects()
            try {
                equalizer = Equalizer(0, sessionId).apply { enabled = true }
                bass = BassBoost(0, sessionId).apply { setStrength(350); enabled = false }
                virtualizer = Virtualizer(0, sessionId).apply { setStrength(350); enabled = false }
                loudness = LoudnessEnhancer(sessionId).apply { setTargetGain(600); enabled = false }
                activeAudioSessionId = sessionId
            } catch (_: Exception) { releaseEffects() }
        }

        private fun releaseEffects() {
            try { equalizer?.release() } catch (_: Exception) {}
            try { bass?.release() } catch (_: Exception) {}
            try { virtualizer?.release() } catch (_: Exception) {}
            try { loudness?.release() } catch (_: Exception) {}
            equalizer = null; bass = null; virtualizer = null; loudness = null
        }

        fun equalizerPresets(): List<String> {
            prepareEffects(activeAudioSessionId)
            val eq = equalizer ?: return emptyList()
            return try { (0 until eq.numberOfPresets).map { eq.getPresetName(it.toShort()) } } catch (_: Exception) { emptyList() }
        }

        fun selectEqualizerPreset(index: Int): Boolean {
            val eq = equalizer ?: return false
            return try { eq.usePreset(index.toShort()); true } catch (_: Exception) { false }
        }

        fun toggleBass(): Boolean? {
            val effect = bass ?: return null
            return try { effect.enabled = !effect.enabled; effect.enabled } catch (_: Exception) { null }
        }

        fun toggleVirtualizer(): Boolean? {
            val effect = virtualizer ?: return null
            return try { effect.enabled = !effect.enabled; effect.enabled } catch (_: Exception) { null }
        }

        // Adds a moderate, session-level loudness lift. This is not ReplayGain metadata normalization.
        fun toggleLoudness(): Boolean? {
            val effect = loudness ?: return null
            return try { effect.enabled = !effect.enabled; effect.enabled } catch (_: Exception) { null }
        }

        fun scheduleSleepTimer(minutes: Int) { serviceInstance?.scheduleTimer(minutes) }
        fun cancelSleepTimer() { serviceInstance?.cancelTimer() }
        fun fadeOutNow() { serviceInstance?.beginFadeOut() }
    }

    override fun onCreate() {
        super.onCreate()
        serviceInstance = this
        val player = ExoPlayer.Builder(this)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            true
        )
        player.setHandleAudioBecomingNoisy(true)
        activeAudioSessionId = player.audioSessionId
        prepareEffects(activeAudioSessionId)
        player.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                activeAudioSessionId = audioSessionId
                prepareEffects(audioSessionId)
            }
        })
        restoreQueue(player)
        mediaSession = MediaSession.Builder(this, player).build()
        val endAt = prefs.getLong("sleep_end_at", 0L)
        if (endAt > System.currentTimeMillis()) {
            timerTask = Runnable { beginFadeOut() }
            timerHandler.postDelayed(timerTask!!, endAt - System.currentTimeMillis())
        } else if (endAt != 0L) {
            prefs.edit().remove("sleep_end_at").apply()
        }
    }

    private fun scheduleTimer(minutes: Int) {
        cancelTimer()
        if (minutes <= 0) return
        prefs.edit().putLong("sleep_end_at", System.currentTimeMillis() + minutes * 60_000L).apply()
        timerTask = Runnable { beginFadeOut() }
        timerHandler.postDelayed(timerTask!!, minutes * 60_000L)
    }

    private fun cancelTimer() {
        timerTask?.let { timerHandler.removeCallbacks(it) }
        timerTask = null
        prefs.edit().remove("sleep_end_at").apply()
    }

    private fun beginFadeOut() {
        timerTask?.let { timerHandler.removeCallbacks(it) }
        timerTask = null
        prefs.edit().remove("sleep_end_at").apply()
        val player = mediaSession?.player ?: return
        val startVolume = player.volume
        val startedAt = System.currentTimeMillis()
        val fade = object : Runnable {
            override fun run() {
                val fraction = ((System.currentTimeMillis() - startedAt) / 10_000f).coerceIn(0f, 1f)
                player.volume = max(0f, startVolume * (1f - fraction))
                if (fraction >= 1f) {
                    player.pause()
                    player.volume = startVolume
                } else timerHandler.postDelayed(this, 250L)
            }
        }
        timerHandler.post(fade)
    }

    private fun restoreQueue(player: ExoPlayer) {
        try {
            val saved = JSONArray(prefs.getString("queue", "[]"))
            if (saved.length() == 0) return
            val items = (0 until saved.length()).map { i ->
                val item = saved.getJSONObject(i)
                MediaItem.Builder()
                    .setUri(Uri.parse(item.getString("uri")))
                    .setMediaMetadata(MediaMetadata.Builder().setTitle(item.optString("title", "Local audio")).build())
                    .build()
            }
            val index = prefs.getInt("queue_index", 0).coerceIn(0, items.lastIndex)
            val position = prefs.getLong("resume_position", 0L).coerceAtLeast(0L)
            player.setMediaItems(items, index, position)
            player.prepare()
        } catch (_: Exception) {}
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onDestroy() {
        timerTask?.let { timerHandler.removeCallbacks(it) }
        serviceInstance = null
        mediaSession?.run {
            try {
                prefs.edit().putLong("resume_position", player.currentPosition)
                    .putInt("queue_index", player.currentMediaItemIndex).apply()
            } catch (_: Exception) {}
            player.release()
            release()
        }
        mediaSession = null
        releaseEffects()
        activeAudioSessionId = 0
        super.onDestroy()
    }
}
