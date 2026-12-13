package com.novadigital.novamusic

import android.Manifest
import android.content.ComponentName
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.setPadding
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import android.app.AlertDialog
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max

@OptIn(UnstableApi::class)
class MainActivity : ComponentActivity() {
    private data class Track(val uri: Uri, val name: String)
    private val tracks = mutableListOf<Track>()
    private val favourites = mutableSetOf<String>()
    private val playlists = linkedMapOf<String, MutableList<String>>()
    private var controller: MediaController? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var time: TextView
    private lateinit var library: LinearLayout
    private lateinit var play: Button
    private lateinit var seek: SeekBar
    private lateinit var volume: SeekBar
    private var seeking = false
    private var lastPersistAt = 0L
    private var driving = false
    private var libraryQuery = ""
    private var sortLibraryByTitle = false
    private val prefs by lazy { getSharedPreferences("nova_music", MODE_PRIVATE) }

    private val picker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { selected ->
        selected.forEach { uri ->
            try { contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            if (tracks.none { it.uri == uri }) tracks.add(Track(uri, displayName(uri)))
        }
        saveLibrary()
        renderLibrary()
        if (controller?.mediaItemCount == 0 && tracks.isNotEmpty()) playTrack(0)
    }

    private val permissionRequest = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val progress = object : Runnable {
        override fun run() {
            val c = controller
            if (c != null && !seeking) {
                val duration = c.duration.coerceAtLeast(0L)
                seek.max = duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                seek.progress = c.currentPosition.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                time.text = formatTime(c.currentPosition) + " / " + if (duration > 0) formatTime(duration) else "--:--"
                play.text = if (c.isPlaying) "PAUSE" else "PLAY"
                title.text = c.mediaMetadata.title?.toString() ?: "Choose music stored on your phone"
                if (System.currentTimeMillis() - lastPersistAt >= 5000L) {
                    prefs.edit().putLong("resume_position", c.currentPosition).putInt("queue_index", c.currentMediaItemIndex).apply()
                    lastPersistAt = System.currentTimeMillis()
                }
            }
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xFF0A0A12.toInt()
        window.navigationBarColor = 0xFF0A0A12.toInt()
        loadLibrary()
        requestNotificationPermission()
        buildInterface()
        connectPlayback()
        handler.post(progress)
    }

    private fun requestNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            permissionRequest.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun buildInterface() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 18, 18, 12)
            setBackgroundColor(0xFF0A0A12.toInt())
        }
        fun label(value: String, size: Float, color: Int = -1) = TextView(this).apply {
            text = value; textSize = size; setTextColor(color); gravity = Gravity.CENTER
            setPadding(4, 7, 4, 7)
        }
        fun button(value: String, action: () -> Unit) = Button(this).apply { text = value; setOnClickListener { action() } }
        root.addView(label("NOVA MUSIC", 27f, 0xFFB69CFF.toInt()))
        root.addView(label("YOUR MUSIC. YOUR PHONE. YOUR FREEDOM.", 10f, 0xFF9B98A8.toInt()))
        title = label("Choose music stored on your phone", 19f)
        root.addView(title)
        status = label("Offline library • Background playback • No account", 11f, 0xFFB7B4C4.toInt())
        root.addView(status)
        root.addView(button("＋  ADD OFFLINE MUSIC") { picker.launch(arrayOf("audio/*")) })
        seek = SeekBar(this).apply { setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar: SeekBar?) { seeking = true }
            override fun onStopTrackingTouch(bar: SeekBar?) { controller?.seekTo(bar?.progress?.toLong() ?: 0L); seeking = false }
            override fun onProgressChanged(bar: SeekBar?, value: Int, user: Boolean) {}
        }) }
        root.addView(seek)
        time = label("00:00 / --:--", 11f, 0xFFB7B4C4.toInt())
        root.addView(time)
        val controls = LinearLayout(this).apply { gravity = Gravity.CENTER }
        controls.addView(button("PREV") { controller?.seekToPreviousMediaItem() })
        play = button("PLAY") { togglePlayback() }
        controls.addView(play)
        controls.addView(button("NEXT") { controller?.seekToNextMediaItem() })
        root.addView(controls)
        val modes = LinearLayout(this).apply { gravity = Gravity.CENTER }
        modes.addView(button("SHUFFLE") { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled; status.text = if (it.shuffleModeEnabled) "Shuffle on" else "Shuffle off" } })
        modes.addView(button("REPEAT") { controller?.let { it.repeatMode = (it.repeatMode + 1) % 3; status.text = listOf("Repeat off", "Repeat one", "Repeat all")[it.repeatMode] } })
        modes.addView(button("♥ FAVOURITE") { toggleFavourite() })
        modes.addView(button("PLAYLISTS") { showPlaylists() })
        root.addView(modes)
        root.addView(label("VOLUME · SAFE LISTENING", 12f, 0xFFB69CFF.toInt()))
        volume = SeekBar(this).apply {
            max = 100; progress = prefs.getInt("volume", 70).coerceAtMost(75)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
                override fun onProgressChanged(bar: SeekBar?, value: Int, user: Boolean) {
                    val safe = value.coerceAtMost(75)
                    if (safe != value) progress = safe
                    controller?.volume = safe / 100f
                    if (user) { prefs.edit().putInt("volume", safe).apply(); status.text = if (safe >= 70) "High volume: protect your hearing" else "Volume adjusted" }
                }
            })
        }
        root.addView(volume)
        val effects = LinearLayout(this).apply { gravity = Gravity.CENTER }
        effects.addView(button("EQUALIZER") { showEqualizer() })
        effects.addView(button("BASS BOOST") { toggleBass() })
        effects.addView(button("VIRTUALIZER") { toggleVirtualizer() })
        effects.addView(button("LOUDNESS") { toggleLoudness() })
        root.addView(effects)
        val utilities = LinearLayout(this).apply { gravity = Gravity.CENTER }
        utilities.addView(button("SLEEP TIMER") { showSleepTimer() })
        utilities.addView(button("FADE OUT") { fadeOut() })
        utilities.addView(button("DRIVING MODE") { toggleDrivingMode() })
        utilities.addView(button("PLAYBACK SPEED") { showPlaybackSpeed() })
        root.addView(utilities)
        root.addView(label("MY OFFLINE LIBRARY", 13f, 0xFFB69CFF.toInt()))
        val search = EditText(this).apply {
            hint = "Search your songs"
            setSingleLine(true)
            setTextColor(-1)
            setHintTextColor(0xFF9B98A8.toInt())
            setOnEditorActionListener { _, _, _ -> false }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) { libraryQuery = text?.toString().orEmpty(); renderLibrary() }
                override fun afterTextChanged(text: android.text.Editable?) {}
            })
        }
        root.addView(search)
        root.addView(button("SORT A–Z / ORIGINAL ORDER") { sortLibraryByTitle = !sortLibraryByTitle; renderLibrary() })
        val scroll = ScrollView(this)
        library = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(library)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(label("Safe listening: keep volume comfortable and take regular breaks.", 10f, 0xFF9B98A8.toInt()))
        setContentView(root)
        renderLibrary()
    }

    private fun connectPlayback() {
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
        controllerFuture?.addListener({
            try {
                controller = controllerFuture?.get()
                controller?.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) { play.text = if (isPlaying) "PAUSE" else "PLAY" }
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        title.text = mediaItem?.mediaMetadata?.title ?: "NOVA MUSIC"
                        val pending = prefs.getInt("play_next_count", 0)
                        if (pending > 0) prefs.edit().putInt("play_next_count", pending - 1).apply()
                        persistControllerQueue()
                        renderLibrary()
                    }
                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) { status.text = "This audio file could not be played. Try another file."; play.text = "PLAY" }
                })
                controller?.volume = volume.progress / 100f
                if (tracks.isNotEmpty() && controller?.mediaItemCount == 0) playTrack(0)
            } catch (_: Exception) { status.text = "Playback service could not start. Please reopen the app." }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun playTrack(i: Int) {
        val c = controller ?: run { status.text = "Starting player…"; return }
        if (i !in tracks.indices) return
        val items = tracks.map { track ->
            MediaItem.Builder().setUri(track.uri).setMediaMetadata(MediaMetadata.Builder().setTitle(track.name).build()).build()
        }
        persistQueue(items, i)
        prefs.edit().putInt("play_next_count", 0).apply()
        c.setMediaItems(items, i, 0L)
        c.prepare()
        c.play()
        title.text = tracks[i].name
        status.text = "Playing from your phone • Offline"
        renderLibrary()
    }

    private fun persistQueue(items: List<MediaItem>, startIndex: Int) {
        val json = JSONArray()
        items.forEach { item ->
            val uri = item.localConfiguration?.uri?.toString() ?: return@forEach
            json.put(JSONObject().put("uri", uri).put("title", item.mediaMetadata.title?.toString() ?: "Local audio"))
        }
        prefs.edit().putString("queue", json.toString()).putInt("queue_index", startIndex).putLong("resume_position", 0L).apply()
    }


    // Inserts a song after the current item without replacing the active playlist.
    private fun addPlayNext(index: Int) {
        val c = controller ?: return
        if (index !in tracks.indices) return
        val track = tracks[index]
        val item = MediaItem.Builder().setUri(track.uri)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(track.name).build())
            .build()
        if (c.mediaItemCount == 0) {
            c.setMediaItem(item)
            c.prepare()
            c.play()
            persistControllerQueue()
            status.text = "Playing selected song."
            return
        }
        val pending = prefs.getInt("play_next_count", 0)
        val insertAt = (c.currentMediaItemIndex + 1 + pending).coerceAtMost(c.mediaItemCount)
        c.addMediaItem(insertAt, item)
        prefs.edit().putInt("play_next_count", pending + 1).apply()
        persistControllerQueue()
        status.text = "Added to Play Next. Your active queue is preserved."
    }

    private fun persistControllerQueue() {
        val c = controller ?: return
        val json = JSONArray()
        for (i in 0 until c.mediaItemCount) {
            val item = c.getMediaItemAt(i)
            val uri = item.localConfiguration?.uri?.toString() ?: continue
            json.put(JSONObject().put("uri", uri)
                .put("title", item.mediaMetadata.title?.toString() ?: "Local audio"))
        }
        prefs.edit().putString("queue", json.toString())
            .putInt("queue_index", c.currentMediaItemIndex.coerceAtLeast(0)).apply()
    }

    private fun togglePlayback() {
        val c = controller ?: return
        if (c.isPlaying) c.pause() else if (c.mediaItemCount > 0) c.play() else if (tracks.isNotEmpty()) playTrack(0) else picker.launch(arrayOf("audio/*"))
    }

    private fun renderLibrary() {
        if (!::library.isInitialized) return
        library.removeAllViews()
        if (tracks.isEmpty()) library.addView(TextView(this).apply { text = "Your songs will appear here."; setTextColor(-1); setPadding(12) })
        val visibleTracks = tracks.withIndex().filter { it.value.name.contains(libraryQuery, ignoreCase = true) }
            .let { if (sortLibraryByTitle) it.sortedBy { entry -> entry.value.name.lowercase() } else it }
        visibleTracks.forEach { entry ->
            val i = entry.index
            val track = entry.value
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            row.addView(Button(this).apply {
                text = (if (controller?.currentMediaItemIndex == i) "▶  " else "♪  ") + track.name
                isAllCaps = false
                setOnClickListener { playTrack(i) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(Button(this).apply {
                text = "NEXT"
                setOnClickListener { addPlayNext(i) }
            })
            row.addView(Button(this).apply {
                text = if (favourites.contains(track.uri.toString())) "♥" else "♡"
                setOnClickListener {
                    val key = track.uri.toString()
                    if (!favourites.add(key)) favourites.remove(key)
                    prefs.edit().putStringSet("favourites", favourites.toSet()).apply()
                    renderLibrary()
                }
            })
            row.addView(Button(this).apply { text = "×"; setOnClickListener {
                tracks.removeAt(i); saveLibrary(); renderLibrary()
                if (tracks.isEmpty()) { controller?.stop(); title.text = "Choose music stored on your phone" }
            } })
            library.addView(row)
        }
        library.addView(Button(this).apply { text = "SHOW FAVOURITES"; setOnClickListener {
            val names = tracks.filter { favourites.contains(it.uri.toString()) }.map { it.name }
            AlertDialog.Builder(this@MainActivity).setTitle("Favourite songs").setItems(names.toTypedArray()) { _, which ->
                val selected = tracks.filter { favourites.contains(it.uri.toString()) }
                playTrack(tracks.indexOf(selected[which]))
            }.setNegativeButton("Close", null).show()
        } })
    }

    private fun showPlaylists() {
        val names = playlists.keys.toList()
        AlertDialog.Builder(this).setTitle("Your playlists")
            .setItems((names + "＋ Create playlist").toTypedArray()) { _, which ->
                if (which == names.size) createPlaylist()
                else {
                    val chosen = playlists[names[which]].orEmpty().mapNotNull { key -> tracks.find { it.uri.toString() == key } }
                    if (chosen.isEmpty()) status.text = "This playlist has no available songs."
                    else {
                        val items = chosen.map { track -> MediaItem.Builder().setUri(track.uri).setMediaMetadata(MediaMetadata.Builder().setTitle(track.name).build()).build() }
                        persistQueue(items, 0)
                        prefs.edit().putInt("play_next_count", 0).apply()
                        controller?.setMediaItems(items)
                        controller?.prepare()
                        controller?.play()
                        status.text = "Playing playlist: " + names[which]
                    }
                }
            }.setNegativeButton("Close", null).show()
    }

    private fun createPlaylist() {
        val nameInput = EditText(this).apply { hint = "Playlist name"; setSingleLine(true) }
        AlertDialog.Builder(this).setTitle("New playlist").setView(nameInput)
            .setPositiveButton("Choose songs") { _, _ ->
                val name = nameInput.text.toString().trim()
                if (name.isBlank()) { status.text = "Enter a playlist name."; return@setPositiveButton }
                val checked = BooleanArray(tracks.size)
                AlertDialog.Builder(this).setTitle("Add songs to " + name)
                    .setMultiChoiceItems(tracks.map { it.name }.toTypedArray(), checked) { _, which, selected -> checked[which] = selected }
                    .setPositiveButton("Save") { _, _ ->
                        playlists[name] = tracks.filterIndexed { i, _ -> checked[i] }.map { it.uri.toString() }.toMutableList()
                        savePlaylists()
                        status.text = "Playlist saved: " + name
                    }.setNegativeButton("Cancel", null).show()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun savePlaylists() {
        val json = JSONObject()
        playlists.forEach { (name, uris) -> json.put(name, JSONArray(uris)) }
        prefs.edit().putString("playlists", json.toString()).apply()
    }

    private fun toggleFavourite() {
        val c = controller ?: return
        val uri = c.currentMediaItem?.localConfiguration?.uri?.toString() ?: return
        if (!favourites.add(uri)) favourites.remove(uri)
        prefs.edit().putStringSet("favourites", favourites.toSet()).apply()
        status.text = if (favourites.contains(uri)) "Added to favourites" else "Removed from favourites"
        renderLibrary()
    }

    private fun showEqualizer() {
        val presets = PlaybackService.equalizerPresets()
        if (presets.isEmpty()) { status.text = "Start a song first, or equalizer is unavailable."; return }
        AlertDialog.Builder(this).setTitle("Equalizer presets").setItems(presets.toTypedArray()) { _, which ->
            status.text = if (PlaybackService.selectEqualizerPreset(which)) "Equalizer: " + presets[which] else "Preset unavailable"
        }.show()
    }

    private fun toggleBass() {
        val enabled = PlaybackService.toggleBass()
        status.text = when (enabled) {
            true -> "Bass boost enabled"
            false -> "Bass boost disabled"
            null -> "Start a song first, or bass boost is unsupported."
        }
    }

    private fun toggleVirtualizer() {
        val enabled = PlaybackService.toggleVirtualizer()
        status.text = when (enabled) {
            true -> "3D virtualizer enabled"
            false -> "3D virtualizer disabled"
            null -> "Start a song first, or virtualizer is unsupported."
        }
    }

    private fun toggleLoudness() {
        val enabled = PlaybackService.toggleLoudness()
        status.text = when (enabled) {
            true -> "Loudness enhancement enabled • reduce volume if sound becomes too strong"
            false -> "Loudness enhancement disabled"
            null -> "Start a song first, or loudness enhancement is unsupported."
        }
    }

    private fun showSleepTimer() {
        val choices = arrayOf("15 minutes", "30 minutes", "45 minutes", "60 minutes", "90 minutes", "Cancel timer")
        AlertDialog.Builder(this).setTitle("Sleep timer (continues with screen off)").setItems(choices) { _, which ->
            if (which == 5) {
                PlaybackService.cancelSleepTimer()
                status.text = "Sleep timer cancelled"
            } else {
                val minutes = listOf(15, 30, 45, 60, 90)[which]
                PlaybackService.scheduleSleepTimer(minutes)
                status.text = "Sleep timer set for $minutes minutes. It will work in the background."
            }
        }.show()
    }

    private fun fadeOut() {
        PlaybackService.fadeOutNow()
        status.text = "Gradually fading out over 10 seconds"
    }

    private fun showPlaybackSpeed() {
        val speeds = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
        val labels = speeds.map { it.toString() + "×" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Playback speed").setItems(labels) { _, which ->
            controller?.setPlaybackSpeed(speeds[which])
            status.text = "Playback speed: " + labels[which]
        }.show()
    }

    private fun toggleDrivingMode() {
        driving = !driving
        play.text = if (driving) "▶  PLAY / PAUSE" else if (controller?.isPlaying == true) "PAUSE" else "PLAY"
        status.text = if (driving) "Driving mode on • Use voice/steering controls; do not handle phone while driving" else "Driving mode off"
        volume.progress = if (driving) minOf(volume.progress, 60) else volume.progress
    }

    private fun displayName(uri: Uri): String {
        var result = "Local audio"
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) result = it.getString(0) ?: result
        }
        return result
    }

    private fun saveLibrary() {
        val json = JSONArray()
        tracks.forEach { json.put(JSONObject().put("uri", it.uri.toString()).put("name", it.name)) }
        prefs.edit().putString("library", json.toString()).apply()
    }

    private fun loadLibrary() {
        favourites.addAll(prefs.getStringSet("favourites", emptySet()) ?: emptySet())
        try {
            val saved = JSONObject(prefs.getString("playlists", "{}"))
            saved.keys().forEach { name ->
                val values = saved.getJSONArray(name)
                playlists[name] = (0 until values.length()).map { values.getString(it) }.toMutableList()
            }
        } catch (_: Exception) {}
        try {
            val json = JSONArray(prefs.getString("library", "[]"))
            for (i in 0 until json.length()) {
                val item = json.getJSONObject(i)
                val uri = Uri.parse(item.getString("uri"))
                try { contentResolver.openFileDescriptor(uri, "r")?.close(); tracks.add(Track(uri, item.getString("name"))) } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    private fun formatTime(ms: Long): String {
        val seconds = (ms / 1000).coerceAtLeast(0)
        return "%02d:%02d".format(seconds / 60, seconds % 60)
    }

    override fun onDestroy() {
        handler.removeCallbacks(progress)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        super.onDestroy()
    }
}