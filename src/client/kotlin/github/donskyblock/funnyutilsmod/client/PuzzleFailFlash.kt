package github.donskyblock.funnyutilsmod.client

import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback
import net.minecraft.client.MinecraftClient
import net.minecraft.client.gui.DrawContext
import net.minecraft.text.Text

object PuzzleFailFlash {

    private const val TRIGGER_PREFIX = "PUZZLE FAIL!"
    private const val DEFAULT_FLASH_SECONDS = 1.5
    private const val NANOS_PER_SECOND = 1_000_000_000L

    @Volatile
    private var flashUntilNanos: Long = 0L
    private var originalGamma: Double? = null

    fun register() {
        ClientReceiveMessageEvents.CHAT.register { message, _, _, _, _ ->
            handleIncomingMessage(message)
        }
        ClientReceiveMessageEvents.GAME.register { message, _ ->
            handleIncomingMessage(message)
        }
        HudRenderCallback.EVENT.register(HudRenderCallback { ctx, _ ->
            renderFlash(ctx)
        })
    }

    private fun handleIncomingMessage(message: Text) {
        if (!message.string.startsWith(TRIGGER_PREFIX)) return
        triggerFlash()
    }

    private fun triggerFlash() {
        val client = MinecraftClient.getInstance() ?: return
        val extendFlash = {
            ensureGammaBoosted(client)
            val durationNanos = (DEFAULT_FLASH_SECONDS * NANOS_PER_SECOND).toLong()
            val end = System.nanoTime() + durationNanos
            if (end > flashUntilNanos) {
                flashUntilNanos = end
            }
        }

        if (client.isOnThread) {
            extendFlash()
        } else {
            client.execute { extendFlash() }
        }
    }

    private fun renderFlash(ctx: DrawContext) {
        val client = MinecraftClient.getInstance() ?: return
        if (System.nanoTime() >= flashUntilNanos) {
            restoreGamma(client)
            return
        }
        ensureGammaBoosted(client)
        val width = client.window.scaledWidth
        val height = client.window.scaledHeight
        ctx.fill(0, 0, width, height, 0xFFFFFFFF.toInt())
    }

    private fun ensureGammaBoosted(client: MinecraftClient) {
        if (originalGamma != null) return
        val gammaOption = getGammaOption(client) ?: return
        val current = readGamma(gammaOption) ?: return
        if (writeGamma(gammaOption, 1.0)) {
            originalGamma = current
        }
    }

    private fun restoreGamma(client: MinecraftClient) {
        val original = originalGamma ?: return
        val gammaOption = getGammaOption(client) ?: return
        if (writeGamma(gammaOption, original)) {
            originalGamma = null
        }
    }

    private fun getGammaOption(client: MinecraftClient): Any? {
        return try {
            val options = client.options
            val getter = options.javaClass.methods.firstOrNull {
                it.name == "getGamma" && it.parameterCount == 0
            } ?: return null
            getter.invoke(options)
        } catch (_: Throwable) {
            null
        }
    }

    private fun readGamma(gammaOption: Any): Double? {
        return try {
            val getter = gammaOption.javaClass.methods.firstOrNull {
                it.name == "getValue" && it.parameterCount == 0
            } ?: return null
            val value = getter.invoke(gammaOption) as? Number ?: return null
            value.toDouble()
        } catch (_: Throwable) {
            null
        }
    }

    private fun writeGamma(gammaOption: Any, value: Double): Boolean {
        return try {
            val setter = gammaOption.javaClass.methods.firstOrNull {
                it.name == "setValue" && it.parameterCount == 1
            } ?: return false
            setter.invoke(gammaOption, value)
            true
        } catch (_: Throwable) {
            false
        }
    }
}
