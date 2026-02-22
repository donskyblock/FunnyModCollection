package github.donskyblock.funnyutilsmod.client

import github.donskyblock.funnyutilsmod.client.commands.command_handler
import github.donskyblock.funnyutilsmod.client.mp3_player.PlaylistManagerHolder
import github.donskyblock.funnyutilsmod.client.overlays.Currently_Playing
import net.fabricmc.api.ClientModInitializer

class FunnyutilsmodClient : ClientModInitializer {

    override fun onInitializeClient() {
        try {
            command_handler.register()
            MP3Keybinds.register()
            Currently_Playing.register()
            PuzzleFailFlash.register()

            PlaylistManagerHolder.instance.preloadAllPlaylistsAsync()

        } catch (t: Throwable) {
            t.printStackTrace()
            // Optional: show a toast so you notice in-game too
            MP3Toasts.show("FunnyUtils", "Client init error: ${t.javaClass.simpleName}")
        }
    }
}
