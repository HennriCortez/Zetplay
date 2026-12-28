package com.zetplay.zetplaymod;

import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.audiochannel.StaticAudioChannel;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import de.maxhenkel.voicechat.api.opus.OpusDecoder;
import de.maxhenkel.voicechat.api.opus.OpusEncoder;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;

public class KaraokeManager {

    private static final int DEFAULT_JITTER_MS = 60;
    private static final int FRAME_MS = 20;
    private static final UUID SINGER_CHANNEL_ID = UUID.fromString("b2c3d4e5-f6a7-8901-bcde-f12345678901");

    private static final Map<UUID, Integer> calibratedOffsets = new ConcurrentHashMap<>();
    private static final Map<UUID, CalibrationSession> calibrations = new ConcurrentHashMap<>();

    public record KaraokeEntry(String query, List<ServerPlayer> singers) {
        public String singerNames() {
            return singers.stream().map(p -> p.getName().getString()).reduce((a, b) -> a + " & " + b).orElse("Unknown");
        }
    }

    private static volatile boolean active = false;
    private static volatile KaraokeEntry currentEntry = null;
    private static final Queue<KaraokeEntry> karaokeQueue = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private static final Set<UUID> singers = ConcurrentHashMap.newKeySet();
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
        singerEncoder = serverApi.createEncoder();
        singerChannel = serverApi.createStaticAudioChannel(SINGER_CHANNEL_ID);
        if (singerChannel != null) {
            singerChannel.setCategory(categoryId);
        }
    }

    public static KaraokeEntry getCurrentEntry() {
        return currentEntry;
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
        if (!active && currentEntry == null) {
            currentEntry = entry;
            startSession(serverApi, singerPlayers);
            return true;
        }
        karaokeQueue.offer(entry);
        return false;
    }

    public static KaraokeEntry pollNext(VoicechatServerApi serverApi) {
        KaraokeEntry next = karaokeQueue.poll();
        if (next != null) {
            currentEntry = next;
            startSession(serverApi, next.singers());
            return next;
        }
        stopSession();
        return null;
    }

    public static boolean isActive() {
        return active;
    }

    public static boolean isSinger(UUID uuid) {
        return active && singers.contains(uuid);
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
        active = true;
    }

    public static void stopSession() {
        active = false;
        currentEntry = null;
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
        if (singerChannel != null && singerEncoder != null) {
            singerChannel.send(singerEncoder.encode(musicFrame));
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
