package com.zetplay.zetplaymod;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.audiochannel.StaticAudioChannel;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import de.maxhenkel.voicechat.api.opus.OpusDecoder;
import de.maxhenkel.voicechat.api.opus.OpusEncoder;
import de.maxhenkel.voicechat.api.opus.OpusEncoderMode;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class KaraokeManager {

    private static final int DEFAULT_JITTER_MS = 60;
    private static final int FRAME_MS = 20;
    private static final UUID SINGER_CHANNEL_ID = UUID.fromString("b2c3d4e5-f6a7-8901-bcde-f12345678901");

    private static final Map<UUID, Integer> calibratedOffsets = new ConcurrentHashMap<>();
    private static final Map<UUID, CalibrationSession> calibrations = new ConcurrentHashMap<>();

    public record LyricLine(long timeMs, String text) {}

    private static volatile List<LyricLine> currentLyrics = Collections.emptyList();
    private static volatile long songStartMs = 0;
    private static volatile long pausedAtMs = 0;
    private static volatile long lyricShiftMs = 0;
    private static volatile boolean songStarted = false;
    private static int lyricTickCounter = 0;
    private static final Pattern LRC_PATTERN = Pattern.compile("\\[(\\d{2}):(\\d{2})\\.(\\d{2,3})](.*)");

    public record KaraokeEntry(String query, List<ServerPlayer> singers) {
        public String singerNames() {
            return singers.stream().map(p -> p.getName().getString()).reduce((a, b) -> a + " & " + b).orElse("Unknown");
        }
    }

    private static volatile boolean active = false;
    private static volatile boolean keepBackingVocals = false;
    private static volatile boolean vocalsEnabled = false;

    public static boolean isVocalsEnabled() {
        return vocalsEnabled;
    }

    public static boolean toggleVocals() {
        vocalsEnabled = !vocalsEnabled;
        return vocalsEnabled;
    }

    public static void setVocalsEnabled(boolean enabled) {
        vocalsEnabled = enabled;
    }

    public static boolean isKeepBackingVocals() {
        return keepBackingVocals;
    }

    public static boolean toggleBackingVocals() {
        keepBackingVocals = !keepBackingVocals;
        return keepBackingVocals;
    }
    private static volatile KaraokeEntry currentEntry = null;
    private static final Queue<KaraokeEntry> karaokeQueue = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private static final Set<UUID> singers = ConcurrentHashMap.newKeySet();
    private static final Set<UUID> lyricsHidden = ConcurrentHashMap.newKeySet();
    private static final Map<UUID, ServerPlayer> singerPlayersMap = new ConcurrentHashMap<>();
    private static final Map<UUID, OpusDecoder> decoders = new ConcurrentHashMap<>();
    private static final Map<UUID, LinkedBlockingQueue<short[]>> singerMicBuffers = new ConcurrentHashMap<>();
    private static final LinkedBlockingQueue<short[]> backtrackDelayBuffer = new LinkedBlockingQueue<>();

    private static volatile int maxOffsetMs = DEFAULT_JITTER_MS;
    private static StaticAudioChannel mainChannel;
    private static StaticAudioChannel singerChannel;
    private static OpusEncoder singerEncoder;

    public static void init(VoicechatServerApi serverApi, StaticAudioChannel audienceChannel, String categoryId) {
        mainChannel = audienceChannel;
        singerEncoder = serverApi.createEncoder(OpusEncoderMode.AUDIO);
        singerChannel = serverApi.createStaticAudioChannel(SINGER_CHANNEL_ID);
        if (singerChannel != null) {
            singerChannel.setCategory(categoryId);
        }
    }

    public static KaraokeEntry getCurrentEntry() {
        return currentEntry;
    }

    public static boolean isCurrentOrQueued(String query) {
        if (currentEntry != null && currentEntry.query().equalsIgnoreCase(query)) return true;
        return karaokeQueue.stream().anyMatch(k -> k.query().equalsIgnoreCase(query));
    }

    public static List<KaraokeEntry> getQueue() {
        return new ArrayList<>(karaokeQueue);
    }

    /**
     * Starts immediately if idle, or queues the karaoke entry if one is already active.
     * Returns true if started immediately, false if queued.
     */
    public static boolean enqueueOrStart(VoicechatServerApi serverApi, String query, List<ServerPlayer> singerPlayers) {
        KaraokeEntry entry = new KaraokeEntry(query, List.copyOf(singerPlayers));
        boolean playerIdle = ZetPlayPlugin.INSTANCE == null || ZetPlayPlugin.INSTANCE.playQueue.getCurrent() == null;
        if (!active && currentEntry == null && playerIdle) {
            startSession(serverApi, singerPlayers);
            currentEntry = entry;
            fetchLyricsAsync(entry.query());
            return true;
        }
        karaokeQueue.offer(entry);
        return false;
    }

    public static KaraokeEntry pollNext(VoicechatServerApi serverApi) {
        KaraokeEntry next = karaokeQueue.poll();
        if (next != null) {
            startSession(serverApi, next.singers());
            currentEntry = next;
            fetchLyricsAsync(next.query());
            return next;
        }
        stopSession();
        return null;
    }

    public static boolean isSinger(UUID uuid) {
        return active && singers.contains(uuid);
    }

    public static boolean toggleLyrics(UUID uuid) {
        if (lyricsHidden.remove(uuid)) {
            return true; // now visible
        }
        lyricsHidden.add(uuid);
        return false; // now hidden
    }

    public static long getSongStartMs() {
        return songStartMs;
    }

    public static void setPaused(boolean paused) {
        if (paused && pausedAtMs == 0) {
            pausedAtMs = System.currentTimeMillis();
        } else if (!paused && pausedAtMs > 0) {
            songStartMs += (System.currentTimeMillis() - pausedAtMs);
            pausedAtMs = 0;
        }
    }

    public static long getElapsedMs() {
        long now = pausedAtMs > 0 ? pausedAtMs : System.currentTimeMillis();
        return Math.max(0, now - songStartMs);
    }

    public static void setElapsedMs(long elapsedMs) {
        pausedAtMs = 0;
        songStartMs = System.currentTimeMillis() - Math.max(0, elapsedMs);
        songStarted = true;
    }

    public static void shiftLyrics(double seconds) {
        lyricShiftMs += Math.round(seconds * 1000.0);
    }

    public static long getLyricShiftMs() {
        return lyricShiftMs;
    }

    public static boolean syncLyricsToFirstLine() {
        return seekToLine(1);
    }

    public static boolean seekToLine(int oneBasedIndex) {
        if (currentLyrics.isEmpty() || oneBasedIndex < 1 || oneBasedIndex > currentLyrics.size()) {
            return false;
        }
        long nowElapsed = System.currentTimeMillis() - songStartMs;
        lyricShiftMs = currentLyrics.get(oneBasedIndex - 1).timeMs() - nowElapsed;
        return true;
    }

    public static void showSeekableLyrics(ServerPlayer player) {
        List<LyricLine> lyrics = currentLyrics;
        if (lyrics.isEmpty()) {
            player.sendSystemMessage(Component.literal("§c[ZetPlay] No synced lyrics loaded."), false);
            return;
        }
        long elapsed = (System.currentTimeMillis() - songStartMs) + lyricShiftMs;
        int currentIdx = -1;
        for (int i = 0; i < lyrics.size(); i++) {
            if (lyrics.get(i).timeMs() <= elapsed) currentIdx = i;
            else break;
        }
        player.sendSystemMessage(Component.literal("§d[ZetPlay] Click a line to sync lyrics to it:"), false);
        for (int i = 0; i < lyrics.size(); i++) {
            int lineNum = i + 1;
            String prefix = (i == currentIdx) ? "§d▶ " : "§7  ";
            String color = (i == currentIdx) ? "§f" : "§7";
            Component lineComp = Component.literal(prefix + "#" + lineNum + " " + color + lyrics.get(i).text())
                    .withStyle(s -> s.withClickEvent(new net.minecraft.network.chat.ClickEvent.RunCommand("/lyrics seek " + lineNum)));
            player.sendSystemMessage(lineComp, false);
        }
    }

    public static void setOffset(UUID uuid, int offsetMs) {
        int clamped = Math.max(0, Math.min(600, offsetMs));
        calibratedOffsets.put(uuid, clamped);
        if (active && singers.contains(uuid)) {
            recomputeMaxOffset();
        }
    }

    public static void resetOffset(UUID uuid) {
        calibratedOffsets.remove(uuid);
        if (active && singers.contains(uuid)) {
            recomputeMaxOffset();
        }
    }

    public static int getOffset(UUID uuid) {
        Integer manual = calibratedOffsets.get(uuid);
        if (manual != null) return manual;
        ServerPlayer p = singerPlayersMap.get(uuid);
        if (p != null) {
            return Math.max(0, Math.min(600, p.connection.latency() + DEFAULT_JITTER_MS));
        }
        return 140;
    }

    public static void fetchLyricsForPlay(String query) {
        songStarted = false;
        songStartMs = System.currentTimeMillis();
        lyricShiftMs = 0;
        lyricTickCounter = 0;
        fetchLyricsAsync(query);
    }

    public static void clearPlayLyrics() {
        currentLyrics = Collections.emptyList();
        songStarted = false;
        ZetPlayNetwork.broadcastState(ZetPlayCommands.getServer(), "", false, 0, 0, Collections.emptyList());
    }

    public static void tickPlayLyrics(short[] musicFrame, net.minecraft.server.MinecraftServer server) {
        if (server == null) return;
        if (ZetPlayPlugin.INSTANCE != null && (ZetPlayPlugin.INSTANCE.isDownloading() || ZetPlayPlugin.INSTANCE.playQueue.getCurrent() == null)) return;
        if (!songStarted) {
            for (short s : musicFrame) {
                if (s != 0) {
                    songStarted = true;
                    songStartMs = System.currentTimeMillis();
                    break;
                }
            }
        }
        if (++lyricTickCounter >= 10) {
            lyricTickCounter = 0;
            if (!songStarted) return;
            if (!currentLyrics.isEmpty()) {
                long elapsed = getElapsedMs() + lyricShiftMs;
                String line = formatLyricAt(currentLyrics, elapsed);
                if (!line.isEmpty()) {
                    for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                        if (!lyricsHidden.contains(p.getUUID())) {
                            p.sendSystemMessage(Component.literal(line), true);
                        }
                    }
                }
            }
            String title = ZetPlayPlugin.INSTANCE != null && ZetPlayPlugin.INSTANCE.playQueue.getCurrent() != null
                    ? (ZetPlayPlugin.INSTANCE.isDownloading() ? "§e[Downloading...] §f" : "") + ZetPlayPlugin.INSTANCE.playQueue.getCurrent().title() : "";
            boolean paused = ZetPlayPlugin.INSTANCE != null && ZetPlayPlugin.INSTANCE.playQueue.isPaused();
            ZetPlayNetwork.broadcastState(server, title, paused, getElapsedMs(), lyricShiftMs, currentLyrics);
        }
    }

    public static boolean isActive() {
        return active;
    }

    public static void startSession(VoicechatServerApi serverApi, List<ServerPlayer> singerPlayers) {
        stopSession();
        for (ServerPlayer p : singerPlayers) {
            singers.add(p.getUUID());
            singerPlayersMap.put(p.getUUID(), p);
            decoders.put(p.getUUID(), serverApi.createDecoder());
            singerMicBuffers.put(p.getUUID(), new LinkedBlockingQueue<>(50));
            VoicechatConnection conn = serverApi.getConnectionOf(p.getUUID());
            if (conn != null) {
                if (mainChannel != null) {
                    mainChannel.removeTarget(conn);
                }
                if (singerChannel != null) {
                    singerChannel.addTarget(conn);
                }
            }
        }
        recomputeMaxOffset();
        songStarted = false;
        songStartMs = System.currentTimeMillis();
        lyricShiftMs = 0;
        lyricTickCounter = 0;
        active = true;
    }

    public static void stopSession() {
        active = false;
        currentEntry = null;
        currentLyrics = Collections.emptyList();
        karaokeQueue.clear();
        if (mainChannel != null && ZetPlayPlugin.INSTANCE != null && ZetPlayPlugin.INSTANCE.getServerApi() != null) {
            VoicechatServerApi api = ZetPlayPlugin.INSTANCE.getServerApi();
            for (UUID id : singers) {
                VoicechatConnection conn = api.getConnectionOf(id);
                if (conn != null) {
                    mainChannel.addTarget(conn);
                }
            }
        }
        singers.clear();
        singerPlayersMap.clear();
        decoders.values().forEach(OpusDecoder::close);
        decoders.clear();
        singerMicBuffers.clear();
        backtrackDelayBuffer.clear();
        if (singerChannel != null) {
            singerChannel.clearTargets();
        }
    }

    private static void recomputeMaxOffset() {
        int max = 0;
        for (UUID id : singers) {
            max = Math.max(max, getOffset(id));
        }
        maxOffsetMs = max;
    }

    public static void startCalibration(ServerPlayer player, StaticAudioChannel mainChannel, OpusEncoder mainEncoder) {
        UUID uuid = player.getUUID();
        if (calibrations.containsKey(uuid)) {
            player.sendSystemMessage(Component.literal("§e[ZetPlay] Calibration already in progress."));
            return;
        }
        CalibrationSession session = new CalibrationSession(player);
        calibrations.put(uuid, session);

        Thread t = new Thread(() -> {
            try {
                player.sendSystemMessage(Component.literal("§b[ZetPlay] Karaoke calibration: clap or say '1, 2, 3, 4' on each beep!"));
                short[] clickFrame = generateClickFrame(ZetPlayAudio.getFrameSamples());
                byte[] encoded = mainEncoder.encode(clickFrame);

                for (int i = 0; i < 4; i++) {
                    session.recordBeatSent(System.currentTimeMillis());
                    mainChannel.send(encoded);
                    Thread.sleep(600);
                }
                Thread.sleep(800);
                int result = session.finish();
                if (result >= 0) {
                    setOffset(uuid, result);
                    player.sendSystemMessage(Component.literal("§a[ZetPlay] Calibrated karaoke offset: " + result + "ms"));
                } else {
                    player.sendSystemMessage(Component.literal("§c[ZetPlay] Calibration failed (no mic input detected). Using default " + getOffset(uuid) + "ms."));
                }
            } catch (InterruptedException ignored) {
            } finally {
                calibrations.remove(uuid);
                session.close();
            }
        }, "zetplay-calibrate-" + uuid);
        t.setDaemon(true);
        t.start();
    }

    public static void onMicrophonePacket(MicrophonePacketEvent event) {
        if (event.getSenderConnection() == null) return;
        UUID senderId = event.getSenderConnection().getPlayer().getUuid();

        CalibrationSession cal = calibrations.get(senderId);
        if (cal != null) {
            cal.onPacket(event.getPacket().getOpusEncodedData(), System.currentTimeMillis());
        }

        if (!active || !singers.contains(senderId)) return;

        OpusDecoder decoder = decoders.get(senderId);
        LinkedBlockingQueue<short[]> buf = singerMicBuffers.get(senderId);
        if (decoder != null && buf != null) {
            short[] pcm = decoder.decode(event.getPacket().getOpusEncodedData());
            if (pcm != null) {
                while (buf.remainingCapacity() == 0) buf.poll();
                buf.offer(pcm);
            }
        }
        event.cancel();
    }

    /**
     * Called for each 20ms music PCM frame when karaoke is active.
     * Sends undelayed music to singers, and returns the delayed+mixed frame for the audience.
     */
    public static short[] processFrame(short[] musicFrame) {
        if (!songStarted) {
            for (short s : musicFrame) {
                if (s != 0) {
                    songStarted = true;
                    songStartMs = System.currentTimeMillis();
                    break;
                }
            }
        }
        if (singerChannel != null && singerEncoder != null) {
            singerChannel.send(singerEncoder.encode(musicFrame));
        }

        if (!songStarted) {
            for (short s : musicFrame) {
                if (s != 0) {
                    songStarted = true;
                    songStartMs = System.currentTimeMillis();
                    break;
                }
            }
        }

        if (++lyricTickCounter >= 10) {
            lyricTickCounter = 0;
            updateLyricsActionBar();
        }

        int delayFrames = maxOffsetMs / FRAME_MS;
        backtrackDelayBuffer.offer(musicFrame);
        short[] delayedMusic = backtrackDelayBuffer.size() > delayFrames
                ? backtrackDelayBuffer.poll()
                : new short[musicFrame.length];

        if (delayedMusic == null) delayedMusic = new short[musicFrame.length];
        short[] mixed = delayedMusic.clone();

        for (UUID singerId : singers) {
            LinkedBlockingQueue<short[]> micBuf = singerMicBuffers.get(singerId);
            if (micBuf == null) continue;
            int singerDelayFrames = Math.max(0, (maxOffsetMs - getOffset(singerId)) / FRAME_MS);
            if (micBuf.size() > singerDelayFrames) {
                short[] micFrame = micBuf.poll();
                if (micFrame != null) {
                    int len = Math.min(mixed.length, micFrame.length);
                    for (int i = 0; i < len; i++) {
                        int sum = mixed[i] + micFrame[i];
                        mixed[i] = (short) Math.max(-32768, Math.min(32767, sum));
                    }
                }
            }
        }
        return mixed;
    }

    private static void fetchLyricsAsync(String query) {
        currentLyrics = Collections.emptyList();
        Thread t = new Thread(() -> {
            try {
                String base = query.startsWith("http") ? ZetPlayAudio.resolveTitle(query) : query;
                String cleanQuery = base.replace('-', ' ').replace('_', ' ')
                        .replaceAll("\\([^)]*\\)", " ")
                        .replaceAll("\\[[^\\]]*\\]", " ")
                        .replaceAll("(?i)\\b(karaoke|instrumental|off\\s*vocal|no\\s*vocals?|lyrics?|lyric\\s*video|minus\\s*one|official\\s*video|official\\s*audio|remastered)\\b", "")
                        .replaceAll("\\s+", " ").trim();
                ZetPlayMod.LOGGER.info("[ZetPlay/Karaoke] Fetching lyrics for '{}'...", cleanQuery);
                String encoded = URLEncoder.encode(cleanQuery, StandardCharsets.UTF_8);
                HttpClient client = HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(10))
                        .build();
                HttpRequest req = HttpRequest.newBuilder(URI.create("https://lrclib.net/api/search?q=" + encoded))
                        .header("User-Agent", "ZetPlay-Minecraft-Mod/3.0")
                        .timeout(Duration.ofSeconds(10))
                        .GET()
                        .build();
                HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() != 200) return;

                JsonArray arr = JsonParser.parseString(resp.body()).getAsJsonArray();
                for (JsonElement el : arr) {
                    JsonObject obj = el.getAsJsonObject();
                    if (obj.has("syncedLyrics") && !obj.get("syncedLyrics").isJsonNull()) {
                        String lrc = obj.get("syncedLyrics").getAsString();
                        if (!lrc.isBlank()) {
                            currentLyrics = parseLrc(lrc);
                            ZetPlayMod.LOGGER.info("[ZetPlay/Karaoke] Loaded {} synced lyric lines for '{}'.", currentLyrics.size(), query);
                            Component syncBtn = Component.literal("§d[ZetPlay] §a§l[Sync Lyrics Now]")
                                    .withStyle(s -> s.withClickEvent(new net.minecraft.network.chat.ClickEvent.RunCommand("/lyrics sync")));
                            for (ServerPlayer p : singerPlayersMap.values()) {
                                p.sendSystemMessage(syncBtn, false);
                            }
                            return;
                        }
                    }
                }
                ZetPlayMod.LOGGER.info("[ZetPlay/Karaoke] No synced lyrics found on LRCLIB for '{}'.", cleanQuery);
                for (ServerPlayer p : singerPlayersMap.values()) {
                    p.sendSystemMessage(Component.literal("§7[ZetPlay] No synced lyrics found for '" + query + "'."), false);
                }
            } catch (Exception e) {
                ZetPlayMod.LOGGER.warn("[ZetPlay/Karaoke] Failed to fetch lyrics for '{}': {}", query, e.getMessage());
            }
        }, "zetplay-lyrics");
        t.setDaemon(true);
        t.start();
    }

    private static List<LyricLine> parseLrc(String lrc) {
        List<LyricLine> lines = new ArrayList<>();
        for (String raw : lrc.split("\n")) {
            Matcher m = LRC_PATTERN.matcher(raw.trim());
            if (m.matches()) {
                long min = Long.parseLong(m.group(1));
                long sec = Long.parseLong(m.group(2));
                String msStr = m.group(3);
                long ms = msStr.length() == 2 ? Long.parseLong(msStr) * 10 : Long.parseLong(msStr);
                String text = m.group(4).trim();
                if (!text.isEmpty()) {
                    lines.add(new LyricLine(min * 60_000L + sec * 1000L + ms, text));
                }
            }
        }
        lines.sort(Comparator.comparingLong(LyricLine::timeMs));
        return lines;
    }

    private static void updateLyricsActionBar() {
        if (!songStarted) return;
        if (ZetPlayPlugin.INSTANCE != null && (ZetPlayPlugin.INSTANCE.isDownloading() || ZetPlayPlugin.INSTANCE.playQueue.getCurrent() == null)) return;
        List<LyricLine> lyrics = currentLyrics;

        if (!lyrics.isEmpty()) {
            long elapsed = getElapsedMs() + lyricShiftMs;
            String singerLine = formatLyricAt(lyrics, elapsed);
            String audienceLine = formatLyricAt(lyrics, Math.max(0, elapsed - maxOffsetMs));

            for (ServerPlayer p : singerPlayersMap.values()) {
                if (!singerLine.isEmpty() && !lyricsHidden.contains(p.getUUID())) {
                    p.sendSystemMessage(Component.literal(singerLine), true);
                }
            }

            ServerPlayer anySinger = singerPlayersMap.values().stream().findFirst().orElse(null);
            if (anySinger != null && anySinger.level().getServer() != null && !audienceLine.isEmpty()) {
                for (ServerPlayer p : anySinger.level().getServer().getPlayerList().getPlayers()) {
                    if (!singers.contains(p.getUUID()) && !lyricsHidden.contains(p.getUUID())) {
                        p.sendSystemMessage(Component.literal(audienceLine), true);
                    }
                }
            }
        }

        ServerPlayer anySinger = singerPlayersMap.values().stream().findFirst().orElse(null);
        if (anySinger != null && anySinger.level().getServer() != null) {
            String title = ZetPlayPlugin.INSTANCE != null && ZetPlayPlugin.INSTANCE.playQueue.getCurrent() != null
                    ? ZetPlayPlugin.INSTANCE.playQueue.getCurrent().title()
                    : (currentEntry != null ? currentEntry.query() : "");
            boolean paused = ZetPlayPlugin.INSTANCE != null && ZetPlayPlugin.INSTANCE.playQueue.isPaused();
            ZetPlayNetwork.broadcastState(anySinger.level().getServer(), title, paused, getElapsedMs(), lyricShiftMs, lyrics);
        }
    }

    private static String formatLyricAt(List<LyricLine> lyrics, long timeMs) {
        int idx = -1;
        for (int i = 0; i < lyrics.size(); i++) {
            if (lyrics.get(i).timeMs() <= timeMs) {
                idx = i;
            } else {
                break;
            }
        }
        if (idx < 0) return "";
        String current = lyrics.get(idx).text();
        String next = (idx + 1 < lyrics.size()) ? lyrics.get(idx + 1).text() : "";
        if (idx % 2 == 0) {
            return next.isEmpty() ? "§d♪ §f" + current : "§d♪ §f" + current + "  §8|  §7" + next;
        } else {
            return next.isEmpty() ? "§d♪ §f" + current : "§7" + next + "  §8|  §d♪ §f" + current;
        }
    }

    private static short[] generateClickFrame(int samples) {
        short[] frame = new short[samples];
        for (int i = 0; i < samples; i++) {
            double t = i / (double) ZetPlayAudio.getSampleRate();
            frame[i] = (short) (Math.sin(2.0 * Math.PI * 1000.0 * t) * 12000.0);
        }
        return frame;
    }

    private static class CalibrationSession {
        private final OpusDecoder decoder;
        private final List<Long> beatSentTimes = Collections.synchronizedList(new ArrayList<>());
        private final List<Integer> measuredOffsets = Collections.synchronizedList(new ArrayList<>());
        private volatile long lastPeakTime = 0;

        CalibrationSession(ServerPlayer player) {
            this.decoder = ZetPlayPlugin.INSTANCE != null && ZetPlayPlugin.INSTANCE.getApi() != null
                    ? ZetPlayPlugin.INSTANCE.getApi().createDecoder()
                    : null;
        }

        void recordBeatSent(long timeMs) {
            beatSentTimes.add(timeMs);
        }

        void onPacket(byte[] opusData, long arrivalMs) {
            if (decoder == null || beatSentTimes.isEmpty()) return;
            if (arrivalMs - lastPeakTime < 300) return;

            short[] pcm = decoder.decode(opusData);
            if (pcm == null || pcm.length == 0) return;

            double sumSq = 0;
            for (short s : pcm) sumSq += (double) s * s;
            double rms = Math.sqrt(sumSq / pcm.length);

            if (rms > 1500.0) {
                lastPeakTime = arrivalMs;
                long lastSent = beatSentTimes.get(beatSentTimes.size() - 1);
                int offset = (int) (arrivalMs - lastSent);
                if (offset >= 0 && offset <= 600) {
                    measuredOffsets.add(offset);
                }
            }
        }

        int finish() {
            if (measuredOffsets.isEmpty()) return -1;
            int sum = 0;
            for (int v : measuredOffsets) sum += v;
            return sum / measuredOffsets.size();
        }

        void close() {
            if (decoder != null) decoder.close();
        }
    }
}
