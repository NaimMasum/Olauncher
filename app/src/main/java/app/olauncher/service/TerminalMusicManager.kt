package app.olauncher.service

import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.MediaMetadataRetriever
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import android.util.Log
import android.view.KeyEvent
import app.olauncher.data.Prefs
import java.io.File
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

data class MusicTrack(
    val id: Long,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val filePath: String,
    val uri: Uri
)

data class DiscoveredFolder(
    val path: String,
    val name: String,
    val trackCount: Int
)

class TerminalMusicManager private constructor(private val appContext: Context) {

    companion object {
        private const val TAG = "TerminalMusic"
        const val MUSICOLET_PACKAGE = "in.krosbits.musicolet"
        const val MUSICOLET_BROWSER_SERVICE = "in.krosbits.musicolet.MediaBrowserServiceImpl"
        const val MUSICOLET_MEDIA_BUTTON_RECEIVER = "in.krosbits.musicolet.RemoteMediaControlReceiver"

        @Volatile
        private var INSTANCE: TerminalMusicManager? = null

        fun getInstance(context: Context): TerminalMusicManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: TerminalMusicManager(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    enum class MusicBackend {
        MUSICOLET,
        STANDALONE
    }

    private val prefs = Prefs(appContext)
    private var mediaPlayer: MediaPlayer? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val playlist = mutableListOf<MusicTrack>()
    private var shuffledIndices = mutableListOf<Int>()
    private var currentIndex: Int = -1

    private var _isPlaying: Boolean = false

    // Musicolet Integration State
    private var musicoletController: MediaController? = null
    private var mediaBrowser: MediaBrowser? = null
    private var isMusicoletPlaying: Boolean = false
    private var musicoletTrack: MusicTrack? = null
    private var musicoletPositionMs: Long = 0L
    private var musicoletDurationMs: Long = 0L
    private var musicoletLastPositionUpdate: Long = 0L

    var backend: MusicBackend
        get() {
            if (!isMusicoletInstalled()) return MusicBackend.STANDALONE
            return if (prefs.terminalMusicBackend.equals("standalone", ignoreCase = true)) {
                MusicBackend.STANDALONE
            } else {
                MusicBackend.MUSICOLET
            }
        }
        set(value) {
            prefs.terminalMusicBackend = value.name.lowercase()
            if (value == MusicBackend.MUSICOLET) {
                if (mediaPlayer?.isPlaying == true) {
                    mediaPlayer?.pause()
                    _isPlaying = false
                }
                initMusicoletIntegration()
            }
            notifyTrackChanged()
            notifyStateChanged()
        }

    fun isMusicoletInstalled(): Boolean {
        return try {
            appContext.packageManager.getPackageInfo(MUSICOLET_PACKAGE, 0)
            true
        } catch (e: Exception) {
            false
        }
    }

    val isPlaying: Boolean
        get() {
            return if (backend == MusicBackend.MUSICOLET) {
                isMusicoletPlaying
            } else {
                _isPlaying
            }
        }

    var isShuffle: Boolean
        get() = prefs.terminalMusicShuffle
        set(value) {
            prefs.terminalMusicShuffle = value
            if (backend == MusicBackend.MUSICOLET) {
                try {
                    musicoletController?.transportControls?.sendCustomAction("Shuffle mode on/off", null)
                } catch (e: Exception) {
                    Log.w(TAG, "Error setting Musicolet shuffle: ${e.message}")
                }
            } else {
                buildShuffleIndices()
            }
            notifyStateChanged()
        }

    var loopMode: Int // 0: Off, 1: Loop All, 2: Loop One
        get() = prefs.terminalMusicLoop
        set(value) {
            prefs.terminalMusicLoop = value
            notifyStateChanged()
        }

    var currentFolder: String
        get() = prefs.terminalMusicFolder
        set(value) {
            prefs.terminalMusicFolder = value
            scanMusicFolder(value)
        }

    interface MusicListener {
        fun onTrackChanged(track: MusicTrack?, isPlaying: Boolean)
        fun onPlaybackStateChanged(isPlaying: Boolean)
        fun onProgressUpdate(positionMs: Long, durationMs: Long)
        fun onSoundWaveUpdate(waveFrame: String)
        fun onFolderScanned(trackCount: Int, folderPath: String)
    }

    private val listeners = mutableListOf<MusicListener>()

    fun addListener(listener: MusicListener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener)
            listener.onTrackChanged(getCurrentTrack(), isPlaying)
            listener.onPlaybackStateChanged(isPlaying)
        }
    }

