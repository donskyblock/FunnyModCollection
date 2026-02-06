package github.donskyblock.funnyutilsmod.client.mp3_player

import net.fabricmc.loader.api.FabricLoader
import java.io.*
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread

class PlaylistZipDownloader(
    /**
     * API endpoint builder that returns a ZIP file for a playlist input.
     * Example:
     *   https://ytapi.example.com/playlists/youtubeZip?input=<encoded>
     */
    private val youtubeZipApiUrl: (input: String) -> String,
    /**
     * Optional request headers (auth, tokens, etc.)
     */
    private val youtubeHeaders: () -> Map<String, String> = { emptyMap() }
) {

    enum class Mode { YOUTUBE, CDN }

    private val configDir: File =
        FabricLoader.getInstance().configDir.toFile().resolve("funnyutilsmod")

    private val playlistsRoot: File = configDir.resolve("playlists")

    init {
        configDir.mkdirs()
        playlistsRoot.mkdirs()
    }

    // ----------------------------------------------------
    // Public API
    // ----------------------------------------------------

    fun downloadAndInstall(
        mode: Mode,
        inputUrlOrId: String,
        saveDir: File? = null,
        onSuccess: (playlistFolder: File) -> Unit = {},
        onError: (Throwable) -> Unit = {}
    ) {
        thread(name = "PlaylistZipDownloader") {
            try {
                val root = saveDir ?: playlistsRoot
                root.mkdirs()

                val (downloadUrl, headers) = when (mode) {
                    Mode.YOUTUBE -> youtubeZipApiUrl(inputUrlOrId) to youtubeHeaders()
                    Mode.CDN -> inputUrlOrId to emptyMap()
                }

                val tempZip = File.createTempFile("playlist_", ".zip")
                val unzipTmp = Files.createTempDirectory("playlist_unzip_").toFile()

                try {
                    httpDownloadToFile(downloadUrl, headers, tempZip)
                    unzip(tempZip, unzipTmp)

                    val playlistName =
                        detectPlaylistName(unzipTmp)
                            ?: sanitizeName(inputUrlOrId.take(64))

                    val playlistFolder = root.resolve(playlistName).apply { mkdirs() }

                    val mp3s = collectFilesRecursive(unzipTmp)
                        .filter { it.isFile && it.extension.equals("mp3", ignoreCase = true) }
                        .sortedBy { it.name.lowercase() }

                    if (mp3s.isEmpty()) {
                        throw IOException(
                            "Downloaded zip contains no MP3 files. " +
                                    "Ensure your backend converts to mp3 (yt-dlp -x --audio-format mp3)."
                        )
                    }

                    // Remove existing mp3s to avoid duplicates
                    playlistFolder.listFiles()
                        ?.filter { it.isFile && it.extension.equals("mp3", ignoreCase = true) }
                        ?.forEach { it.delete() }

                    val finalTracks = mutableListOf<File>()
                    for (src in mp3s) {
                        val dst = playlistFolder.resolve(uniqueName(playlistFolder, src.name))
                        copyFile(src, dst)
                        finalTracks.add(dst)
                    }

                    writePlaylistIndex(playlistFolder, playlistName, finalTracks)

                    onSuccess(playlistFolder)
                } finally {
                    tempZip.delete()
                    unzipTmp.deleteRecursively()
                }
            } catch (t: Throwable) {
                onError(t)
            }
        }
    }

    // ----------------------------------------------------
    // Networking (stream to disk)
    // ----------------------------------------------------

    private fun httpDownloadToFile(url: String, headers: Map<String, String>, outFile: File) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 15_000
            readTimeout = 15 * 60_000
            setRequestProperty("User-Agent", "Mozilla/5.0")
            setRequestProperty("Accept", "*/*")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }

        val code = conn.responseCode
        if (code !in 200..299) {
            val err = conn.errorStream?.readBytes()?.toString(StandardCharsets.UTF_8)
            throw IOException("HTTP $code while downloading zip: ${err ?: "no body"}")
        }

        conn.inputStream.use { input ->
            FileOutputStream(outFile).use { output ->
                input.copyTo(output, bufferSize = 256 * 1024)
            }
        }
    }

    // ----------------------------------------------------
    // ZIP handling
    // ----------------------------------------------------

    private fun unzip(zipFile: File, destDir: File) {
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            var entry: ZipEntry?
            while (zis.nextEntry.also { entry = it } != null) {
                val outFile = File(destDir, entry!!.name)

                // ZipSlip protection
                val destPath = destDir.canonicalPath
                val outPath = outFile.canonicalPath
                if (!outPath.startsWith(destPath + File.separator)) {
                    throw SecurityException("Blocked zip entry outside target dir: ${entry!!.name}")
                }

                if (entry!!.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { zis.copyTo(it) }
                }

                zis.closeEntry()
            }
        }
    }

    private fun detectPlaylistName(unzipRoot: File): String? {
        val kids = unzipRoot.listFiles()?.filter { it.name != "__MACOSX" } ?: return null
        return if (kids.size == 1 && kids[0].isDirectory) {
            sanitizeName(kids[0].name)
        } else null
    }

    // ----------------------------------------------------
    // playlist.json
    // ----------------------------------------------------

    private fun writePlaylistIndex(folder: File, playlistName: String, tracks: List<File>) {
        val json = buildString {
            append("{\n")
            append("  \"name\": \"").append(escapeJson(playlistName)).append("\",\n")
            append("  \"tracks\": [\n")
            tracks.sortedBy { it.name.lowercase() }.forEachIndexed { i, f ->
                append("    \"").append(escapeJson(f.name)).append("\"")
                if (i != tracks.lastIndex) append(",")
                append("\n")
            }
            append("  ]\n")
            append("}\n")
        }
        folder.resolve("playlist.json").writeText(json, Charsets.UTF_8)
    }

    // ----------------------------------------------------
    // Helpers
    // ----------------------------------------------------

    private fun collectFilesRecursive(root: File): List<File> {
        val out = ArrayList<File>()
        val stack = ArrayDeque<File>()
        stack.add(root)

        while (stack.isNotEmpty()) {
            val f = stack.removeLast()
            val children = f.listFiles() ?: continue
            for (c in children) {
                if (c.isDirectory) stack.add(c) else out.add(c)
            }
        }
        return out
    }

    private fun copyFile(src: File, dst: File) {
        FileInputStream(src).use { input ->
            FileOutputStream(dst).use { output ->
                input.copyTo(output)
            }
        }
    }

    private fun uniqueName(dir: File, original: String): String {
        var name = original
        var i = 1
        val base = original.substringBeforeLast('.', original)
        val ext = original.substringAfterLast('.', "")
        while (dir.resolve(name).exists()) {
            name = if (ext.isBlank()) "$base ($i)" else "$base ($i).$ext"
            i++
        }
        return name
    }

    private fun sanitizeName(name: String): String {
        val cleaned = name.replace(Regex("[^\\w\\-\\s.()]"), "_").trim()
        return cleaned.ifBlank { "playlist" }
    }

    private fun escapeJson(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"")
}
