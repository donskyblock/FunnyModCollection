package github.donskyblock.funnyutilsmod.client.mp3_player

import net.fabricmc.loader.api.FabricLoader
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import kotlin.concurrent.thread

/**
 * Lets the user select a folder path (where files will be saved),
 * then stores it into a JSON config file.
 */
class FilePathSelector {

    companion object {
        private val configDir: File =
            FabricLoader.getInstance().configDir.toFile().resolve("funnyutilsmod")

        private val configFile: File = configDir.resolve("mp3_player.json")
    }

    data class Mp3PlayerConfig(
        val savePath: String? = null
    )

    /**
     * Opens a native folder picker window (runs off-thread).
     * When a folder is selected, it will be saved into JSON.
     */
    fun promptForSaveFolder(onSelected: (File) -> Unit = {}) {
        thread(name = "FilePathSelector") {
            try {
                if (!configDir.exists()) configDir.mkdirs()

                val chosen = openFolderPicker() ?: return@thread
                savePath(chosen)

                onSelected(chosen)
            } catch (t: Throwable) {
                t.printStackTrace()
            }
        }
    }

    /**
     * Loads the saved folder path from JSON (if present).
     */
    fun loadSavedPath(): File? {
        val cfg = readConfig() ?: return null
        val path = cfg.savePath ?: return null
        val f = File(path)
        return if (f.exists() && f.isDirectory) f else null
    }

    // ---------- Internals ----------

    private fun openFolderPicker(): File? {
        // Native dialog (works on Windows/macOS/Linux if AWT is available)
        val dialog = FileDialog(null as Frame?, "Select folder to save files", FileDialog.LOAD)

        // Hint: user picks a folder, we accept whatever directory they end in.
        // (AWT doesn't have a perfect cross-platform "directory-only" dialog.)
        dialog.isVisible = true

        val dir = dialog.directory ?: return null
        return File(dir)
    }

    private fun savePath(folder: File) {
        val config = Mp3PlayerConfig(savePath = folder.absolutePath)
        writeConfig(config)
    }

    private fun readConfig(): Mp3PlayerConfig? {
        if (!configFile.exists()) return null
        val text = configFile.readText(Charsets.UTF_8).trim()
        if (text.isEmpty()) return null

        // Tiny JSON reader (no extra libs)
        val savePath = Regex("\"savePath\"\\s*:\\s*\"(.*?)\"")
            .find(text)
            ?.groupValues
            ?.getOrNull(1)
            ?.replace("\\\\", "\\")

        return Mp3PlayerConfig(savePath = savePath)
    }

    private fun writeConfig(config: Mp3PlayerConfig) {
        if (!configDir.exists()) configDir.mkdirs()

        // Minimal JSON writer (no gson needed)
        val safePath = config.savePath
            ?.replace("\\", "\\\\")
            ?.replace("\"", "\\\"")

        val json = buildString {
            append("{\n")
            append("  \"savePath\": ")
            if (safePath == null) append("null") else append("\"").append(safePath).append("\"")
            append("\n}\n")
        }

        configFile.writeText(json, Charsets.UTF_8)
    }
}
