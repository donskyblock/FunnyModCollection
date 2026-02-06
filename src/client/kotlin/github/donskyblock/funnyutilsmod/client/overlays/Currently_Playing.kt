package github.donskyblock.funnyutilsmod.client.overlays

import github.donskyblock.funnyutilsmod.client.mp3_player.Mp3Player
import github.donskyblock.funnyutilsmod.client.mp3_player.PlaylistManagerHolder
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback
import net.minecraft.client.MinecraftClient
import net.minecraft.client.gui.DrawContext
import kotlin.math.roundToInt

object Currently_Playing {

    private val manager = PlaylistManagerHolder.instance
    var enabled: Boolean = true

    fun register() {
        HudRenderCallback.EVENT.register(HudRenderCallback { ctx, _ ->
            if (!enabled) return@HudRenderCallback
            render(ctx)
        })
    }

    private fun render(ctx: DrawContext) {
        val client = MinecraftClient.getInstance()
        val textRenderer = client.textRenderer

        val playlist = manager.getCurrentPlaylistName() ?: "(none)"
        val track = manager.currentTrackName() ?: "(none)"
        val idx = manager.currentTrackIndex() + 1
        val total = manager.trackCount()

        val pos = Mp3Player.getPositionSeconds().coerceAtLeast(0.0)
        val dur = Mp3Player.getDurationSeconds().coerceAtLeast(0.0)

        val volPct = (manager.getVolume() * 100f).roundToInt()
        val shuffle = if (manager.isShuffleEnabled()) "ON" else "OFF"
        val state = when {
            manager.isPlaying() -> "PLAYING"
            manager.isPaused() -> "PAUSED"
            else -> "STOPPED"
        }

        val x = 8
        var y = 8

        fun line(text: String) {
            ctx.drawTextWithShadow(textRenderer, text, x, y, 0xFFFFFF)
            y += 10
        }

        line("MP3 $state")
        line("Playlist: $playlist")
        if (total > 0) line("Track: $track ($idx/$total)") else line("Track: $track")

        val timeStr = if (dur > 0.0) "${fmt(pos)} / ${fmt(dur)}" else fmt(pos)
        val pct = if (dur > 0.0) ((pos / dur) * 100.0).coerceIn(0.0, 999.0).roundToInt() else -1
        line("Time: $timeStr" + if (pct >= 0) " ($pct%)" else "")
        line("Vol: $volPct%  Shuffle: $shuffle")

        // ---- progress bar ----
        val barWidth = 190
        val barHeight = 7
        val barX = x
        val barY = y + 2

        val t = if (dur > 0.0) (pos / dur).coerceIn(0.0, 1.0).toFloat() else 0f
        val fill = (barWidth * t).toInt().coerceIn(0, barWidth)

        ctx.fill(barX, barY, barX + barWidth, barY + barHeight, 0x88000000.toInt())
        ctx.fill(barX, barY, barX + fill, barY + barHeight, 0xCCFFFFFF.toInt())
    }

    private fun fmt(sec: Double): String {
        val s = sec.toInt().coerceAtLeast(0)
        val m = s / 60
        val r = s % 60
        return "%d:%02d".format(m, r)
    }
}
