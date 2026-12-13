package com.novadigital.novamusic

import android.app.Activity
import android.app.AlertDialog
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.setPadding
import kotlin.math.PI
import kotlin.math.sin

class MainActivity : ComponentActivity() {
    private data class Track(val uri: Uri, val name: String)
    private val tracks = mutableListOf<Track>()
    private var index = -1
    private var player: MediaPlayer? = null
    private var eightD = false
    private var bass: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private var equalizer: Equalizer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var phase = 0.0
    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private lateinit var playButton: Button
    private val picker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { uri ->
            try { contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            val name = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "Local audio"
            if (tracks.none { it.uri == uri }) tracks.add(Track(uri, name))
        }
        refreshList()
        if (index < 0 && tracks.isNotEmpty()) selectTrack(0)
    }
    private val spatial = object : Runnable {
        override fun run() {
            if (eightD && player?.isPlaying == true) {
                phase += 0.045
                val pan = sin(phase).toFloat()
                val left = (1f - pan) / 2f
                val right = (1f + pan) / 2f
                player?.setVolume(left, right)
            }
            handler.postDelayed(this, 45)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(10, 10, 18)
        window.navigationBarColor = android.graphics.Color.rgb(10, 10, 18)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22)
            setBackgroundColor(android.graphics.Color.rgb(10, 10, 18))
        }
        fun text(value: String, size: Float, color: Int = 0xFFFFFFFF.toInt()) = TextView(this).apply {
            this.text = value; textSize = size; setTextColor(color); gravity = Gravity.CENTER
        }
        root.addView(text("NOVA MUSIC", 27f, 0xFFB69CFF.toInt()))
        root.addView(text("YOUR MUSIC. YOUR PHONE. YOUR FREEDOM.", 10f, 0xFF9B98A8.toInt()))
        title = text("Choose music stored on your phone", 18f)
        root.addView(title)
        status = text("Offline player • No account • No streaming data", 12f, 0xFFB7B4C4.toInt())
        root.addView(status)
        val choose = Button(this).apply { text = "＋  ADD OFFLINE MUSIC"; setOnClickListener { picker.launch(arrayOf("audio/*")) } }
        root.addView(choose)
        val controls = LinearLayout(this).apply { gravity = Gravity.CENTER; orientation = LinearLayout.HORIZONTAL }
        fun button(label: String, action: () -> Unit): Button = Button(this).apply { text = label; setOnClickListener { action() } }
        controls.addView(button("PREVIOUS") { if (tracks.isNotEmpty()) selectTrack((index - 1 + tracks.size) % tracks.size) })
        playButton = button("PLAY") { togglePlayback() }
        controls.addView(playButton)
        controls.addView(button("NEXT") { if (tracks.isNotEmpty()) selectTrack((index + 1) % tracks.size) })
        root.addView(controls)
        val modes = LinearLayout(this).apply { gravity = Gravity.CENTER }
        modes.addView(button("NORMAL STEREO") { set8D(false) })
        modes.addView(button("✦ 8D MODE") { set8D(!eightD) })
        root.addView(modes)
        root.addView(text("SOUND ENHANCEMENT", 13f, 0xFFB69CFF.toInt()))
        root.addView(button("BASS BOOST: ON / OFF") { toggleBass() })
        root.addView(button("3D VIRTUALIZER: ON / OFF") { toggleVirtualizer() })
        root.addView(button("EQUALIZER PRESETS") { showEqualizer() })
        root.addView(button("SLEEP TIMER · 30 MIN") {
            handler.postDelayed({ pausePlayback() }, 30 * 60 * 1000L)
            status.text = "Sleep timer set for 30 minutes"
        })
        root.addView(text("MY OFFLINE LIBRARY", 14f, 0xFFB69CFF.toInt()))
        val scroll = ScrollView(this)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(text("Listen comfortably. Keep volume at a safe level.", 11f, 0xFF9B98A8.toInt()))
        setContentView(root)
        handler.post(spatial)
    }

    private fun refreshList() {
        list.removeAllViews()
        if (tracks.isEmpty()) {
            list.addView(TextView(this).apply { text = "Your songs will appear here."; setTextColor(-1); setPadding(12) })
        }
        tracks.forEachIndexed { i, track ->
            list.addView(Button(this).apply {
                text = (if (i == index) "▶  " else "♪  ") + track.name
                setOnClickListener { selectTrack(i) }
            })
        }
    }

    private fun selectTrack(i: Int) {
        if (i !in tracks.indices) return
        index = i
        try {
            player?.release()
            player = MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                setDataSource(this@MainActivity, tracks[i].uri)
                setOnPreparedListener { it.start(); playButton.text = "PAUSE"; attachEffects(it.audioSessionId); refreshList() }
                setOnCompletionListener { if (tracks.isNotEmpty()) selectTrack((index + 1) % tracks.size) }
                setOnErrorListener { _, _, _ -> status.text = "Couldn't play this file. Try another audio format."; true }
                prepareAsync()
            }
            title.text = tracks[i].name
            status.text = "Loading local audio…"
        } catch (_: Exception) { status.text = "Unable to open this audio file." }
    }

    private fun attachEffects(session: Int) {
        try {
            equalizer?.release(); bass?.release(); virtualizer?.release()
            equalizer = Equalizer(0, session).apply { enabled = true }
            bass = BassBoost(0, session).apply { setStrength(450); enabled = false }
            virtualizer = Virtualizer(0, session).apply { setStrength(500); enabled = false }
        } catch (_: Exception) { status.text = "Some audio effects are not supported on this device." }
    }

    private fun togglePlayback() {
        val p = player
        if (p == null) { if (tracks.isNotEmpty()) selectTrack(if (index < 0) 0 else index); else picker.launch(arrayOf("audio/*")); return }
        if (p.isPlaying) pausePlayback() else { p.start(); playButton.text = "PAUSE" }
    }
    private fun pausePlayback() { player?.pause(); player?.setVolume(1f, 1f); playButton.text = "PLAY" }
    private fun set8D(enabled: Boolean) {
        eightD = enabled
        if (!enabled) player?.setVolume(1f, 1f)
        status.text = if (enabled) "8D spatial panning enabled • Headphones recommended" else "Normal stereo playback enabled"
    }
    private fun toggleBass() { bass?.let { it.enabled = !it.enabled; status.text = "Bass boost " + if (it.enabled) "enabled" else "disabled" } ?: run { status.text = "Play a song first." } }
    private fun toggleVirtualizer() { virtualizer?.let { it.enabled = !it.enabled; status.text = "3D virtualizer " + if (it.enabled) "enabled" else "disabled" } ?: run { status.text = "Play a song first." } }
    private fun showEqualizer() {
        val eq = equalizer ?: run { status.text = "Play a song first."; return }
        val presets = (0 until eq.numberOfPresets).map { eq.getPresetName(it.toShort()) }
        if (presets.isEmpty()) { status.text = "No equalizer presets on this device."; return }
        AlertDialog.Builder(this).setTitle("Equalizer presets").setItems(presets.toTypedArray()) { _, which ->
            try { eq.usePreset(which.toShort()); status.text = "Preset: " + presets[which] } catch (_: Exception) {}
        }.show()
    }
    override fun onDestroy() {
        handler.removeCallbacks(spatial)
        player?.release(); player = null
        equalizer?.release(); bass?.release(); virtualizer?.release()
        super.onDestroy()
    }
}
