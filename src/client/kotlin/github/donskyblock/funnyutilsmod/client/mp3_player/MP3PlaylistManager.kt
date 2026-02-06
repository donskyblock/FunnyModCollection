// File 1: MP3PlaylistManager.kt
package github.donskyblock.funnyutilsmod.client.mp3_player

import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.MinecraftClient
import java.io.File
import java.nio.charset.StandardCharsets
import kotlin.random.Random

object PlaylistManagerHolder {
    // ✅ single shared instance for the whole mod
    val instance: MP3PlaylistManager by lazy { MP3PlaylistManager() }
}

class MP3PlaylistManager {

    private val configDir: File =
        FabricLoader.getInstance().configDir.toFile().resolve("funnyutilsmod")

    private val playlistsRoot: File = configDir.resolve("playlists")
    private val stateFile: File = configDir.resolve("playlist_state.json")

    private var currentPlaylistName: String? = null
    private var tracks: MutableList<File> = mutableListOf()
    private var currentIndex: Int = 0

    private var shuffleEnabled = false
    private var shuffleOrder: MutableList<Int> = mutableListOf()
    private var shufflePos = 0

    private var volume = 1.0f

    @Volatile private var advancing = false
    @Volatile private var playToken: Long = 0L
    @Volatile private var lastManualSkipMs: Long = 0L

    // ✅ NEW: bumps whenever a playlist is (re)loaded. Prevents stale callbacks from advancing “wrong” playlist.
    @Volatile private var playlistSessionToken: Long = 0L

    init {
        configDir.mkdirs()
        playlistsRoot.mkdirs()
        loadState()
        Mp3Player.setVolume(volume)
    }

    // ----------------------------------------------------
    // Background preload at launch
    // ----------------------------------------------------

    /**
     * Call this once on client init. It will queue ALL tracks from ALL playlists
     * to be decoded gradually in the background.
     */
    fun preloadAllPlaylistsAsync() {
        val all = mutableListOf<File>()
        val playlistDirs = playlistsRoot.listFiles()?.filter { it.isDirectory } ?: emptyList()

        for (dir in playlistDirs) {
            val loaded = loadTracksFromFolder(dir)
            all.addAll(loaded)
        }

        // background worker will handle it slowly (no launch freeze)
        Mp3Player.preloadAll(all)
    }

    // ----------------------------------------------------
    // Playback passthroughs
    // ----------------------------------------------------

    fun isPlaying() = Mp3Player.isPlaying()
    fun isPaused() = Mp3Player.isPaused()

    fun setVolume(v: Float) {
        volume = v.coerceIn(0f, 1f)
        Mp3Player.setVolume(volume)
        saveState()
    }

    fun getVolume() = volume

    fun positionSeconds(): Double = Mp3Player.getPositionSeconds()

    // ----------------------------------------------------
    // Playlist discovery
    // ----------------------------------------------------

    fun listPlaylists(): List<String> =
        playlistsRoot.listFiles()
            ?.filter { it.isDirectory }
            ?.map { it.name }
            ?.sortedBy { it.lowercase() }
            ?: emptyList()

    fun playlistExists(name: String) =
        playlistsRoot.resolve(name).isDirectory

    fun getCurrentPlaylistName(): String? = currentPlaylistName

    // ----------------------------------------------------
    // Playlist loading
    // ----------------------------------------------------

    fun loadPlaylist(name: String): Boolean {
        val folder = playlistsRoot.resolve(name)
        if (!folder.isDirectory) return false

        val loaded = loadTracksFromFolder(folder)
        if (loaded.isEmpty()) return false

        // ✅ IMPORTANT: new “session” so old finish-callbacks can’t advance into other playlists
        playlistSessionToken++

        currentPlaylistName = name
        tracks = loaded.toMutableList()
        currentIndex = 0

        rebuildShuffleOrder(keepCurrent = false)
        saveState()

        // Queue playlist for background preload (no lag)
        Mp3Player.preloadAll(tracks)

        return true
    }

    fun refreshCurrentPlaylist(): Boolean {
        val name = currentPlaylistName ?: return false
        return loadPlaylist(name) // already bumps session token
    }

