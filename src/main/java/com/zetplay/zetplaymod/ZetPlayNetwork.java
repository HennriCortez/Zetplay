package com.zetplay.zetplaymod;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;

public class ZetPlayNetwork {

    public record PlayerStatePayload(
            String title,
            boolean paused,
            long elapsedMs,
            long durationMs,
            long lyricShiftMs,
            List<String> lyricTexts,
            List<Long> lyricTimes,
            List<String> queueItems
    ) implements CustomPacketPayload {
        public static final Type<PlayerStatePayload> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(ZetPlayMod.MOD_ID, "player_state"));

        public static final StreamCodec<RegistryFriendlyByteBuf, PlayerStatePayload> CODEC =
                StreamCodec.of(
                        (buf, val) -> {
                            ByteBufCodecs.STRING_UTF8.encode(buf, val.title());
                            ByteBufCodecs.BOOL.encode(buf, val.paused());
                            ByteBufCodecs.VAR_LONG.encode(buf, val.elapsedMs());
                            ByteBufCodecs.VAR_LONG.encode(buf, val.durationMs());
                            ByteBufCodecs.VAR_LONG.encode(buf, val.lyricShiftMs());
                            ByteBufCodecs.VAR_INT.encode(buf, val.lyricTexts().size());
                            for (int i = 0; i < val.lyricTexts().size(); i++) {
                                ByteBufCodecs.STRING_UTF8.encode(buf, val.lyricTexts().get(i));
                                ByteBufCodecs.VAR_LONG.encode(buf, val.lyricTimes().get(i));
                            }
                            ByteBufCodecs.VAR_INT.encode(buf, val.queueItems().size());
                            for (String q : val.queueItems()) {
                                ByteBufCodecs.STRING_UTF8.encode(buf, q);
                            }
                        },
                        buf -> {
                            String title = ByteBufCodecs.STRING_UTF8.decode(buf);
                            boolean paused = ByteBufCodecs.BOOL.decode(buf);
                            long elapsedMs = ByteBufCodecs.VAR_LONG.decode(buf);
                            long durationMs = ByteBufCodecs.VAR_LONG.decode(buf);
                            long lyricShiftMs = ByteBufCodecs.VAR_LONG.decode(buf);
                            int count = ByteBufCodecs.VAR_INT.decode(buf);
                            List<String> texts = new ArrayList<>(count);
                            List<Long> times = new ArrayList<>(count);
                            for (int i = 0; i < count; i++) {
                                texts.add(ByteBufCodecs.STRING_UTF8.decode(buf));
                                times.add(ByteBufCodecs.VAR_LONG.decode(buf));
                            }
                            int qCount = ByteBufCodecs.VAR_INT.decode(buf);
                            List<String> queueItems = new ArrayList<>(qCount);
                            for (int i = 0; i < qCount; i++) {
                                queueItems.add(ByteBufCodecs.STRING_UTF8.decode(buf));
                            }
                            return new PlayerStatePayload(title, paused, elapsedMs, durationMs, lyricShiftMs, texts, times, queueItems);
                        }
                );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record PlayerActionPayload(String action, int arg) implements CustomPacketPayload {
        public static final Type<PlayerActionPayload> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(ZetPlayMod.MOD_ID, "player_action"));

