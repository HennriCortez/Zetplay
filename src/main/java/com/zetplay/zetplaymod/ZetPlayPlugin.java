package com.zetplay.zetplaymod;

import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.VolumeCategory;
import de.maxhenkel.voicechat.api.audiochannel.StaticAudioChannel;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import de.maxhenkel.voicechat.api.events.PlayerConnectedEvent;
import de.maxhenkel.voicechat.api.events.PlayerDisconnectedEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStoppedEvent;
import de.maxhenkel.voicechat.api.opus.OpusEncoder;
import de.maxhenkel.voicechat.api.opus.OpusEncoderMode;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.concurrent.Future;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;




import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;

public class ZetPlayPlugin implements VoicechatPlugin {

    // Stable UUID for the ZetPlay audio channel
    private static final UUID ZETPLAY_CHANNEL_ID =
            UUID.fromString("a1b2c3d4-e5f6-7890-abcd-ef1234567890");

    // ID of the volume-mixer category shown to players. Must be unique.
    private static final String ZETPLAY_CATEGORY_ID = "zetplay_music";

    // Singleton so ChatCommandListener can reach the queue
    static ZetPlayPlugin INSTANCE;

    private VoicechatApi api;
    private VoicechatServerApi serverApi;

    private StaticAudioChannel channel;
    private OpusEncoder encoder;

    // PCM frames waiting to be encoded and sent
    private final LinkedBlockingQueue<short[]> pcmQueue = new LinkedBlockingQueue<>(200);

    // Playback queue shared with ChatCommandListener
    final ZetPlayQueue playQueue = new ZetPlayQueue();

    private Thread sendThread;
    private Thread playThread;
    private record PreparedAudio(Path original, Path instrumental) {}