    // ----------------------------------------------------
    // Playback controls
    // ----------------------------------------------------

    fun play() {
        if (tracks.isEmpty()) return
        val file = currentTrackFile() ?: return

        val myPlayToken = ++playToken
        val myPlaylistSession = playlistSessionToken

        Mp3Player.setVolume(volume)
        preloadNeighbors()

        Mp3Player.play(file) {
            MinecraftClient.getInstance().execute {
                // ✅ Ignore callbacks from old plays or old playlists
                if (myPlayToken != playToken) return@execute
                if (myPlaylistSession != playlistSessionToken) return@execute

                // Avoid immediate auto-next after manual skip/stop
                if (System.currentTimeMillis() - lastManualSkipMs < 500) return@execute

                next(auto = true)
            }
        }

        saveState()
    }

    fun pause() = Mp3Player.pause()
    fun resume() = Mp3Player.resume()

    fun stop() {
        playToken++
        Mp3Player.stop()
    }

    fun next(auto: Boolean = false) {
        if (tracks.isEmpty()) return
        if (!MinecraftClient.getInstance().isOnThread) {
            MinecraftClient.getInstance().execute { next(auto) }
            return
        }
        if (advancing) return
        advancing = true

        try {
            if (!auto) lastManualSkipMs = System.currentTimeMillis()

            currentIndex =
                if (shuffleEnabled && shuffleOrder.isNotEmpty()) {
                    shufflePos = (shufflePos + 1) % shuffleOrder.size
                    shuffleOrder[shufflePos]
                } else {
                    (currentIndex + 1) % tracks.size
                }

            playToken++
            Mp3Player.stop()
            play()
            saveState()
        } finally {
            advancing = false
        }
    }

    fun previous() {
        if (tracks.isEmpty()) return
        if (!MinecraftClient.getInstance().isOnThread) {
            MinecraftClient.getInstance().execute { previous() }
            return
        }
        if (advancing) return
        advancing = true

        try {
            lastManualSkipMs = System.currentTimeMillis()

            currentIndex =
                if (shuffleEnabled && shuffleOrder.isNotEmpty()) {
                    shufflePos = if (shufflePos > 0) shufflePos - 1 else shuffleOrder.lastIndex
                    shuffleOrder[shufflePos]
                } else {
                    if (currentIndex > 0) currentIndex - 1 else tracks.lastIndex
                }

            playToken++
            Mp3Player.stop()
            play()
            saveState()
        } finally {
            advancing = false
        }
    }

    fun skipTo(index: Int) {
        if (tracks.isEmpty()) return
        if (!MinecraftClient.getInstance().isOnThread) {
            MinecraftClient.getInstance().execute { skipTo(index) }
            return
        }

        lastManualSkipMs = System.currentTimeMillis()
        currentIndex = index.coerceIn(0, tracks.lastIndex)

        // Keep shufflePos consistent (safer than coerceAtLeast)
        if (shuffleEnabled && shuffleOrder.isNotEmpty()) {
            val pos = shuffleOrder.indexOf(currentIndex)
            shufflePos = if (pos >= 0) pos else 0
        }

        playToken++
        Mp3Player.stop()
        play()
        saveState()
    }

    // ----------------------------------------------------
    // Shuffle
    // ----------------------------------------------------

    fun setShuffle(enabled: Boolean) {
        shuffleEnabled = enabled
        rebuildShuffleOrder(keepCurrent = true)
        saveState()
    }

    fun toggleShuffle(): Boolean {
        setShuffle(!shuffleEnabled)
        return shuffleEnabled
    }

    fun isShuffleEnabled() = shuffleEnabled

    // ----------------------------------------------------
    // Helpers
    // ----------------------------------------------------

    fun currentTrackName(): String? = currentTrackFile()?.name
    fun currentTrackIndex() = currentIndex
    fun trackCount() = tracks.size
    fun listTracks() = tracks.map { it.name }

    private fun currentTrackFile(): File? = tracks.getOrNull(currentIndex)

