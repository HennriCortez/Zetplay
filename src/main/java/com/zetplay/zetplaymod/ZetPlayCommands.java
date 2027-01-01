package com.zetplay.zetplaymod;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.arguments.EntityArgument;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ZetPlayCommands {

    private static final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "zetplay-download");
        t.setDaemon(true);
        return t;
    });

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            registerCommands(dispatcher);
        });
    }

    private static void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
        
        // ── /play <song-title> (Alias: /p) ──────────────────────────────────
        dispatcher.register(
            Commands.literal("play")
                .then(Commands.argument("song-title", StringArgumentType.greedyString())
                    .suggests((context, builder) -> SharedSuggestionProvider.suggest(
                        List.of("<song-title>", "Minecraft Soundtrack"), builder))
                    .executes(context -> {
                        ServerPlayer player = context.getSource().getPlayerOrException();
                        String query = StringArgumentType.getString(context, "song-title");
                        handlePlay(player, query);
                        return 1;
                    })
                )
        );

        dispatcher.register(
            Commands.literal("p")
                .then(Commands.argument("song-title", StringArgumentType.greedyString())
                    .suggests((context, builder) -> SharedSuggestionProvider.suggest(
                        List.of("<song-title>", "Minecraft Soundtrack"), builder))
                    .executes(context -> {
                        ServerPlayer player = context.getSource().getPlayerOrException();
                        String query = StringArgumentType.getString(context, "song-title");
                        handlePlay(player, query);
                        return 1;
                    })
                )
        );

        // ── /lyrics ───────────────────────────────────────────────────────────
        dispatcher.register(
            Commands.literal("lyrics")
                .executes(context -> {
                    ServerPlayer player = context.getSource().getPlayerOrException();
                    boolean shown = KaraokeManager.toggleLyrics(player.getUUID());
                    player.sendSystemMessage(Component.literal(shown
                            ? "§a[ZetPlay] Lyrics enabled."
                            : "§e[ZetPlay] Lyrics hidden."));
                    return 1;
                })
                .then(Commands.literal("sync")
                    .executes(context -> {
                        if (KaraokeManager.syncLyricsToFirstLine()) {
                            context.getSource().sendSuccess(() -> Component.literal("§a[ZetPlay] Lyrics synced to first line!"), false);
                        } else {
                            context.getSource().sendFailure(Component.literal("§c[ZetPlay] No lyrics loaded to sync."));
                        }
                        return 1;
                    })
                )
                .then(Commands.literal("seek")
                    .executes(context -> {
                        ServerPlayer player = context.getSource().getPlayerOrException();
                        KaraokeManager.showSeekableLyrics(player);
                        return 1;
                    })
                    .then(Commands.argument("line", IntegerArgumentType.integer(1))
                        .executes(context -> {
                            int line = IntegerArgumentType.getInteger(context, "line");
                            if (KaraokeManager.seekToLine(line)) {
                                context.getSource().sendSuccess(() -> Component.literal("§a[ZetPlay] Synced lyrics to line #" + line + "!"), false);
                            } else {
                                context.getSource().sendFailure(Component.literal("§c[ZetPlay] Invalid lyric line #" + line + "."));
                            }
                            return 1;
                        })
                    )
                )
                .then(Commands.literal("shift")
                    .then(Commands.argument("seconds", DoubleArgumentType.doubleArg(-60.0, 60.0))
                        .executes(context -> {
                            double sec = DoubleArgumentType.getDouble(context, "seconds");
                            KaraokeManager.shiftLyrics(sec);
                            context.getSource().sendSuccess(() -> Component.literal("§a[ZetPlay] Shifted lyrics by " + sec + "s (total: " + (KaraokeManager.getLyricShiftMs() / 1000.0) + "s)."), false);
                            return 1;
                        })
                    )
                )
        );

        // ── /karaoke ──────────────────────────────────────────────────────────
        dispatcher.register(
            Commands.literal("karaoke")
                .then(Commands.literal("calibrate")
                    .executes(context -> {
                        ServerPlayer player = context.getSource().getPlayerOrException();
                        ZetPlayPlugin plugin = ZetPlayPlugin.INSTANCE;
                        if (plugin == null || plugin.getChannel() == null || plugin.getEncoder() == null) {
                            player.sendSystemMessage(Component.literal("§c[ZetPlay] Voice chat not ready."));
                            return 0;
                        }
                        KaraokeManager.startCalibration(player, plugin.getChannel(), plugin.getEncoder());
                        return 1;
                    })
                )
                .then(Commands.literal("offset")
                    .then(Commands.argument("ms", IntegerArgumentType.integer(0, 600))
                        .executes(context -> {
                            ServerPlayer player = context.getSource().getPlayerOrException();
                            int ms = IntegerArgumentType.getInteger(context, "ms");
                            KaraokeManager.setOffset(player.getUUID(), ms);
                            player.sendSystemMessage(Component.literal("§a[ZetPlay] Karaoke offset set to " + ms + "ms."));
                            return 1;
                        })
                    )
                )
                .then(Commands.literal("lyricshift")
                    .then(Commands.argument("seconds", DoubleArgumentType.doubleArg(-60.0, 60.0))
                        .executes(context -> {
                            double sec = DoubleArgumentType.getDouble(context, "seconds");
                            KaraokeManager.shiftLyrics(sec);
                            context.getSource().sendSuccess(() -> Component.literal("§a[ZetPlay] Shifted lyrics by " + sec + "s (total: " + (KaraokeManager.getLyricShiftMs() / 1000.0) + "s)."), false);
                            return 1;
                        })
                    )
                )
                .then(Commands.literal("resetoffset")
                    .executes(context -> {
                        ServerPlayer player = context.getSource().getPlayerOrException();
                        KaraokeManager.resetOffset(player.getUUID());
                        player.sendSystemMessage(Component.literal("§a[ZetPlay] Karaoke offset reset to automatic (" + KaraokeManager.getOffset(player.getUUID()) + "ms)."));
                        return 1;
                    })
                )
                .then(Commands.literal("queue")
                    .executes(context -> {
                        KaraokeManager.KaraokeEntry current = KaraokeManager.getCurrentEntry();
                        List<KaraokeManager.KaraokeEntry> q = KaraokeManager.getQueue();
                        if (current == null && q.isEmpty()) {
                            context.getSource().sendSuccess(() -> Component.literal("§7[ZetPlay] Karaoke queue is empty."), false);
                            return 1;
                        }
                        if (current != null) {
                            context.getSource().sendSuccess(() -> Component.literal("§d[Karaoke Now] §f" + current.query() + " §7(Singers: §e" + current.singerNames() + "§7)"), false);
                        }
                        for (int i = 0; i < q.size(); i++) {
                            KaraokeManager.KaraokeEntry e = q.get(i);
                            int idx = i + 1;
                            context.getSource().sendSuccess(() -> Component.literal("§7#" + idx + ": §f" + e.query() + " §7(Singers: §e" + e.singerNames() + "§7)"), false);
                        }
                        return 1;
                    })
                )
                .then(Commands.literal("skip")
                    .executes(context -> {
                        ZetPlayPlugin plugin = ZetPlayPlugin.INSTANCE;
                        if (plugin == null || plugin.getServerApi() == null) return 0;
                        plugin.playQueue.requestSkip();
                        KaraokeManager.KaraokeEntry next = KaraokeManager.pollNext(plugin.getServerApi());
                        if (next != null) {
                            context.getSource().sendSuccess(() -> Component.literal("§d[ZetPlay] Skipping to next karaoke: §f" + next.query() + " §7(" + next.singerNames() + ")"), false);
                        } else {
                            context.getSource().sendSuccess(() -> Component.literal("§e[ZetPlay] Karaoke queue finished."), false);
                        }
                        return 1;
                    })
                )
                .then(Commands.literal("backing")
                    .executes(context -> {
                        boolean keep = KaraokeManager.toggleBackingVocals();
                        context.getSource().sendSuccess(() -> Component.literal(keep
                                ? "§a[ZetPlay] Karaoke will keep backing vocals & harmonies (KARA_2)."
                                : "§e[ZetPlay] Karaoke will remove all vocals (Inst_HQ_3)."), false);
                        return 1;
                    })
                )
                .then(Commands.literal("stop")
                    .executes(context -> {
                        KaraokeManager.stopSession();
                        context.getSource().sendSuccess(() -> Component.literal("§e[ZetPlay] Karaoke mode stopped."), false);
                        return 1;
                    })
                )
                .then(Commands.literal("start")
                    .then(Commands.argument("song-title", StringArgumentType.greedyString())
                        .executes(context -> {
                            ServerPlayer player = context.getSource().getPlayerOrException();
                            String query = StringArgumentType.getString(context, "song-title");
                            ZetPlayPlugin plugin = ZetPlayPlugin.INSTANCE;
                            if (plugin == null || plugin.getServerApi() == null) {
                                player.sendSystemMessage(Component.literal("§c[ZetPlay] Voice chat not ready."));
                                return 0;
                            }
                            boolean started = KaraokeManager.enqueueOrStart(plugin.getServerApi(), query, List.of(player));
                            if (started) {
                                player.sendSystemMessage(Component.literal("§d[ZetPlay] Karaoke started! Sing along (offset: " + KaraokeManager.getOffset(player.getUUID()) + "ms)."));
                            } else {
                                int pos = KaraokeManager.getQueue().size();
                                player.sendSystemMessage(Component.literal("§d[ZetPlay] Added to karaoke queue (#" + pos + "): §f" + query));
                            }
                            handlePlay(player, query);
                            return 1;
                        })
                    )
                )
                .then(Commands.literal("duet")
                    .then(Commands.argument("partner", EntityArgument.player())
                        .then(Commands.argument("song-title", StringArgumentType.greedyString())
                            .executes(context -> {
                                ServerPlayer player = context.getSource().getPlayerOrException();
                                ServerPlayer partner = EntityArgument.getPlayer(context, "partner");
                                String query = StringArgumentType.getString(context, "song-title");
                                ZetPlayPlugin plugin = ZetPlayPlugin.INSTANCE;
                                if (plugin == null || plugin.getServerApi() == null) {
                                    player.sendSystemMessage(Component.literal("§c[ZetPlay] Voice chat not ready."));
                                    return 0;
                                }
                                boolean started = KaraokeManager.enqueueOrStart(plugin.getServerApi(), query, List.of(player, partner));
                                if (started) {
                                    player.sendSystemMessage(Component.literal("§d[ZetPlay] Duet karaoke started with " + partner.getName().getString() + "!"));
                                    partner.sendSystemMessage(Component.literal("§d[ZetPlay] Duet karaoke started with " + player.getName().getString() + "!"));
                                } else {
                                    int pos = KaraokeManager.getQueue().size();
                                    player.sendSystemMessage(Component.literal("§d[ZetPlay] Duet added to karaoke queue (#" + pos + "): §f" + query));
                                    partner.sendSystemMessage(Component.literal("§d[ZetPlay] Duet added to karaoke queue (#" + pos + ") with " + player.getName().getString() + ": §f" + query));
                                }
                                handlePlay(player, query);
                                return 1;
                            })
                        )
                    )
                )
        );

        // ── /stream <station-or-url> ─────────────────────────────────────────
        dispatcher.register(
            Commands.literal("stream")
                .then(Commands.argument("target", StringArgumentType.greedyString())
                    .suggests((context, builder) -> {
                        List<String> suggestions = new ArrayList<>(ZetPlayStations.getAll().keySet());
                        suggestions.add("<url>");
                        return SharedSuggestionProvider.suggest(suggestions, builder);
                    })
                    .executes(context -> {
                        ServerPlayer player = context.getSource().getPlayerOrException();
                        String target = StringArgumentType.getString(context, "target");
                        handleStream(player, target);
                        return 1;
                    })
                )
        );

        // ── /register <station-name> <url> ──────────────────────────────────
        dispatcher.register(
            Commands.literal("register")
                .then(Commands.argument("name", StringArgumentType.word())
                    .then(Commands.argument("url", StringArgumentType.greedyString())
                        .executes(context -> {
                            ServerPlayer player = context.getSource().getPlayerOrException();
                            String name = StringArgumentType.getString(context, "name");
                            String url = StringArgumentType.getString(context, "url");
                            handleRegisterStation(player, name, url);
                            return 1;
                        })
                    )
                )
        );

        // ── /stopstream ─────────────────────────────────────────────────────
        dispatcher.register(
            Commands.literal("stopstream")
                .executes(context -> {
                    ServerPlayer player = context.getSource().getPlayerOrException();
                    ChatCommandListener listener = ChatCommandListener.INSTANCE;
                    if (listener != null) {
                        listener.executeStopStream(player);
                    }
                    return 1;
                })
        );

        // ── /streaminfo ─────────────────────────────────────────────────────
        dispatcher.register(
            Commands.literal("streaminfo")
                .executes(context -> {
                    ServerPlayer player = context.getSource().getPlayerOrException();
                    ChatCommandListener listener = ChatCommandListener.INSTANCE;
                    if (listener != null) {
                        listener.executeStreamInfo(player);
                    }
                    return 1;
                })
        );

        // ── Dynamic /np Command (Aliases: /nowplaying, /name) ──────────────
        dispatcher.register(Commands.literal("np").executes(c -> handleMergedNowPlaying(c.getSource().getPlayerOrException())));
        dispatcher.register(Commands.literal("nowplaying").executes(c -> handleMergedNowPlaying(c.getSource().getPlayerOrException())));
        dispatcher.register(Commands.literal("name").executes(c -> handleMergedNowPlaying(c.getSource().getPlayerOrException())));

        // ── Queue Control Commands ──────────────────────────────────────────
        dispatcher.register(Commands.literal("skip").executes(c -> handleSkip(c.getSource().getPlayerOrException())));
        dispatcher.register(Commands.literal("pause").executes(c -> handlePause(c.getSource().getPlayerOrException())));
        dispatcher.register(Commands.literal("resume").executes(c -> handleResume(c.getSource().getPlayerOrException())));
        dispatcher.register(Commands.literal("s").executes(c -> handleStop(c.getSource().getPlayerOrException())));
        dispatcher.register(Commands.literal("queue").executes(c -> handleQueue(c.getSource().getPlayerOrException())));
        dispatcher.register(Commands.literal("q").executes(c -> handleQueue(c.getSource().getPlayerOrException())));
    }

    // ── Command Action Handlers ──────────────────────────────────────────────

    private static void handleRegisterStation(ServerPlayer sender, String name, String url) {
        if (!isValidUrl(url)) {
            sender.sendSystemMessage(Component.literal("§c[ZetPlay] Invalid URL format. Must start with http:// or https://"));
            return;
        }

        ZetPlayStations.registerStation(name, url);
        sender.sendSystemMessage(Component.literal("§b[ZetPlay] §fRegistered radio station §e" + name.toLowerCase() + "§f -> §7" + url));
    }

    private static volatile MinecraftServer serverInstance;

    public static MinecraftServer getServer() {
        return serverInstance;
    }

    public static void handlePlay(ServerPlayer sender, String query) {
        serverInstance = sender.level().getServer();
        ZetPlayPlugin plugin = ZetPlayPlugin.INSTANCE;
        MinecraftServer server = sender.level().getServer();
        if (plugin == null || server == null) return;

        ChatCommandListener listener = ChatCommandListener.INSTANCE;
        if (listener != null && listener.isStreamRunning()) {
            sender.sendSystemMessage(Component.literal("§c[ZetPlay] A radio stream is active. Use §a/stopstream§c first."));
            return;
        }

        String displayQuery = query.startsWith("http") ? "YouTube track" : query;
        server.getPlayerList().broadcastSystemMessage(Component.literal("§b[ZetPlay] §fSearching: §e" + displayQuery + "§f..."), false);

        executor.submit(() -> {
            String title = ZetPlayAudio.resolveTitle(query);
            int pos = plugin.enqueue(query, title);

            server.execute(() -> {
                if (plugin.playQueue.getCurrent() == null && pos == 1) {
                    server.getPlayerList().broadcastSystemMessage(Component.literal("§b[ZetPlay] §f▶ Now playing: §e" + title), false);
                } else {
                    server.getPlayerList().broadcastSystemMessage(Component.literal("§b[ZetPlay] §f➕ Queued §7(#" + pos + ")§f: §e" + title), false);
                }
            });
        });
    }

    private static void handleStream(ServerPlayer sender, String target) {
        ZetPlayPlugin plugin = ZetPlayPlugin.INSTANCE;
        MinecraftServer server = sender.level().getServer();
        ChatCommandListener listener = ChatCommandListener.INSTANCE;
        if (plugin == null || server == null || listener == null) return;

        // Resolve target: Check if target is a registered station shortcut, otherwise treat as URL
        String url = ZetPlayStations.getUrl(target);
        if (url == null) {
            url = target;
        }

        if (!isValidUrl(url)) {
            sender.sendSystemMessage(Component.literal("§c[ZetPlay] Invalid station or URL. Register first with §a/register <name> <url>"));
            return;
        }
        if (plugin.playQueue.getCurrent() != null) {
            sender.sendSystemMessage(Component.literal("§c[ZetPlay] Music queue active. Use §a/s§c first."));
            return;
        }
        if (listener.isStreamRunning()) {
            sender.sendSystemMessage(Component.literal("§c[ZetPlay] Already streaming. Use §a/stopstream§c first."));
            return;
        }

        listener.startStream(url, sender, server, plugin);
    }

    private static int handleMergedNowPlaying(ServerPlayer sender) {
        ZetPlayPlugin plugin = ZetPlayPlugin.INSTANCE;
        ChatCommandListener listener = ChatCommandListener.INSTANCE;
        if (plugin == null || listener == null) return 0;

        ZetPlayQueue q = plugin.playQueue;
        ZetPlayQueue.Track current = q.getCurrent();

        // 1. Queue track active
        if (current != null) {
            sender.sendSystemMessage(Component.literal("§b[ZetPlay] §f🎵 Now playing: §e" + current.title() + (q.isPaused() ? " §7(paused)" : "")));
            return 1;
        }

        // 2. Radio stream active -> Trigger ACRCloud
        if (listener.isStreamRunning()) {
            listener.executeTitle(sender);
            return 1;
        }

        sender.sendSystemMessage(Component.literal("§b[ZetPlay] §fNothing is currently playing or streaming."));
        return 1;
    }

    private static int handleSkip(ServerPlayer sender) {
        ZetPlayPlugin plugin = ZetPlayPlugin.INSTANCE;
        if (plugin == null) return 0;
        ZetPlayQueue q = plugin.playQueue;
        ZetPlayQueue.Track current = q.getCurrent();
        if (current == null) {
            sender.sendSystemMessage(Component.literal("§e[ZetPlay] Nothing to skip."));
        } else {
            String skipped = current.title();
            q.requestSkip();
            List<ZetPlayQueue.Track> upcoming = q.snapshot();
            if (!upcoming.isEmpty()) {
                broadcast(sender, "§b[ZetPlay] §f⏭ Skipped §e" + skipped + "§f. Up next: §e" + upcoming.get(0).title());
            } else {
                broadcast(sender, "§b[ZetPlay] §f⏭ Skipped §e" + skipped + "§f. Queue empty.");
            }
        }
        return 1;
    }

    private static int handlePause(ServerPlayer sender) {
        ZetPlayPlugin plugin = ZetPlayPlugin.INSTANCE;
        if (plugin == null) return 0;
        ZetPlayQueue q = plugin.playQueue;
        ZetPlayQueue.Track current = q.getCurrent();
        if (current == null) {
            sender.sendSystemMessage(Component.literal("§e[ZetPlay] Nothing is playing."));
        } else if (q.isPaused()) {
            sender.sendSystemMessage(Component.literal("§e[ZetPlay] Already paused."));
        } else {
            q.setPaused(true);
            broadcast(sender, "§b[ZetPlay] §f⏸ Paused §e" + current.title() + "§f.");
        }
        return 1;
    }

    private static int handleResume(ServerPlayer sender) {
        ZetPlayPlugin plugin = ZetPlayPlugin.INSTANCE;
        if (plugin == null) return 0;
        ZetPlayQueue q = plugin.playQueue;
        if (!q.isPaused()) {
            sender.sendSystemMessage(Component.literal("§e[ZetPlay] Not paused."));
        } else {
            q.setPaused(false);
            ZetPlayQueue.Track current = q.getCurrent();
            broadcast(sender, "§b[ZetPlay] §f▶ Resumed" + (current != null ? " §e" + current.title() : "") + "§f.");
        }
        return 1;
    }

    private static int handleStop(ServerPlayer sender) {
        ZetPlayPlugin plugin = ZetPlayPlugin.INSTANCE;
        if (plugin == null) return 0;
        plugin.playQueue.requestStop();
        broadcast(sender, "§b[ZetPlay] §f⏹ Playback stopped & queue cleared.");
        return 1;
    }

    private static int handleQueue(ServerPlayer sender) {
        ZetPlayPlugin plugin = ZetPlayPlugin.INSTANCE;
        if (plugin == null) return 0;
        ZetPlayQueue q = plugin.playQueue;
        ZetPlayQueue.Track current = q.getCurrent();
        List<ZetPlayQueue.Track> upcoming = q.snapshot();

        if (current == null && upcoming.isEmpty()) {
            sender.sendSystemMessage(Component.literal("§b[ZetPlay] §fQueue is empty."));
            return 1;
        }

        StringBuilder sb = new StringBuilder("§b[ZetPlay] §f🎵 Now: §e");
        sb.append(current != null ? current.title() : "nothing");
        if (!upcoming.isEmpty()) {
            sb.append("\n§fUp next:");
            int i = 1;
            for (ZetPlayQueue.Track t : upcoming) {
                sb.append("\n  §7").append(i++).append(". §f").append(t.title());
                if (i > 10) { sb.append("\n  §7... and ").append(upcoming.size() - 10).append(" more"); break; }
            }
        }
        sender.sendSystemMessage(Component.literal(sb.toString()));
        return 1;
    }

    private static void broadcast(ServerPlayer sender, String msg) {
        MinecraftServer server = sender.level().getServer();
        if (server != null) {
            server.getPlayerList().broadcastSystemMessage(Component.literal(msg), false);
        }
    }

    private static boolean isValidUrl(String s) {
        try {
            URL url = URI.create(s).toURL();
            String proto = url.getProtocol();
            return proto.equals("http") || proto.equals("https");
        } catch (Exception e) {
            return false;
        }
    }
}