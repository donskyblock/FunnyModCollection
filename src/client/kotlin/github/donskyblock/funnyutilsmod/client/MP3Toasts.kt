package github.donskyblock.funnyutilsmod.client

import net.minecraft.client.MinecraftClient
import net.minecraft.client.toast.SystemToast
import net.minecraft.text.Text

/**
 * Small helper for showing MP3-related system toasts.
 * Thread-safe and client-safe.
 */
object MP3Toasts {

    fun show(title: String, message: String) {
        val client = MinecraftClient.getInstance() ?: return
        if (client.toastManager == null) return

        // Always execute on the client thread
        if (client.isOnThread) {
            addToast(client, title, message)
        } else {
            client.execute {
                addToast(client, title, message)
            }
        }
    }

    private fun addToast(client: MinecraftClient, title: String, message: String) {
        client.toastManager.add(
            SystemToast(
                SystemToast.Type.PERIODIC_NOTIFICATION,
                Text.literal(title),
                Text.literal(message)
            )
        )
    }
}