    fun removeListener(listener: MusicListener) {
        listeners.remove(listener)
    }

    private var pendingRestoreSeekMs: Long = 0L
    private var hasAttemptedAutoRestore: Boolean = false

    private fun savePlaybackState(playing: Boolean = isPlaying, posMs: Long? = null) {
        if (backend == MusicBackend.MUSICOLET) return
        val actualPos = posMs ?: try {
            mediaPlayer?.currentPosition?.toLong() ?: pendingRestoreSeekMs
        } catch (_: Exception) {
            pendingRestoreSeekMs
        }
        prefs.terminalMusicLastIndex = currentIndex
        prefs.terminalMusicLastPath = getCurrentTrack()?.filePath ?: prefs.terminalMusicLastPath
        prefs.terminalMusicLastPosMs = actualPos.coerceAtLeast(0L)
        prefs.terminalMusicWasPlaying = playing
    }

    // Animation & Progress Runnable
    private var animTick = 0
    private val waveBlocks = charArrayOf(' ', ' ', '▂', '▃', '▄', '▅', '▆', '▇', '█')
    private val numBands = 22
    private val bandLevels = FloatArray(numBands) { 0.2f }

    private val updateRunnable = object : Runnable {
        override fun run() {
            if (isPlaying) {
                var pos = 0L
                var dur = 0L

                if (backend == MusicBackend.MUSICOLET) {
                    val elapsed = System.currentTimeMillis() - musicoletLastPositionUpdate
                    pos = (musicoletPositionMs + elapsed).coerceAtLeast(0L)
                    dur = musicoletDurationMs
                    if (dur > 0 && pos > dur) pos = dur
                } else if (mediaPlayer != null) {
                    pos = try { mediaPlayer?.currentPosition?.toLong() ?: 0L } catch (e: Exception) { 0L }
                    dur = try { mediaPlayer?.duration?.toLong() ?: 0L } catch (e: Exception) { 0L }
                }

                // Sound equalizer wave animation calculation
                animTick++
                val sb = StringBuilder(numBands)
                for (i in 0 until numBands) {
                    val freq = 0.35 + (i * 0.18)
                    val s1 = sin(animTick * freq + i * 0.7)
                    val s2 = sin(animTick * 0.22 - i * 0.4)
                    val jitter = (Random.nextFloat() - 0.5f) * 0.25f
                    val target = ((s1 + s2) * 0.28 + 0.5 + jitter).toFloat().coerceIn(0.05f, 0.98f)
                    bandLevels[i] = bandLevels[i] * 0.4f + target * 0.6f
                    val blockIdx = (bandLevels[i] * (waveBlocks.size - 1)).toInt().coerceIn(0, waveBlocks.size - 1)
                    sb.append(waveBlocks[blockIdx])
                }
                val waveString = sb.toString()

                for (l in listeners) {
                    l.onProgressUpdate(pos, dur)
                    l.onSoundWaveUpdate(waveString)
                }
                if (animTick % 20 == 0 && backend == MusicBackend.STANDALONE) {
                    savePlaybackState(playing = true, posMs = pos)
                }
                mainHandler.postDelayed(this, 65L) // ~15 FPS
            } else {
                val flatWave = " ".repeat(numBands)
                for (l in listeners) {
                    l.onSoundWaveUpdate(flatWave)
                }
            }
        }
    }