    private final java.util.concurrent.ExecutorService prepareExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "zetplay-prepare");
                t.setDaemon(true);
                return t;
            });
    private final java.util.Map<ZetPlayQueue.Track, Future<PreparedAudio>> preparedMap =
            new java.util.concurrent.ConcurrentHashMap<>();

    private volatile boolean running = false;
    private volatile boolean isDownloading = false;
    private volatile String activeTrackTitle = "";
    private volatile long activeDurationMs = 0;
    private volatile String preparingQuery = "";
    private volatile String preparingStatus = "";

    public String getPreparingQuery() { return preparingQuery; }
    public String getPreparingStatus() { return preparingStatus; }

    public static void updateQueueStatus(String query, String status) {
        if (INSTANCE == null) return;
        INSTANCE.preparingQuery = query;
        INSTANCE.preparingStatus = status;
    }

    public long getActiveDurationMs() {
        return activeDurationMs;
    }

    public boolean isDownloading() {
        return isDownloading;
    }

    public static void updateStatus(String status) {
        if (INSTANCE == null) return;
        net.minecraft.server.MinecraftServer srv = ZetPlayCommands.getServer();
        if (srv != null) {
            ZetPlayNetwork.broadcastState(srv, "§e[" + status + "] §f" + INSTANCE.activeTrackTitle,
                    false, 0, 0, java.util.Collections.emptyList());
        }
    }

    // AUDIORECOGNIZER
    private final ByteArrayOutputStream captureStream = new ByteArrayOutputStream();
    private volatile boolean isCapturing = false;
    private volatile int targetCaptureBytes = 0;
    private volatile Consumer<byte[]> captureCallback = null;

    public synchronized boolean captureAudio(int seconds, Consumer<byte[]> onComplete) {
    if (isCapturing) return false;
    captureStream.reset();
    targetCaptureBytes = seconds * ZetPlayConfig.get().sampleRate * 2;
    captureCallback = onComplete;
    isCapturing = true;
    return true;
}




    public VoicechatApi getApi() { return api; }
    public VoicechatServerApi getServerApi() { return serverApi; }
    public StaticAudioChannel getChannel() { return channel; }
    public OpusEncoder getEncoder() { return encoder; }

    public ZetPlayPlugin() {
        INSTANCE = this;
    }

    @Override
    public String getPluginId() {
        return ZetPlayMod.MOD_ID;
    }

    @Override
    public void initialize(VoicechatApi api) {
        this.api = api;
        ZetPlayMod.LOGGER.info("[ZetPlay] SVC plugin initialized.");
    }

    @Override
    public void registerEvents(EventRegistration reg) {
        reg.registerEvent(VoicechatServerStartedEvent.class,  this::onServerStarted);
        reg.registerEvent(VoicechatServerStoppedEvent.class,  this::onServerStopped);
        reg.registerEvent(PlayerConnectedEvent.class,         this::onPlayerConnected);
        reg.registerEvent(PlayerDisconnectedEvent.class,      this::onPlayerDisconnected);
        reg.registerEvent(MicrophonePacketEvent.class,        KaraokeManager::onMicrophonePacket);
    }

    // ── SVC events ────────────────────────────────────────────────────────────

    private void onServerStarted(VoicechatServerStartedEvent event) {
        serverApi = event.getVoicechat();
        encoder   = api.createEncoder(OpusEncoderMode.AUDIO);

        // Register a dedicated volume category so "ZetPlay" gets its own
        // slider in the client's voice chat volume mixer, instead of being
        // lumped in under the default/master volume.
        VolumeCategory zetplayCategory = serverApi.volumeCategoryBuilder()
                .setId(ZETPLAY_CATEGORY_ID)
                .setName("ZetPlay")
                .setDescription("Volume of music played via !play")
                .build();
        serverApi.registerVolumeCategory(zetplayCategory);

        // Create a static channel and put it in that category
        channel = serverApi.createStaticAudioChannel(ZETPLAY_CHANNEL_ID);

        if (channel == null) {
            ZetPlayMod.LOGGER.warn("[ZetPlay] Could not create static audio channel.");
            return;
        }

        channel.setCategory(ZETPLAY_CATEGORY_ID);
        KaraokeManager.init(serverApi, channel, ZETPLAY_CATEGORY_ID);

        ZetPlayMod.LOGGER.info("[ZetPlay] Static audio channel 'ZetPlay' created with volume category.");
        running = true;
        startSendThread();
        startPlayThread();
    }

    private void onServerStopped(VoicechatServerStoppedEvent event) {
        KaraokeManager.stopSession();
        running = false;
        playQueue.requestStop();
        if (sendThread  != null) sendThread.interrupt();
        if (playThread  != null) playThread.interrupt();
        if (encoder     != null) { encoder.close(); encoder = null; }
        channel   = null;
        serverApi = null;
    }

    private void onPlayerConnected(PlayerConnectedEvent event) {
        if (channel != null && !KaraokeManager.isSinger(event.getConnection().getPlayer().getUuid())) {
            channel.addTarget(event.getConnection());
        }
    }

    private void onPlayerDisconnected(PlayerDisconnectedEvent event) {
        // SVC removes the connection from channels automatically
    }

    // ── Audio send thread (encodes PCM → Opus → SVC channel) ─────────────────