    private fun preloadNeighbors() {
        if (tracks.isEmpty()) return

        val nextIdx = if (currentIndex + 1 <= tracks.lastIndex) currentIndex + 1 else 0
        val prevIdx = if (currentIndex - 1 >= 0) currentIndex - 1 else tracks.lastIndex

        Mp3Player.preload(tracks[nextIdx])
        Mp3Player.preload(tracks[prevIdx])
    }

    private fun loadTracksFromFolder(folder: File): List<File> {
        val idx = folder.resolve("playlist.json")
        val fromJson = if (idx.exists()) readPlaylistIndex(folder, idx) else null
        if (!fromJson.isNullOrEmpty()) return fromJson

        return folder.listFiles()
            ?.filter { it.isFile && it.extension.equals("mp3", true) }
            ?.sortedBy { it.name.lowercase() }
            ?: emptyList()
    }

    private fun readPlaylistIndex(folder: File, jsonFile: File): List<File>? {
        val text = jsonFile.readText(StandardCharsets.UTF_8)
        val block =
            Regex("\"tracks\"\\s*:\\s*\\[(.*?)]", RegexOption.DOT_MATCHES_ALL)
                .find(text)?.groupValues?.getOrNull(1) ?: return null

        val names = Regex("\"(.*?)\"")
            .findAll(block)
            .map { it.groupValues[1].replace("\\\\", "\\").replace("\\\"", "\"") }
            .toList()

        val files = names.map { folder.resolve(it) }.filter { it.isFile }
        return if (files.isEmpty()) null else files
    }

    private fun rebuildShuffleOrder(keepCurrent: Boolean) {
        if (!shuffleEnabled || tracks.isEmpty()) {
            shuffleOrder.clear()
            shufflePos = 0
            return
        }

        shuffleOrder = tracks.indices.shuffled(Random(System.nanoTime())).toMutableList()
        if (keepCurrent) {
            val pos = shuffleOrder.indexOf(currentIndex)
            shufflePos = if (pos >= 0) pos else 0
        } else {
            shufflePos = 0
            currentIndex = shuffleOrder.first()
        }
    }

    // ----------------------------------------------------
    // Persistence
    // ----------------------------------------------------

    private fun loadState() {
        if (!stateFile.exists()) return
        val text = stateFile.readText(StandardCharsets.UTF_8)

        fun str(k: String) =
            Regex("\"$k\"\\s*:\\s*\"(.*?)\"").find(text)?.groupValues?.get(1)
        fun bool(k: String) =
            Regex("\"$k\"\\s*:\\s*(true|false)").find(text)?.groupValues?.get(1)?.toBoolean()
        fun int(k: String) =
            Regex("\"$k\"\\s*:\\s*(\\d+)").find(text)?.groupValues?.get(1)?.toInt()
        fun flt(k: String) =
            Regex("\"$k\"\\s*:\\s*([0-9.]+)").find(text)?.groupValues?.get(1)?.toFloat()

        currentPlaylistName = str("playlist")
        shuffleEnabled = bool("shuffle") ?: false
        currentIndex = int("index") ?: 0
        volume = (flt("volume") ?: 1.0f).coerceIn(0f, 1f)

        currentPlaylistName?.takeIf { playlistExists(it) }?.let {
            val loaded = loadTracksFromFolder(playlistsRoot.resolve(it))
            if (loaded.isNotEmpty()) {
                // ✅ treat state load as its own session
                playlistSessionToken++

                tracks = loaded.toMutableList()
                currentIndex = currentIndex.coerceIn(0, tracks.lastIndex)
                if (shuffleEnabled) rebuildShuffleOrder(true)

                // Queue current playlist too
                Mp3Player.preloadAll(tracks)
            }
        }
    }

    private fun saveState() {
        val json = """
            {
              "playlist": ${currentPlaylistName?.let { "\"${escape(it)}\"" } ?: "null"},
              "index": $currentIndex,
              "shuffle": $shuffleEnabled,
              "volume": $volume
            }
        """.trimIndent()

        stateFile.writeText(json, StandardCharsets.UTF_8)
    }

    private fun escape(s: String) =
        s.replace("\\", "\\\\").replace("\"", "\\\"")
}