    private var cachedDiscoveredFolders: List<DiscoveredFolder>? = null
    private var lastDiscoverTime: Long = 0L

    init {
        Thread {
            if (isMusicoletInstalled()) {
                mainHandler.post { initMusicoletIntegration() }
            }
            val currentFolder = prefs.terminalMusicFolder
            val count = scanMusicFolder(currentFolder)
            if (count == 0) {
                val discovered = discoverAudioFolders(forceRefresh = true)
                val best = discovered.firstOrNull { it.trackCount > 0 }
                if (best != null) {
                    prefs.terminalMusicFolder = best.path
                    scanMusicFolder(best.path)
                }
            }
            mainHandler.post {
                notifyTrackChanged()
                notifyStateChanged()
            }
        }.start()
    }

    // ==========================================
    // Musicolet Backend Engine
    // ==========================================

    private val musicoletCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            mainHandler.post {
                val playing = state?.state == PlaybackState.STATE_PLAYING
                isMusicoletPlaying = playing
                musicoletPositionMs = state?.position ?: 0L
                musicoletLastPositionUpdate = System.currentTimeMillis()

                if (backend == MusicBackend.MUSICOLET) {
                    _isPlaying = playing
                    if (playing) {
                        mainHandler.removeCallbacks(updateRunnable)
                        mainHandler.post(updateRunnable)
                    }
                    notifyStateChanged()
                }
            }
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            mainHandler.post {
                if (metadata != null) {
                    updateMusicoletMetadata(metadata)
                }
            }
        }

        override fun onSessionDestroyed() {
            mainHandler.post {
                isMusicoletPlaying = false
                musicoletController = null
                notifyStateChanged()
                // Reconnect if needed
                connectMediaBrowser()
            }
        }
    }

    private val activeSessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        val musicolet = controllers?.firstOrNull { it.packageName == MUSICOLET_PACKAGE }
        if (musicolet != null) {
            attachMusicoletController(musicolet)
        }
    }

    fun initMusicoletIntegration() {
        if (!isMusicoletInstalled()) return
        try {
            val sessionMgr = appContext.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            val listenerComp = ComponentName(appContext, TerminalNotificationListenerService::class.java)
            val sessions = sessionMgr?.getActiveSessions(listenerComp)
            val musicoletSession = sessions?.firstOrNull { it.packageName == MUSICOLET_PACKAGE }
            if (musicoletSession != null) {
                attachMusicoletController(musicoletSession)
            } else {
                connectMediaBrowser()
            }

            try {
                sessionMgr?.removeOnActiveSessionsChangedListener(activeSessionsListener)
                sessionMgr?.addOnActiveSessionsChangedListener(activeSessionsListener, listenerComp)
            } catch (e: Exception) {
                // ignore
            }
        } catch (e: Exception) {
            Log.w(TAG, "MediaSessionManager active sessions check failed: ${e.message}")
            connectMediaBrowser()
        }
    }

    private fun connectMediaBrowser() {
        if (mediaBrowser != null) return
        try {
            val comp = ComponentName(MUSICOLET_PACKAGE, MUSICOLET_BROWSER_SERVICE)
            mediaBrowser = MediaBrowser(appContext, comp, object : MediaBrowser.ConnectionCallback() {
                override fun onConnected() {
                    Log.d(TAG, "MediaBrowser connected to Musicolet")
                    val token = mediaBrowser?.sessionToken
                    if (token != null) {
                        attachMusicoletController(MediaController(appContext, token))
                    }
                }

                override fun onConnectionFailed() {
                    Log.w(TAG, "MediaBrowser connection to Musicolet failed")
                }
            }, null)
            mediaBrowser?.connect()
        } catch (e: Exception) {
            Log.e(TAG, "Failed connecting MediaBrowser: ${e.message}")
        }
    }

    private fun attachMusicoletController(controller: MediaController) {
        if (musicoletController?.sessionToken == controller.sessionToken) {
            return
        }
        try {
            musicoletController?.unregisterCallback(musicoletCallback)
        } catch (e: Exception) {}

        musicoletController = controller
        controller.registerCallback(musicoletCallback, mainHandler)

        controller.playbackState?.let {
            val playing = it.state == PlaybackState.STATE_PLAYING
            isMusicoletPlaying = playing
            musicoletPositionMs = it.position
            musicoletLastPositionUpdate = System.currentTimeMillis()
            if (backend == MusicBackend.MUSICOLET) {
                _isPlaying = playing
                if (playing) {
                    mainHandler.removeCallbacks(updateRunnable)
                    mainHandler.post(updateRunnable)
                }
                notifyStateChanged()
            }
        }

        controller.metadata?.let {
            updateMusicoletMetadata(it)
        }
    }

    private fun updateMusicoletMetadata(metadata: MediaMetadata) {
        val title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: "Musicolet Track"
        val artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: "Musicolet"
        val album = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: ""
        val duration = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION)
        musicoletDurationMs = duration

        val displayArtist = if (album.isNotBlank() && album != title) "$artist • $album" else artist

        musicoletTrack = MusicTrack(
            id = 0L,
            title = title,
            artist = displayArtist,
            durationMs = duration,
            filePath = "",
            uri = Uri.EMPTY
        )

        if (backend == MusicBackend.MUSICOLET) {
            notifyTrackChanged()
        }
    }

    fun sendMusicoletMediaKey(keyCode: Int) {
        try {
            val down = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
                component = ComponentName(MUSICOLET_PACKAGE, MUSICOLET_MEDIA_BUTTON_RECEIVER)
                putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            }
            val up = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
                component = ComponentName(MUSICOLET_PACKAGE, MUSICOLET_MEDIA_BUTTON_RECEIVER)
                putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_UP, keyCode))
            }
            appContext.sendBroadcast(down)
            appContext.sendBroadcast(up)
        } catch (e: Exception) {
            Log.e(TAG, "Failed sending media key to Musicolet: ${e.message}")
        }
    }

    fun openMusicoletApp(context: Context = appContext) {
        try {
            val intent = context.packageManager.getLaunchIntentForPackage(MUSICOLET_PACKAGE)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch Musicolet: ${e.message}")
        }
    }

    // ==========================================
    // Standalone Folder Scanning & Discovery
    // ==========================================

    fun discoverAudioFolders(forceRefresh: Boolean = false): List<DiscoveredFolder> {
        val now = System.currentTimeMillis()
        val cached = cachedDiscoveredFolders
        if (!forceRefresh && cached != null && (now - lastDiscoverTime) < 30_000L) {
            return cached
        }

        val folderCounts = mutableMapOf<String, Int>()
        val validExtensions = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus")

        // 1. Scan MediaStore (Android system index)
        try {
            val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            val projection = arrayOf(MediaStore.Audio.Media.DATA)
            appContext.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                val dataCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                while (cursor.moveToNext()) {
                    val filePath = if (dataCol >= 0) cursor.getString(dataCol) ?: "" else ""
                    if (filePath.isNotBlank()) {
                        val file = File(filePath)
                        if (validExtensions.contains(file.extension.lowercase())) {
                            val parent = file.parentFile?.absolutePath
                            if (parent != null) {
                                folderCounts[parent] = (folderCounts[parent] ?: 0) + 1
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed discovering folders from MediaStore: ${e.message}")
        }

        // 2. Scan standard directories & external storage mount points
        val commonDirs = mutableListOf(
            "/storage/emulated/0/Music",
            "/storage/emulated/0/Download",
            "/storage/emulated/0/Audio",
            "/sdcard/Music",
            "/sdcard/Download"
        )
        try {
            val storageDir = File("/storage")
            storageDir.listFiles()?.forEach { volume ->
                if (volume.isDirectory && volume.name != "emulated" && volume.name != "self") {
                    commonDirs.add(volume.absolutePath)
                    commonDirs.add("${volume.absolutePath}/Audio")
                    commonDirs.add("${volume.absolutePath}/Music")
                    commonDirs.add("${volume.absolutePath}/Download")
                }
            }
        } catch (e: Exception) {
            // ignore
        }

        for (dirPath in commonDirs) {
            if (!folderCounts.containsKey(dirPath)) {
                try {
                    val dir = File(dirPath)
                    if (dir.exists() && dir.isDirectory) {
                        val count = dir.listFiles { f ->
                            f.isFile && validExtensions.contains(f.extension.lowercase())
                        }?.size ?: 0
                        if (count > 0 || dirPath == "/storage/emulated/0/Music") {
                            folderCounts[dirPath] = count
                        }
                    }
                } catch (e: Exception) {
                    // ignore
                }
            }
        }

        val result = folderCounts.entries
            .map { entry ->
                val f = File(entry.key)
                val friendlyName = when {
                    entry.key.startsWith("/storage/emulated/0/") -> entry.key.removePrefix("/storage/emulated/0/")
                    entry.key.startsWith("/storage/") -> {
                        val rest = entry.key.removePrefix("/storage/")
                        val parts = rest.split("/", limit = 2)
                        if (parts.size > 1) "SD Card: ${parts[1]}" else "SD Card (${parts[0]})"
                    }
                    else -> f.name
                }
                DiscoveredFolder(entry.key, friendlyName, entry.value)
            }
            .sortedWith(compareByDescending<DiscoveredFolder> { it.trackCount }.thenBy { it.path })

        cachedDiscoveredFolders = result
        lastDiscoverTime = now
        return result
    }

    fun scanMusicFolder(folderPath: String): Int {
        playlist.clear()
        val validExtensions = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus")
        val cleanPath = folderPath.trimEnd('/')

        // 1. Try MediaStore first
        try {
            val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.DATA
            )
            val selection = "${MediaStore.Audio.Media.DATA} LIKE ?"
            val selectionArgs = arrayOf("$cleanPath/%")
            val sortOrder = "${MediaStore.Audio.Media.TITLE} ASC"

            appContext.contentResolver.query(uri, projection, selection, selectionArgs, sortOrder)?.use { cursor ->
                val idCol = cursor.getColumnIndex(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                val durCol = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val dataCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)

                while (cursor.moveToNext()) {
                    val filePath = if (dataCol >= 0) cursor.getString(dataCol) ?: "" else ""
                    val file = File(filePath)
                    if (validExtensions.contains(file.extension.lowercase())) {
                        val id = if (idCol >= 0) cursor.getLong(idCol) else 0L
                        val title = if (titleCol >= 0) cursor.getString(titleCol) ?: file.nameWithoutExtension else file.nameWithoutExtension
                        val artist = if (artistCol >= 0) cursor.getString(artistCol) ?: "Unknown Artist" else "Unknown Artist"
                        val dur = if (durCol >= 0) cursor.getLong(durCol) else 0L
                        val contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)

                        playlist.add(
                            MusicTrack(
                                id = id,
                                title = if (title.isBlank()) file.nameWithoutExtension else title,
                                artist = if (artist.isBlank() || artist == "<unknown>") "Unknown Artist" else artist,
                                durationMs = dur,
                                filePath = filePath,
                                uri = contentUri
                            )
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "MediaStore query error: ${e.message}")
        }

        // 2. Direct filesystem scan fallback
        if (playlist.isEmpty()) {
            val dir = File(folderPath)
            if (dir.exists() && dir.isDirectory) {
                dir.walkTopDown()
                    .maxDepth(3)
                    .filter { it.isFile && validExtensions.contains(it.extension.lowercase()) }
                    .forEach { file ->
                        val track = parseTrackMetadata(file)
                        playlist.add(track)
                    }
            }
        }

        // Sort by title
        playlist.sortBy { it.title.lowercase() }
        buildShuffleIndices()

        var restoredPos = 0L
        var shouldAutoResume = false
        if (playlist.isNotEmpty() && currentIndex < 0) {
            val savedPath = prefs.terminalMusicLastPath
            val pathIdx = if (savedPath.isNotBlank()) playlist.indexOfFirst { it.filePath == savedPath } else -1
            val savedIdx = if (pathIdx >= 0) pathIdx else prefs.terminalMusicLastIndex.coerceIn(0, playlist.size - 1)
            currentIndex = savedIdx
            restoredPos = prefs.terminalMusicLastPosMs.coerceAtLeast(0L)
            pendingRestoreSeekMs = restoredPos
            if (!hasAttemptedAutoRestore && prefs.terminalMusicWasPlaying && backend == MusicBackend.STANDALONE) {
                hasAttemptedAutoRestore = true
                shouldAutoResume = true
            }
        } else if (currentIndex >= playlist.size) {
            currentIndex = if (playlist.isNotEmpty()) 0 else -1
        }

        mainHandler.post {
            for (l in listeners) {
                l.onFolderScanned(playlist.size, folderPath)
                l.onTrackChanged(getCurrentTrack(), isPlaying)
                if (restoredPos > 0L && !shouldAutoResume) {
                    l.onProgressUpdate(restoredPos, getCurrentTrack()?.durationMs ?: 0L)
                }
            }
            if (shouldAutoResume && currentIndex >= 0) {
                playTrack(currentIndex, restoredPos)
            }
        }
        return playlist.size
    }

    private fun parseTrackMetadata(file: File): MusicTrack {
        var title = file.nameWithoutExtension
        var artist = "Unknown Artist"
        var duration = 0L

        try {
            val retriever = MediaMetadataRetriever()
            retriever.setDataSource(file.absolutePath)
            val metaTitle = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            val metaArtist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            val metaDuration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)

            if (!metaTitle.isNullOrBlank()) title = metaTitle.trim()
            if (!metaArtist.isNullOrBlank()) artist = metaArtist.trim()
            if (!metaDuration.isNullOrBlank()) duration = metaDuration.toLongOrNull() ?: 0L
            retriever.release()
        } catch (e: Exception) {
            if (title.contains(" - ")) {
                val parts = title.split(" - ", limit = 2)
                artist = parts[0].trim()
                title = parts[1].trim()
            }
        }

        return MusicTrack(
            id = file.hashCode().toLong(),
            title = title,
            artist = artist,
            durationMs = duration,
            filePath = file.absolutePath,
            uri = Uri.fromFile(file)
        )
    }

    private fun buildShuffleIndices() {
        shuffledIndices = playlist.indices.toMutableList()
        if (isShuffle) {
            shuffledIndices.shuffle()
        }
    }

    fun getPlaylist(): List<MusicTrack> = playlist.toList()

    fun getCurrentTrack(): MusicTrack? {
        if (backend == MusicBackend.MUSICOLET) {
            return musicoletTrack ?: MusicTrack(
                id = 0L,
                title = "Musicolet Ready",
                artist = "Musicolet Playback Engine",
                durationMs = musicoletDurationMs,
                filePath = "",
                uri = Uri.EMPTY
            )
        }
        if (currentIndex in playlist.indices) {
            return playlist[currentIndex]
        }
        return null
    }

    fun getCurrentIndex(): Int = currentIndex

    // ==========================================
    // Playback Controls (Unified)
    // ==========================================

    fun playTrack(index: Int, startPosMs: Long = 0L) {
        if (backend == MusicBackend.MUSICOLET) {
            // Musicolet uses its own queue, resume playback
            togglePlayPause()
            return
        }

        if (playlist.isEmpty()) return
        val targetIdx = index.coerceIn(0, playlist.size - 1)
        currentIndex = targetIdx
        pendingRestoreSeekMs = 0L
        val track = playlist[currentIndex]
        savePlaybackState(playing = true, posMs = startPosMs)

        try {
            mediaPlayer?.release()
            mediaPlayer = MediaPlayer().apply {
                setWakeMode(appContext, PowerManager.PARTIAL_WAKE_LOCK)
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build()
                )
                try {
                    setDataSource(appContext, track.uri)
                } catch (e: Exception) {
                    Log.w(TAG, "Content URI failed, trying direct file path: ${track.filePath}")
                    setDataSource(track.filePath)
                }
                setOnPreparedListener { mp ->
                    if (startPosMs > 0L) {
                        val dur = try { mp.duration.toLong() } catch (_: Exception) { 0L }
                        val seekTarget = if (dur > 0L) startPosMs.coerceIn(0L, dur).toInt() else startPosMs.toInt()
                        try { mp.seekTo(seekTarget) } catch (_: Exception) {}
                    }
                    mp.start()
                    _isPlaying = true
                    startForegroundService()
                    notifyTrackChanged()
                    notifyStateChanged()
                    mainHandler.removeCallbacks(updateRunnable)
                    mainHandler.post(updateRunnable)
                }
                setOnCompletionListener {
                    onTrackCompleted()
                }
                setOnErrorListener { _, what, extra ->
                    Log.e(TAG, "MediaPlayer error: what=$what extra=$extra")
                    _isPlaying = false
                    notifyStateChanged()
                    true
                }
                prepareAsync()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error playing track: ${e.message}", e)
            _isPlaying = false
            notifyStateChanged()
        }
    }

    fun togglePlayPause() {
        if (backend == MusicBackend.MUSICOLET) {
            val controller = musicoletController
            if (controller != null) {
                if (isMusicoletPlaying) {
                    controller.transportControls.pause()
                } else {
                    controller.transportControls.play()
                }
            } else {
                initMusicoletIntegration()
                sendMusicoletMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            }
            return
        }

        val player = mediaPlayer
        if (player == null) {
            if (playlist.isNotEmpty()) {
                val idx = if (currentIndex >= 0) currentIndex else 0
                playTrack(idx, pendingRestoreSeekMs)
            }
            return
        }

        if (player.isPlaying) {
            player.pause()
            _isPlaying = false
            savePlaybackState(playing = false)
            mainHandler.removeCallbacks(updateRunnable)
            notifyStateChanged()
            updateForegroundService()
        } else {
            player.start()
            _isPlaying = true
            savePlaybackState(playing = true)
            mainHandler.removeCallbacks(updateRunnable)
            mainHandler.post(updateRunnable)
            notifyStateChanged()
            updateForegroundService()
        }
    }

    fun playNext() {
        if (backend == MusicBackend.MUSICOLET) {
            musicoletController?.transportControls?.skipToNext() ?: sendMusicoletMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
            return
        }

        if (playlist.isEmpty()) return
        if (playlist.size == 1) {
            playTrack(0)
            return
        }

        if (isShuffle) {
            val currPosInShuffle = shuffledIndices.indexOf(currentIndex)
            val nextPosInShuffle = if (currPosInShuffle + 1 < shuffledIndices.size) currPosInShuffle + 1 else 0
            playTrack(shuffledIndices[nextPosInShuffle])
        } else {
            val nextIdx = if (currentIndex + 1 < playlist.size) currentIndex + 1 else 0
            playTrack(nextIdx)
        }
    }

    fun playPrev() {
        if (backend == MusicBackend.MUSICOLET) {
            musicoletController?.transportControls?.skipToPrevious() ?: sendMusicoletMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            return
        }

        if (playlist.isEmpty()) return
        val pos = try { mediaPlayer?.currentPosition ?: 0 } catch (e: Exception) { 0 }
        if (pos > 3000) {
            seekTo(0)
            return
        }

        if (isShuffle) {
            val currPosInShuffle = shuffledIndices.indexOf(currentIndex)
            val prevPosInShuffle = if (currPosInShuffle - 1 >= 0) currPosInShuffle - 1 else shuffledIndices.size - 1
            playTrack(shuffledIndices[prevPosInShuffle])
        } else {
            val prevIdx = if (currentIndex - 1 >= 0) currentIndex - 1 else playlist.size - 1
            playTrack(prevIdx)
        }
    }

    fun stop() {
        if (backend == MusicBackend.MUSICOLET) {
            musicoletController?.transportControls?.stop() ?: sendMusicoletMediaKey(KeyEvent.KEYCODE_MEDIA_STOP)
            isMusicoletPlaying = false
            mainHandler.removeCallbacks(updateRunnable)
            notifyStateChanged()
            return
        }

        try {
            mediaPlayer?.stop()
            mediaPlayer?.release()
            mediaPlayer = null
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping media player: ${e.message}")
        }
        _isPlaying = false
        pendingRestoreSeekMs = 0L
        savePlaybackState(playing = false, posMs = 0L)
        mainHandler.removeCallbacks(updateRunnable)
        notifyStateChanged()
        stopForegroundService()
    }

    fun seekTo(positionMs: Long) {
        if (backend == MusicBackend.MUSICOLET) {
            musicoletPositionMs = positionMs
            musicoletLastPositionUpdate = System.currentTimeMillis()
            musicoletController?.transportControls?.seekTo(positionMs)
            return
        }

        try {
            mediaPlayer?.seekTo(positionMs.toInt())
            savePlaybackState(posMs = positionMs)
        } catch (e: Exception) {
            Log.e(TAG, "Error seeking: ${e.message}")
        }
    }

    fun cycleLoopMode(): Int {
        val next = (loopMode + 1) % 3
        loopMode = next
        return loopMode
    }

    private fun onTrackCompleted() {
        when (loopMode) {
            2 -> {
                seekTo(0)
                mediaPlayer?.start()
                _isPlaying = true
                notifyStateChanged()
            }
            1 -> {
                playNext()
            }
            0 -> {
                val isLastTrack = if (isShuffle) {
                    shuffledIndices.indexOf(currentIndex) == shuffledIndices.size - 1
                } else {
                    currentIndex == playlist.size - 1
                }
                if (!isLastTrack) {
                    playNext()
                } else {
                    stop()
                }
            }
        }
    }

    private fun notifyTrackChanged() {
        val track = getCurrentTrack()
        for (l in listeners) {
            l.onTrackChanged(track, isPlaying)
        }
    }

    private fun notifyStateChanged() {
        for (l in listeners) {
            l.onPlaybackStateChanged(isPlaying)
        }
    }

    private fun startForegroundService() {
        if (backend == MusicBackend.MUSICOLET) return // Musicolet handles its own foreground service
        try {
            val intent = Intent(appContext, TerminalMusicService::class.java).apply {
                action = TerminalMusicService.ACTION_PLAY
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                appContext.startForegroundService(intent)
            } else {
                appContext.startService(intent)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start TerminalMusicService: ${e.message}")
        }
    }

    private fun updateForegroundService() {
        if (backend == MusicBackend.MUSICOLET) return
        try {
            val intent = Intent(appContext, TerminalMusicService::class.java).apply {
                action = TerminalMusicService.ACTION_UPDATE
            }
            appContext.startService(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to update TerminalMusicService: ${e.message}")
        }
    }

    private fun stopForegroundService() {
        if (backend == MusicBackend.MUSICOLET) return
        try {
            val intent = Intent(appContext, TerminalMusicService::class.java).apply {
                action = TerminalMusicService.ACTION_STOP
            }
            appContext.startService(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to stop TerminalMusicService: ${e.message}")
        }
    }
}