        public static final StreamCodec<RegistryFriendlyByteBuf, PlayerActionPayload> CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.STRING_UTF8, PlayerActionPayload::action,
                        ByteBufCodecs.VAR_INT, PlayerActionPayload::arg,
                        PlayerActionPayload::new
                );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SearchResultsPayload(
            List<String> titles,
            List<String> urls,
            List<String> durations
    ) implements CustomPacketPayload {
        public static final Type<SearchResultsPayload> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(ZetPlayMod.MOD_ID, "search_results"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SearchResultsPayload> CODEC =
                StreamCodec.of(
                        (buf, val) -> {
                            ByteBufCodecs.VAR_INT.encode(buf, val.titles().size());
                            for (int i = 0; i < val.titles().size(); i++) {
                                ByteBufCodecs.STRING_UTF8.encode(buf, val.titles().get(i));
                                ByteBufCodecs.STRING_UTF8.encode(buf, val.urls().get(i));
                                ByteBufCodecs.STRING_UTF8.encode(buf, val.durations().get(i));
                            }
                        },
                        buf -> {
                            int count = ByteBufCodecs.VAR_INT.decode(buf);
                            List<String> titles = new ArrayList<>(count);
                            List<String> urls = new ArrayList<>(count);
                            List<String> durations = new ArrayList<>(count);
                            for (int i = 0; i < count; i++) {
                                titles.add(ByteBufCodecs.STRING_UTF8.decode(buf));
                                urls.add(ByteBufCodecs.STRING_UTF8.decode(buf));
                                durations.add(ByteBufCodecs.STRING_UTF8.decode(buf));
                            }
                            return new SearchResultsPayload(titles, urls, durations);
                        }
                );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public static void register() {
        PayloadTypeRegistry.clientboundPlay().register(PlayerStatePayload.TYPE, PlayerStatePayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(SearchResultsPayload.TYPE, SearchResultsPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(PlayerActionPayload.TYPE, PlayerActionPayload.CODEC);

        ServerPlayNetworking.registerGlobalReceiver(PlayerActionPayload.TYPE, (payload, context) -> {
            ServerPlayer sender = context.player();
            context.server().execute(() -> handleAction(sender, payload.action(), payload.arg()));
        });
    }

    private static void handleAction(ServerPlayer sender, String action, int arg) {
        ZetPlayPlugin plugin = ZetPlayPlugin.INSTANCE;
        if (action.startsWith("SEARCH_QUERY:")) {
            String q = action.substring("SEARCH_QUERY:".length()).trim();
            if (!q.isEmpty()) searchAndSend(sender, q);
            return;
        }
        if (action.startsWith("PLAY_QUERY:")) {
            String q = action.substring("PLAY_QUERY:".length()).trim();
            if (!q.isEmpty()) ZetPlayCommands.handlePlay(sender, q);
            return;
        }
        if (action.startsWith("KARAOKE_QUERY:")) {
            String q = action.substring("KARAOKE_QUERY:".length()).trim();
            if (!q.isEmpty() && plugin != null && plugin.getServerApi() != null) {
                KaraokeManager.enqueueOrStart(plugin.getServerApi(), q, List.of(sender));
                ZetPlayCommands.handlePlay(sender, q);
            }
            return;
        }
        switch (action) {
            case "PAUSE_RESUME" -> {
                if (plugin != null) {
                    boolean nextPaused = !plugin.playQueue.isPaused();
                    plugin.playQueue.setPaused(nextPaused);
                    KaraokeManager.setPaused(nextPaused);
                }
            }
            case "SKIP" -> {
                if (plugin != null) plugin.playQueue.requestSkip();
            }
            case "STOP" -> {
                if (plugin != null) plugin.playQueue.requestStop();
                KaraokeManager.stopSession();
            }
            case "SEEK_LYRIC" -> KaraokeManager.seekToLine(arg);
            case "SHIFT_LYRIC" -> KaraokeManager.shiftLyrics(arg / 1000.0);
            case "TOGGLE_LYRICS" -> KaraokeManager.toggleLyrics(sender.getUUID());
            case "TOGGLE_BACKING" -> KaraokeManager.toggleBackingVocals();
            case "TOGGLE_VOCALS" -> {
                boolean enabled = KaraokeManager.toggleVocals();
                if (plugin != null) {
                    long sec = Math.max(0, (System.currentTimeMillis() - KaraokeManager.getSongStartMs()) / 1000);
                    plugin.playQueue.requestSeek(sec);
                }
                sender.sendSystemMessage(net.minecraft.network.chat.Component.literal(enabled
                        ? "§a[ZetPlay] Vocals ON"
                        : "§e[ZetPlay] Vocals OFF (Instrumental)"), false);
            }
            case "SEEK_TRACK" -> {
                if (plugin != null) plugin.playQueue.requestSeek(arg);
            }
        }
    }

    private static void searchAndSend(ServerPlayer sender, String query) {
        Thread t = new Thread(() -> {
            List<String> titles = new ArrayList<>();
            List<String> urls = new ArrayList<>();
            List<String> durations = new ArrayList<>();
            try {
                // Fast YouTube InnerTube search (~150-300ms)
                var body = new com.google.gson.JsonObject();
                var ctx = new com.google.gson.JsonObject();
                var clientObj = new com.google.gson.JsonObject();
                clientObj.addProperty("clientName", "WEB");
                clientObj.addProperty("clientVersion", "2.20240101.00.00");
                ctx.add("client", clientObj);
                body.add("context", ctx);
                body.addProperty("query", query);

                var http = java.net.http.HttpClient.newBuilder()
                        .connectTimeout(java.time.Duration.ofSeconds(5)).build();
                var req = java.net.http.HttpRequest.newBuilder(
                                java.net.URI.create("https://www.youtube.com/youtubei/v1/search?prettyPrint=false"))
                        .header("Content-Type", "application/json")
                        .timeout(java.time.Duration.ofSeconds(5))
                        .POST(java.net.http.HttpRequest.BodyPublishers.ofString(body.toString()))
                        .build();
                var resp = http.send(req, java.net.http.HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() == 200) {
                    extractInnerTubeVideos(com.google.gson.JsonParser.parseString(resp.body()), titles, urls, durations, 5);
                }
            } catch (Exception e) {
                ZetPlayMod.LOGGER.warn("[ZetPlay] Fast search failed, falling back to yt-dlp: {}", e.getMessage());
            }

            if (titles.isEmpty()) {
                try {
                    Process p = BinaryManager.withPath(new ProcessBuilder(
                            BinaryManager.getYtDlp(),
                            "--flat-playlist",
                            "--dump-json",
                            "ytsearch5:" + query
                    )).redirectErrorStream(false).start();

                    try (var br = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()))) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            var obj = com.google.gson.JsonParser.parseString(line).getAsJsonObject();
                            String title = obj.has("title") && !obj.get("title").isJsonNull() ? obj.get("title").getAsString() : query;
                            String id = obj.has("id") && !obj.get("id").isJsonNull() ? obj.get("id").getAsString() : "";
                            String thumbUrl = !id.isEmpty() ? "https://i.ytimg.com/vi/" + id + "/mqdefault.jpg" : "";
                            String dur = obj.has("duration_string") && !obj.get("duration_string").isJsonNull() ? obj.get("duration_string").getAsString() : "";
                            titles.add(title);
                            urls.add(thumbUrl);
                            durations.add(dur);
                        }
                    }
                    p.waitFor();
                } catch (Exception e) {
                    ZetPlayMod.LOGGER.warn("[ZetPlay] Search failed for '{}': {}", query, e.getMessage());
                }
            }
            if (ServerPlayNetworking.canSend(sender, SearchResultsPayload.TYPE)) {
                ServerPlayNetworking.send(sender, new SearchResultsPayload(titles, urls, durations));
            }
        }, "zetplay-search");
        t.setDaemon(true);
        t.start();
    }

    private static void extractInnerTubeVideos(com.google.gson.JsonElement el, List<String> titles,
                                               List<String> urls, List<String> durations, int limit) {
        if (titles.size() >= limit || el == null || el.isJsonNull()) return;
        if (el.isJsonObject()) {
            var obj = el.getAsJsonObject();
            if (obj.has("videoRenderer")) {
                var vr = obj.getAsJsonObject("videoRenderer");
                String id = vr.has("videoId") ? vr.get("videoId").getAsString() : "";
                String title = "";
                if (vr.has("title") && vr.getAsJsonObject("title").has("runs")) {
                    var runs = vr.getAsJsonObject("title").getAsJsonArray("runs");
                    if (!runs.isEmpty()) title = runs.get(0).getAsJsonObject().get("text").getAsString();
                }
                String dur = "";
                if (vr.has("lengthText") && vr.getAsJsonObject("lengthText").has("simpleText")) {
                    dur = vr.getAsJsonObject("lengthText").get("simpleText").getAsString();
                }
                if (!id.isEmpty() && !title.isEmpty()) {
                    titles.add(title);
                    urls.add("https://i.ytimg.com/vi/" + id + "/mqdefault.jpg");
                    durations.add(dur);
                }
                return;
            }
            for (var entry : obj.entrySet()) {
                extractInnerTubeVideos(entry.getValue(), titles, urls, durations, limit);
                if (titles.size() >= limit) return;
            }
        } else if (el.isJsonArray()) {
            for (var child : el.getAsJsonArray()) {
                extractInnerTubeVideos(child, titles, urls, durations, limit);
                if (titles.size() >= limit) return;
            }
        }
    }

    public static void broadcastState(MinecraftServer server, String title, boolean paused, long elapsedMs,
                                      long lyricShiftMs, List<KaraokeManager.LyricLine> lyrics) {
        if (server == null) return;
        List<String> texts = new ArrayList<>(lyrics.size());
        List<Long> times = new ArrayList<>(lyrics.size());
        for (KaraokeManager.LyricLine line : lyrics) {
            texts.add(line.text());
            times.add(line.timeMs());
        }
        List<String> queueItems = new ArrayList<>();
        if (ZetPlayPlugin.INSTANCE != null) {
            String prepQ = ZetPlayPlugin.INSTANCE.getPreparingQuery();
            String prepS = ZetPlayPlugin.INSTANCE.getPreparingStatus();
            for (ZetPlayQueue.Track t : ZetPlayPlugin.INSTANCE.playQueue.snapshot()) {
                boolean isK = KaraokeManager.isCurrentOrQueued(t.query());
                String prefix = isK ? "§d🎤 " : "§b♪ ";
                String status = (!prepS.isEmpty() && t.query().equals(prepQ)) ? "§e[" + prepS + "] " : "";
                queueItems.add(prefix + status + (isK ? "§d" : "§b") + t.title());
            }
        }
        long durationMs = ZetPlayPlugin.INSTANCE != null ? ZetPlayPlugin.INSTANCE.getActiveDurationMs() : 0;
        PlayerStatePayload payload = new PlayerStatePayload(title, paused, elapsedMs, durationMs, lyricShiftMs, texts, times, queueItems);
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (ServerPlayNetworking.canSend(p, PlayerStatePayload.TYPE)) {
                ServerPlayNetworking.send(p, payload);
            }
        }
    }
}