private void startSendThread() {
    sendThread = new Thread(() -> {
        long nextDeadline = System.nanoTime();
        while (running) {
            try {
                short[] pcm = pcmQueue.poll(20, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (pcm == null) pcm = new short[ZetPlayAudio.getFrameSamples()];

                // ── CAPTURE TAP FOR AUDIO RECOGNITION ──────────────────────
                if (isCapturing) {
                    synchronized (captureStream) {
                        for (short sample : pcm) {
                            captureStream.write(sample & 0xFF);
                            captureStream.write((sample >> 8) & 0xFF);
                        }
                        if (captureStream.size() >= targetCaptureBytes) {
                            isCapturing = false;
                            byte[] rawPcm = captureStream.toByteArray();
                            Consumer<byte[]> cb = captureCallback;
                            if (cb != null) {
                                new Thread(() -> cb.accept(rawPcm)).start();
                            }
                        }
                    }
                }
                // ──────────────────────────────────────────────────────────

                if (encoder == null || channel == null) {
                    nextDeadline += 20 * 1_000_000L;
                    continue;
                }
                if (KaraokeManager.isActive()) {
                    pcm = KaraokeManager.processFrame(pcm);
                } else {
                    KaraokeManager.tickPlayLyrics(pcm, ZetPlayCommands.getServer());
                }
                byte[] opus = encoder.encode(pcm);
                if (opus != null && opus.length > 0) {
                    channel.send(opus);
                }
                nextDeadline += 20 * 1_000_000L;
                long sleepNanos = nextDeadline - System.nanoTime();
                if (sleepNanos > 0) TimeUnit.NANOSECONDS.sleep(sleepNanos);
                else nextDeadline = System.nanoTime();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (java.util.concurrent.CancellationException ce) {
                isDownloading = false;
                activeDurationMs = 0;
                ZetPlayMod.LOGGER.info("[ZetPlay] Skipped '{}' while preparing.", track.title());
            } catch (Exception e) {
                ZetPlayMod.LOGGER.error("[ZetPlay] Send thread error", e);
            }
        }
    }, "zetplay-send");
    sendThread.setDaemon(true);
    sendThread.start();
}

    // ── Play thread (dequeues tracks, streams PCM) ────────────────────────────

    private void startPlayThread() {
    playThread = new Thread(() -> {
        while (running) {
            ZetPlayQueue.Track track = playQueue.poll();
            if (track == null) {
                try { Thread.sleep(200); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt(); break;
                }
                continue;
            }

            playQueue.setCurrent(track);
            activeTrackTitle = track.title();
            playQueue.clearSkip();
            playQueue.clearStop();
            ZetPlayMod.LOGGER.info("[ZetPlay] Now playing: {}", track.title());
            if (!KaraokeManager.isActive() && KaraokeManager.isCurrentOrQueued(track.query())) {
                KaraokeManager.pollNext(serverApi);
            } else if (!KaraokeManager.isActive()) {
                String lyricsQuery = track.query().startsWith("http") ? track.title() : track.query();
                KaraokeManager.fetchLyricsForPlay(lyricsQuery);
            }

            try {
                isDownloading = true;
                net.minecraft.server.MinecraftServer srvNow = ZetPlayCommands.getServer();
                Future<PreparedAudio> prepFuture = preparedMap.remove(track);
                if (prepFuture == null) {
                    boolean isKaraoke = KaraokeManager.isCurrentOrQueued(track.query());
                    prepFuture = submitPrepare(track.query(), isKaraoke);
                }
                if (!prepFuture.isDone() && srvNow != null) {
                    ZetPlayNetwork.broadcastState(srvNow, "§e[Preparing...] §f" + track.title(), false, 0, 0, java.util.Collections.emptyList());
                }
                while (!prepFuture.isDone()) {
                    if (playQueue.isSkipRequested() || playQueue.isStopRequested()) {
                        prepFuture.cancel(true);
                        break;
                    }
                    Thread.sleep(100);
                }
                if (playQueue.isSkipRequested() || playQueue.isStopRequested()) {
                    throw new java.util.concurrent.CancellationException("Skipped while preparing");
                }
                PreparedAudio prep = prepFuture.get();
                Path downloaded = prep.original();
                Path instrumental = prep.instrumental();

                isDownloading = false;
                activeDurationMs = ZetPlayAudio.getWavDurationMs(downloaded);

                if (KaraokeManager.isActive()) {
                    KaraokeManager.setVocalsEnabled(false);
                    if (instrumental == null) {
                        if (srvNow != null) {
                            ZetPlayNetwork.broadcastState(srvNow, "§e[Removing Vocals...] §f" + track.title(), false, 0, 0, java.util.Collections.emptyList());
                        }
                        instrumental = ZetPlayAudio.separateInstrumental(downloaded, true);
                    }
                    for (int i = 3; i >= 1; i--) {
                        if (playQueue.isSkipRequested() || playQueue.isStopRequested()) break;
                        final int sec = i;
                        net.minecraft.server.MinecraftServer srv = ZetPlayCommands.getServer();
                        if (srv != null) {
                            for (net.minecraft.server.level.ServerPlayer p : srv.getPlayerList().getPlayers()) {
                                p.sendSystemMessage(net.minecraft.network.chat.Component.literal("§d[Karaoke] §f" + track.title() + " §estarting in " + sec + "..."), true);
                            }
                        }
                        Thread.sleep(1000);
                    }
                }

                try {
                    KaraokeManager.setElapsedMs(0);
                    long seekSec = 0;
                    while (running) {
                        Path activeFile = (KaraokeManager.isActive() && !KaraokeManager.isVocalsEnabled() && instrumental != null)
                                ? instrumental
                                : downloaded;
                        ZetPlayAudio.stream(activeFile, seekSec, playQueue, pcm -> pcmQueue.offer(pcm));
                        long nextSeek = playQueue.getAndClearSeekTarget();
                        if (nextSeek >= 0 && !playQueue.isStopRequested()) {
                            playQueue.clearSkip();
                            pcmQueue.clear();
                            seekSec = nextSeek;
                            KaraokeManager.setElapsedMs(seekSec * 1000L);
                        } else {
                            break;
                        }
                    }
                } finally {
                    activeDurationMs = 0;
                    playQueue.setCurrent(null);
                    pcmQueue.clear();
                    try { java.nio.file.Files.deleteIfExists(downloaded); } catch (Exception ignored) {}
                    if (instrumental != null) {
                        try { java.nio.file.Files.deleteIfExists(instrumental); } catch (Exception ignored) {}
                    }
                }

            } catch (java.util.concurrent.CancellationException ce) {
                isDownloading = false;
                activeDurationMs = 0;
                ZetPlayMod.LOGGER.info("[ZetPlay] Skipped '{}' while preparing.", track.title());
            } catch (Exception e) {
                isDownloading = false;
                activeDurationMs = 0;
                ZetPlayMod.LOGGER.error("[ZetPlay] Play error: {}", e.getMessage());
                net.minecraft.server.MinecraftServer srv = ZetPlayCommands.getServer();
                if (srv != null) {
                    srv.getPlayerList().broadcastSystemMessage(
                            net.minecraft.network.chat.Component.literal("§c[ZetPlay] Failed to play '" + track.title() + "': " + e.getMessage()), false);
                }
            }

            if (KaraokeManager.isActive() && !playQueue.isStopRequested()) {
                KaraokeManager.pollNext(serverApi);
            } else if (!KaraokeManager.isActive()) {
                KaraokeManager.clearPlayLyrics();
            }

            playQueue.setCurrent(null);
            if (playQueue.isStopRequested()) {
                preparedMap.values().forEach(f -> f.cancel(true));
                preparedMap.clear();
                playQueue.clear();
                playQueue.clearStop();
            }
            playQueue.clearSkip();
            playQueue.setPaused(false);
        }
    }, "zetplay-play");
    playThread.setDaemon(true);
    playThread.start();
}

    private Future<PreparedAudio> submitPrepare(String query, boolean isKaraoke) {
        return prepareExecutor.submit(() -> {
            preparingQuery = query;
            preparingStatus = "Queued";
            try {
                ZetPlayQueue.Track cur = playQueue.getCurrent();
                boolean isCurrent = cur != null && cur.query().equals(query);
                Path wav = ZetPlayAudio.downloadToTemp(query, isCurrent);
                Path inst = null;
                if (isKaraoke) {
                    cur = playQueue.getCurrent();
                    isCurrent = cur != null && cur.query().equals(query);
                    inst = ZetPlayAudio.separateInstrumental(wav, isCurrent);
                }
                return new PreparedAudio(wav, inst);
            } finally {
                if (query.equals(preparingQuery)) {
                    preparingQuery = "";
                    preparingStatus = "";
                }
            }
        });
    }

    // ── Public API for ChatCommandListener ────────────────────────────────────

    /** Enqueue a new track. Returns position in queue (1 = now playing next). */
    public int enqueue(String query, String resolvedTitle) {
        ZetPlayQueue.Track track = new ZetPlayQueue.Track(resolvedTitle, query);
        boolean isKaraoke = KaraokeManager.isCurrentOrQueued(query);
        preparedMap.put(track, submitPrepare(query, isKaraoke));
        playQueue.add(track);
        return playQueue.size();
    }

    /** Called by RadioStreamer to push PCM frames into the same audio channel. */
    public void sendFrame(short[] frame) {
        pcmQueue.offer(frame);
    }

}
