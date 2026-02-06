// File 2: command_handler.kt
package github.donskyblock.funnyutilsmod.client.commands

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.context.CommandContext
import github.donskyblock.funnyutilsmod.client.mp3_player.FilePathSelector
import github.donskyblock.funnyutilsmod.client.mp3_player.PlaylistManagerHolder
import github.donskyblock.funnyutilsmod.client.mp3_player.PlaylistZipDownloader
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.argument
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.text.Text
import java.net.URLEncoder

class command_handler {

    companion object {
        // ✅ USE THE SHARED INSTANCE (do NOT create a new MP3PlaylistManager())
        private val playlistManager = PlaylistManagerHolder.instance

        private val pathSelector = FilePathSelector()

        private val zipDownloader = PlaylistZipDownloader(
            youtubeZipApiUrl = { input ->
                "https://ytapi.donskyblock.xyz/playlists/youtubeZip?input=" +
                        URLEncoder.encode(input, "UTF-8")
            },
            youtubeHeaders = { emptyMap() }
        )

        fun register() {
            ClientCommandRegistrationCallback.EVENT.register { dispatcher, _ ->
                registerCommands(dispatcher)
            }
        }

        private fun registerCommands(dispatcher: CommandDispatcher<FabricClientCommandSource>) {
            dispatcher.register(
                ClientCommandManager.literal("mp3")
                    .then(ClientCommandManager.literal("help").executes { ctx -> help(ctx) })
                    .executes { ctx -> help(ctx) }

                    .then(ClientCommandManager.literal("playlists").executes { ctx ->
                        val list = playlistManager.listPlaylists()
                        if (list.isEmpty()) {
                            msg(ctx, "No playlists installed. Use /mp3 download cdn <url> or /mp3 download youtube <url>.")
                        } else {
                            msg(ctx, "Playlists (${list.size}): ${list.joinToString(", ")}")
                        }
                        1
                    })

                    .then(
                        ClientCommandManager.literal("play")
                            .then(
                                argument("playlist", StringArgumentType.greedyString())
                                    .executes { ctx ->
                                        val name = StringArgumentType.getString(ctx, "playlist")
                                        if (!playlistManager.loadPlaylist(name)) {
                                            msg(ctx, "Playlist not found or empty: \"$name\". Try /mp3 playlists")
                                            return@executes 0
                                        }
                                        playlistManager.play()
                                        msg(ctx, "Playing: ${playlistManager.getCurrentPlaylistName()} (${playlistManager.trackCount()} tracks)")
                                        1
                                    }
                            )
                    )

                    .then(ClientCommandManager.literal("tracks").executes { ctx ->
                        val cur = playlistManager.getCurrentPlaylistName()
                        if (cur == null) {
                            msg(ctx, "No playlist loaded. Use /mp3 play <playlist>")
                            return@executes 0
                        }
                        val tracks = playlistManager.listTracks()
                        msg(ctx, "Tracks in \"$cur\" (${tracks.size}):")
                        tracks.take(25).forEachIndexed { i, t ->
                            msg(ctx, " - ${i + 1}. $t")
                        }
                        if (tracks.size > 25) msg(ctx, "…and ${tracks.size - 25} more")
                        1
                    })

                    .then(ClientCommandManager.literal("stop").executes { ctx ->
                        playlistManager.stop()
                        msg(ctx, "Stopped.")
                        1
                    })
                    .then(ClientCommandManager.literal("pause").executes { ctx ->
                        playlistManager.pause()
                        msg(ctx, "Paused.")
                        1
                    })
                    .then(ClientCommandManager.literal("resume").executes { ctx ->
                        playlistManager.resume()
                        msg(ctx, "Resumed.")
                        1
                    })

                    .then(ClientCommandManager.literal("next").executes { ctx ->
                        playlistManager.next()
                        msg(ctx, "Next: ${playlistManager.currentTrackName() ?: "(unknown)"}")
                        1
                    })
                    .then(ClientCommandManager.literal("prev").executes { ctx ->
                        playlistManager.previous()
                        msg(ctx, "Previous: ${playlistManager.currentTrackName() ?: "(unknown)"}")
                        1
                    })

                    .then(
                        ClientCommandManager.literal("shuffle")
                            .then(ClientCommandManager.literal("on").executes { ctx ->
                                playlistManager.setShuffle(true)
                                msg(ctx, "Shuffle: ON")
                                1
                            })
                            .then(ClientCommandManager.literal("off").executes { ctx ->
                                playlistManager.setShuffle(false)
                                msg(ctx, "Shuffle: OFF")
                                1
                            })
                            .then(ClientCommandManager.literal("toggle").executes { ctx ->
                                val now = playlistManager.toggleShuffle()
                                msg(ctx, "Shuffle: ${if (now) "ON" else "OFF"}")
                                1
                            })
                            .executes { ctx ->
                                val now = playlistManager.toggleShuffle()
                                msg(ctx, "Shuffle: ${if (now) "ON" else "OFF"}")
                                1
                            }
                    )

                    .then(ClientCommandManager.literal("pos").executes { ctx ->
                        val sec = playlistManager.positionSeconds()
                        msg(ctx, "Position: %.1fs".format(sec))
                        1
                    })

                    .then(ClientCommandManager.literal("folder").executes { ctx ->
                        pathSelector.promptForSaveFolder { folder ->
                            println("Selected save folder: ${folder.absolutePath}")
                        }
                        msg(ctx, "Opened folder picker. Your selection will be saved.")
                        1
                    })

                    .then(
                        ClientCommandManager.literal("download")
                            .then(
                                ClientCommandManager.literal("youtube")
                                    .then(
                                        argument("input", StringArgumentType.greedyString())
                                            .executes { ctx ->
                                                val input = StringArgumentType.getString(ctx, "input")
                                                startDownload(ctx, PlaylistZipDownloader.Mode.YOUTUBE, input)
                                            }
                                    )
                            )
                            .then(
                                ClientCommandManager.literal("cdn")
                                    .then(
                                        argument("url", StringArgumentType.greedyString())
                                            .executes { ctx ->
                                                val url = StringArgumentType.getString(ctx, "url")
                                                startDownload(ctx, PlaylistZipDownloader.Mode.CDN, url)
                                            }
                                    )
                            )
                    )
            )
        }

        private fun startDownload(
            ctx: CommandContext<FabricClientCommandSource>,
            mode: PlaylistZipDownloader.Mode,
            input: String
        ): Int {
            val saveDir = pathSelector.loadSavedPath()

            msg(ctx, "Downloading playlist ZIP (${mode.name.lowercase()})…")

            zipDownloader.downloadAndInstall(
                mode = mode,
                inputUrlOrId = input,
                saveDir = saveDir,
                onSuccess = { folder ->
                    msg(ctx, "Installed: ${folder.name} (${folder.absolutePath})")
                    // refresh list (safe even if none loaded)
                    playlistManager.refreshCurrentPlaylist()
                },
                onError = { err ->
                    err.printStackTrace()
                    msg(ctx, "§cDownload failed: ${err::class.simpleName}: ${err.message ?: "unknown error"}")
                }
            )

            msg(ctx, "Request started. When complete: /mp3 playlists then /mp3 play <name>.")
            return 1
        }

        private fun help(ctx: CommandContext<FabricClientCommandSource>): Int {
            msg(ctx, "§6/mp3 commands:")
            msg(ctx, " §e/mp3 playlists§7 - list installed playlists")
            msg(ctx, " §e/mp3 play <playlist>§7 - load+play playlist")
            msg(ctx, " §e/mp3 tracks§7 - list tracks in current playlist")
            msg(ctx, " §e/mp3 stop|pause|resume§7 - playback controls")
            msg(ctx, " §e/mp3 next|prev§7 - skip tracks")
            msg(ctx, " §e/mp3 shuffle on|off|toggle§7 - shuffle mode")
            msg(ctx, " §e/mp3 seek <seconds>§7 - jump within current track")
            msg(ctx, " §e/mp3 pos§7 - show position")
            msg(ctx, " §e/mp3 folder§7 - choose download/install folder")
            msg(ctx, " §e/mp3 download youtube <url-or-id>§7 - uses your YouTube ZIP API")
            msg(ctx, " §e/mp3 download cdn <url>§7 - downloads ZIP directly from URL")
            return 1
        }

        private fun msg(ctx: CommandContext<FabricClientCommandSource>, text: String) {
            ctx.source.player?.sendMessage(Text.literal(text), false)
        }
    }
}
