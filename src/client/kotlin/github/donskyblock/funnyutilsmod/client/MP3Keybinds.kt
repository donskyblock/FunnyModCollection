// File 3: MP3Keybinds.kt
package github.donskyblock.funnyutilsmod.client

import github.donskyblock.funnyutilsmod.client.mp3_player.PlaylistManagerHolder
import github.donskyblock.funnyutilsmod.client.overlays.Currently_Playing
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper
import net.minecraft.client.option.KeyBinding
import net.minecraft.client.util.InputUtil
import net.minecraft.util.Identifier
import org.lwjgl.glfw.GLFW
import kotlin.math.roundToInt

object MP3Keybinds {

    // ✅ USE THE SHARED INSTANCE (do NOT create a new MP3PlaylistManager())
    private val manager = PlaylistManagerHolder.instance

    private const val SEEK_STEP_SECONDS = 5.0
    private const val VOLUME_STEP = 0.05f

    private val CATEGORY: KeyBinding.Category =
        KeyBinding.Category(Identifier.of("funnyutilsmod", "mp3"))

    private val playPauseKey = register("mp3.play_pause", GLFW.GLFW_KEY_P)
    private val stopKey = register("mp3.stop", GLFW.GLFW_KEY_O)

    private val nextKey = register("mp3.next", GLFW.GLFW_KEY_RIGHT_BRACKET)
    private val prevKey = register("mp3.prev", GLFW.GLFW_KEY_LEFT_BRACKET)

    private val shuffleKey = register("mp3.shuffle", GLFW.GLFW_KEY_R)

    private val volUpKey = register("mp3.vol_up", GLFW.GLFW_KEY_UP)
    private val volDownKey = register("mp3.vol_down", GLFW.GLFW_KEY_DOWN)

    private val hudToggleKey = register("mp3.hud_toggle", GLFW.GLFW_KEY_H)

    fun register() {
        ClientTickEvents.END_CLIENT_TICK.register { handle() }
    }

    private fun handle() {
        if (playPauseKey.wasPressed()) {
            if (manager.isPlaying()) {
                manager.pause()
                MP3Toasts.show("MP3", "Paused")
            } else {
                manager.resume()
                MP3Toasts.show("MP3", "Playing")
            }
        }

        if (stopKey.wasPressed()) {
            manager.stop()
            MP3Toasts.show("MP3", "Stopped")
        }

        if (nextKey.wasPressed()) {
            manager.next()
            MP3Toasts.show("MP3", "Next: ${manager.currentTrackName() ?: "(unknown)"}")
        }

        if (prevKey.wasPressed()) {
            manager.previous()
            MP3Toasts.show("MP3", "Prev: ${manager.currentTrackName() ?: "(unknown)"}")
        }

        if (shuffleKey.wasPressed()) {
            val now = manager.toggleShuffle()
            MP3Toasts.show("MP3", "Shuffle: ${if (now) "ON" else "OFF"}")
        }

        if (volUpKey.wasPressed()) {
            val v = (manager.getVolume() + VOLUME_STEP).coerceIn(0f, 1f)
            manager.setVolume(v)
            MP3Toasts.show("MP3", "Volume: ${(v * 100f).roundToInt()}%")
        }

        if (volDownKey.wasPressed()) {
            val v = (manager.getVolume() - VOLUME_STEP).coerceIn(0f, 1f)
            manager.setVolume(v)
            MP3Toasts.show("MP3", "Volume: ${(v * 100f).roundToInt()}%")
        }

        if (hudToggleKey.wasPressed()) {
            Currently_Playing.enabled = !Currently_Playing.enabled
            MP3Toasts.show("MP3", "HUD: ${if (Currently_Playing.enabled) "ON" else "OFF"}")
        }
    }

    private fun register(id: String, defaultKey: Int): KeyBinding {
        val translationKey = "key.funnyutilsmod.$id"

        return KeyBindingHelper.registerKeyBinding(
            KeyBinding(
                translationKey,
                InputUtil.Type.KEYSYM,
                defaultKey,
                CATEGORY
            )
        )
    }
}
