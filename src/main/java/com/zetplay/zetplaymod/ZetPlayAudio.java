package com.zetplay.zetplaymod;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

public class ZetPlayAudio {

    public static int getSampleRate() { return ZetPlayConfig.get().sampleRate; }
    public static int getFrameSamples() { return ZetPlayConfig.get().frameSamples; }
    public static int getFrameBytes() { return getFrameSamples() * 2; }
    private static final long FRAME_DURATION_MS = 20;

    public static long getWavDurationMs(Path wav) {
        try {
            var format = javax.sound.sampled.AudioSystem.getAudioFileFormat(wav.toFile());
            long frames = format.getFrameLength();
            float frameRate = format.getFormat().getFrameRate();
            if (frames > 0 && frameRate > 0) {
                return (long) ((frames / frameRate) * 1000.0);
            }
        } catch (Exception ignored) {
        }
        return 0;
    }

    public static String resolveTitle(String query) {
        String target = (query.startsWith("http://") || query.startsWith("https://")) ? query : "ytsearch1:" + query;
        try {
            Process p = BinaryManager.withPath(new ProcessBuilder(
                BinaryManager.getYtDlp(),
                "--no-playlist",
                "--get-title",
                target
            )).redirectErrorStream(false).start();

            try (var br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(p.getInputStream()))) {
                String line = br.readLine();
                p.waitFor();
                return (line != null && !line.isBlank()) ? line.trim() : query;
            }
        } catch (Exception e) {
            ZetPlayMod.LOGGER.warn("[ZetPlay] resolveTitle failed: {}", e.getMessage());
            return query;
        }
    }

    public static Path downloadToTemp(String query, boolean reportProgress) throws IOException, InterruptedException {
        Path tmpDir = Paths.get(System.getProperty("java.io.tmpdir"), "zetplay");
        Files.createDirectories(tmpDir);

        String baseName = "zetplay-" + UUID.randomUUID();
        Path outputTemplate = tmpDir.resolve(baseName + ".%(ext)s");

        Path result = tmpDir.resolve(baseName + ".wav");
        int maxAttempts = 6; // 1 initial + 5 retries
        String target = (query.startsWith("http://") || query.startsWith("https://")) ? query : "ytsearch1:" + query;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            Process ytdlp = BinaryManager.withPath(new ProcessBuilder(
                BinaryManager.getYtDlp(),
                "--newline",
                "--no-playlist",
                "--limit-rate", "2M",
                "--concurrent-fragments", "1",
                "-x",
                "--audio-format", "wav",
                "-o", outputTemplate.toString(),
                target
            )).redirectErrorStream(true).start();

            try (var br = new java.io.BufferedReader(new java.io.InputStreamReader(ytdlp.getInputStream()))) {
                String line;
                var pctPattern = java.util.regex.Pattern.compile("(\\d+(?:\\.\\d+)?)%");
                while ((line = br.readLine()) != null) {
                    if (Thread.currentThread().isInterrupted()) {
                        ytdlp.destroyForcibly();
                        throw new InterruptedException("Download cancelled");
                    }
                    var m = pctPattern.matcher(line);
                    if (m.find()) {
                        ZetPlayPlugin.updateQueueStatus(query, "DL " + m.group(1) + "%");
                        if (reportProgress) ZetPlayPlugin.updateStatus("Downloading " + m.group(1) + "%");
                    }
                }
            } catch (IOException e) {
                if (Thread.currentThread().isInterrupted()) {
                    ytdlp.destroyForcibly();
                    throw new InterruptedException("Download cancelled");
                }
                throw e;
            }

            boolean finished = ytdlp.waitFor(ZetPlayConfig.get().downloadTimeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                ytdlp.destroyForcibly();
                if (attempt == maxAttempts) throw new IOException("yt-dlp timed out downloading: " + query);
            } else if (ytdlp.exitValue() == 0 && Files.isRegularFile(result)) {
                return result;
            } else if (attempt == maxAttempts) {
                throw new IOException("yt-dlp exited " + ytdlp.exitValue() + " for: " + query);
            }

            ZetPlayMod.LOGGER.warn("[ZetPlay] yt-dlp attempt {}/{} failed for '{}', retrying in 2.5s...", attempt, maxAttempts, query);
            Thread.sleep(2500);
        }

        throw new IOException("Downloaded file missing after yt-dlp: " + result);
    }

    /**
     * Runs audio-separator to produce an Instrumental-only WAV if available.
     * Returns null if audio-separator is not installed or fails.
     */
    public static Path separateInstrumental(Path inputWav) {
        return separateInstrumental(inputWav, true);
    }

    public static Path separateInstrumental(Path inputWav, boolean reportProgress) {
        String sepCmd = BinaryManager.getAudioSeparator();
        if (sepCmd == null) return null;
        try {
            Path outDir = inputWav.getParent();
            String model = KaraokeManager.isKeepBackingVocals()
                    ? "UVR_MDXNET_KARA_2.onnx"
                    : "UVR-MDX-NET-Inst_HQ_5.onnx";
            Process p = BinaryManager.withPath(new ProcessBuilder(
                    sepCmd,
                    "-m", model,
                    "--single_stem", "Instrumental",
                    "--output_format", "WAV",
                    "--output_dir", outDir.toAbsolutePath().toString(),
                    inputWav.toAbsolutePath().toString()
            )).redirectErrorStream(true)
              .start();

            try (var br = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()))) {
                String line;
                var pctPattern = java.util.regex.Pattern.compile("(\\d+)%");
                while ((line = br.readLine()) != null) {
                    if (Thread.currentThread().isInterrupted()) {
                        p.destroyForcibly();
                        return null;
                    }
                    var m = pctPattern.matcher(line);
                    if (m.find()) {
                        if (ZetPlayPlugin.INSTANCE != null) {
                            ZetPlayPlugin.updateQueueStatus(ZetPlayPlugin.INSTANCE.getPreparingQuery(), "Vocal " + m.group(1) + "%");
                        }
                        if (reportProgress) ZetPlayPlugin.updateStatus("Removing Vocals " + m.group(1) + "%");
                    }
                }
            }

            if (!p.waitFor(180, TimeUnit.SECONDS) || p.exitValue() != 0) {
                p.destroyForcibly();
                return null;
            }
            String prefix = inputWav.getFileName().toString().replace(".wav", "").toLowerCase(java.util.Locale.ROOT);
            try (var stream = Files.list(outDir)) {
                Path found = stream
                        .filter(f -> {
                            String n = f.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
                            return n.startsWith(prefix) && n.contains("instrumental") && n.endsWith(".wav");
                        })
                        .findFirst()
                        .orElse(null);
                ZetPlayMod.LOGGER.info("[ZetPlay] audio-separator output: {}", found != null ? found.getFileName() : "NOT FOUND");
                return found;
            }
        } catch (Exception e) {
            ZetPlayMod.LOGGER.warn("[ZetPlay] audio-separator failed: {}", e.getMessage());
            return null;
        }
    }

    public static java.util.concurrent.Future<Path> prefetch(String query) {
        return prefetch(query, false, true);
    }

    public static java.util.concurrent.Future<Path> prefetch(String query, boolean separateVocals) {
        return prefetch(query, separateVocals, false);
    }

    public static java.util.concurrent.Future<Path> prefetch(String query, boolean separateVocals, boolean reportProgress) {
        return java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "zetplay-prefetch");
            t.setDaemon(true);
            return t;
        }).submit(() -> {
            Path wav = downloadToTemp(query, reportProgress);
            if (separateVocals) {
                Path inst = separateInstrumental(wav, reportProgress);
                if (inst != null) {
                    try { Files.deleteIfExists(wav); } catch (Exception ignored) {}
                    return inst;
                }
            }
            return wav;
        });
    }

    public static boolean stream(
            Path downloaded,
            ZetPlayQueue queue,
            Consumer<short[]> frameConsumer
    ) {
        return stream(downloaded, 0, queue, frameConsumer);
    }

    public static boolean stream(
            Path downloaded,
            long startSeconds,
            ZetPlayQueue queue,
            Consumer<short[]> frameConsumer
    ) {
        final short[] EOF_SENTINEL = new short[0];
        final BlockingQueue<short[]> frameBuffer = new ArrayBlockingQueue<>(300);
        Process ffmpeg = null;

        try {
            if (queue.isSkipRequested() || queue.isStopRequested()) return false;

            String afFilter = (KaraokeManager.isActive() && BinaryManager.getAudioSeparator() == null)
                    ? "pan=mono|c0=0.5*c0-0.5*c1"
                    : "pan=mono|c0=0.5*c0+0.5*c1";

            ffmpeg = BinaryManager.withPath(new ProcessBuilder(
                BinaryManager.getFfmpeg(), "-hide_banner", "-loglevel", "error",
                "-ss", String.valueOf(Math.max(0, startSeconds)),
                "-i", downloaded.toString(),
                "-vn",
                "-af", afFilter,
                "-f", "s16le",
                "-ar", String.valueOf(getSampleRate()),
                "pipe:1"
            )).redirectError(ProcessBuilder.Redirect.DISCARD).start();

            final InputStream pcmStream = ffmpeg.getInputStream();
            final Thread readerThread = new Thread(() -> {
                byte[] buf = new byte[getFrameBytes()];
                try {
                    while (true) {
                        int read = readFully(pcmStream, buf);
                        if (read <= 0) break;
                        if (read < getFrameBytes())
                            for (int i = read; i < getFrameBytes(); i++) buf[i] = 0;
                        short[] frame = new short[getFrameSamples()];
                        bytesToShorts(buf.clone(), frame);
                        frameBuffer.put(frame);
                        if (queue.isSkipRequested()) break;
                    }
                } catch (IOException | InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    try { frameBuffer.put(EOF_SENTINEL); } catch (InterruptedException ignored) {}
                }
            }, "zetplay-reader");
            readerThread.setDaemon(true);
            readerThread.start();

            long nextDeadline = System.nanoTime();
            while (true) {
                if (queue.isSkipRequested()) { readerThread.interrupt(); return false; }
                if (queue.isPaused()) {
                    while (queue.isPaused()) {
                        frameConsumer.accept(new short[getFrameSamples()]);
                        try { Thread.sleep(FRAME_DURATION_MS); }
                        catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
                        if (queue.isSkipRequested()) { readerThread.interrupt(); return false; }
                    }
                    nextDeadline = System.nanoTime();
                }
                short[] frame = frameBuffer.poll(500, TimeUnit.MILLISECONDS);
                if (frame == null) continue;
                if (frame == EOF_SENTINEL) break;
                frameConsumer.accept(frame);
                nextDeadline += FRAME_DURATION_MS * 1_000_000L;
                long sleepNanos = nextDeadline - System.nanoTime();
                if (sleepNanos > 0) TimeUnit.NANOSECONDS.sleep(sleepNanos);
                else nextDeadline = System.nanoTime();
            }

            readerThread.join(1000);
            return !queue.isSkipRequested();

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (IOException e) {
            ZetPlayMod.LOGGER.error("[ZetPlay] Stream error: {}", e.getMessage());
            return false;
        } finally {
            if (ffmpeg != null) ffmpeg.destroyForcibly();
        }
    }

    private static int readFully(InputStream in, byte[] buf) throws IOException {
        int total = 0;
        while (total < buf.length) {
            int n = in.read(buf, total, buf.length - total);
            if (n < 0) break;
            total += n;
        }
        return total;
    }

    private static void bytesToShorts(byte[] bytes, short[] output) {
        for (int i = 0; i < output.length; i++) {
            output[i] = (short) ((bytes[i * 2] & 0xFF) | (bytes[i * 2 + 1] << 8));
        }
    }
}