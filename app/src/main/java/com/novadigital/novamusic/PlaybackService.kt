package com.novadigital.novamusic

import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null

    companion object {
        @Volatile var activeAudioSessionId: Int = 0
            private set
        private var equalizer: Equalizer? = null
        private var bass: BassBoost? = null
        private var virtualizer: Virtualizer? = null

        private fun prepareEffects(sessionId: Int) {
            if (sessionId <= 0 || activeAudioSessionId == sessionId && equalizer != null) return
            releaseEffects()
            try {
                equalizer = Equalizer(0, sessionId).apply { enabled = true }
                bass = BassBoost(0, sessionId).apply { setStrength(350); enabled = false }
                virtualizer = Virtualizer(0, sessionId).apply { setStrength(350); enabled = false }
                activeAudioSessionId = sessionId
            } catch (_: Exception) {
                releaseEffects()
            }
        }

        private fun releaseEffects() {
            try { equalizer?.release() } catch (_: Exception) {}
            try { bass?.release() } catch (_: Exception) {}
            try { virtualizer?.release() } catch (_: Exception) {}
            equalizer = null; bass = null; virtualizer = null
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
    }

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this).build()
        activeAudioSessionId = player.audioSessionId
        prepareEffects(activeAudioSessionId)
        player.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                activeAudioSessionId = audioSessionId
                prepareEffects(audioSessionId)
            }
        })
        mediaSession = MediaSession.Builder(this, player).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onDestroy() {
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        releaseEffects()
        activeAudioSessionId = 0
        super.onDestroy()
    }
}