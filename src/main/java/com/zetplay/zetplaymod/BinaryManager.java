package com.zetplay.zetplaymod;

import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public class BinaryManager {

    private static final Path BIN_DIR = FabricLoader.getInstance()
            .getConfigDir()
            .resolve("zetplay")
            .resolve("bin");

    private static final boolean IS_WINDOWS = System.getProperty("os.name", "")
            .toLowerCase(Locale.ROOT).contains("win");
    private static final boolean IS_MAC = System.getProperty("os.name", "")
            .toLowerCase(Locale.ROOT).contains("mac");
    private static final boolean IS_ARM64 = System.getProperty("os.arch", "")
            .toLowerCase(Locale.ROOT).matches(".*(aarch64|arm64).*");

    private static volatile String ytdlpCmd = null;
    private static volatile String ffmpegCmd = null;
    private static volatile CompletableFuture<Void> initFuture = null;

    public static void init() {
        initFuture = CompletableFuture.runAsync(() -> {
            ytdlpCmd = resolveOrDownload("yt-dlp", true);
            ffmpegCmd = resolveOrDownload("ffmpeg", false);
        }, r -> {
            Thread t = new Thread(r, "zetplay-binary-setup");
            t.setDaemon(true);
            t.start();
        });
    }

    public static String getYtDlp() {
        awaitInit();
        return ytdlpCmd != null ? ytdlpCmd : "yt-dlp";
    }

    public static String getFfmpeg() {
        awaitInit();
        return ffmpegCmd != null ? ffmpegCmd : "ffmpeg";
    }

    public static String getAudioSeparator() {
        if (isOnSystemPath("audio-separator")) return "audio-separator";
        Path localBin = BIN_DIR.resolve(IS_WINDOWS ? "audio-separator.exe" : "audio-separator");
        if (Files.isRegularFile(localBin)) return localBin.toAbsolutePath().toString();
        String home = System.getProperty("user.home", "");
        if (!home.isEmpty()) {
            Path pipxBin = Path.of(home, ".local", "bin", "audio-separator");
            if (Files.isRegularFile(pipxBin)) return pipxBin.toAbsolutePath().toString();
            Path venvBin = Path.of(home, ".local", "share", "pipx", "venvs", "audio-separator", "bin", "audio-separator");
            if (Files.isRegularFile(venvBin)) return venvBin.toAbsolutePath().toString();
        }
        return null;
    }

    /**
     * Ensures the local bin directory is on the subprocess PATH so yt-dlp can
     * automatically locate ffmpeg even when neither is on the system PATH.
     */
    public static ProcessBuilder withPath(ProcessBuilder pb) {
        String pathEnv = pb.environment().getOrDefault("PATH", "");
        String binStr = BIN_DIR.toAbsolutePath().toString();
        String sep = IS_WINDOWS ? ";" : ":";
        if (!pathEnv.contains(binStr)) {
            pb.environment().put("PATH", binStr + (pathEnv.isEmpty() ? "" : sep + pathEnv));
        }
        return pb;
    }

    private static void awaitInit() {
        if (initFuture != null && !initFuture.isDone()) {
            try {
                initFuture.join();
            } catch (Exception ignored) {
            }
        }
    }

    private static String resolveOrDownload(String name, boolean isYtDlp) {
        if (isOnSystemPath(name)) {
            ZetPlayMod.LOGGER.info("[ZetPlay] Found {} on system PATH.", name);
            return name;
        }

        String exeName = IS_WINDOWS ? name + ".exe" : name;
        Path localBin = BIN_DIR.resolve(exeName);
        if (Files.isRegularFile(localBin)) {
            makeExecutable(localBin);
            ZetPlayMod.LOGGER.info("[ZetPlay] Using local {} at {}", name, localBin);
            return localBin.toAbsolutePath().toString();
        }

        try {
            Files.createDirectories(BIN_DIR);
            if (isYtDlp) {
                downloadYtDlp(localBin);
            } else {
                downloadFfmpeg(localBin);
            }
            if (Files.isRegularFile(localBin)) {
                makeExecutable(localBin);
                ZetPlayMod.LOGGER.info("[ZetPlay] Downloaded {} to {}", name, localBin);
                return localBin.toAbsolutePath().toString();
            }
        } catch (Exception e) {
            ZetPlayMod.LOGGER.error("[ZetPlay] Failed to download {}: {}", name, e.getMessage());
        }

        return name;
    }

    private static boolean isOnSystemPath(String cmd) {
        try {
            Process p = new ProcessBuilder(cmd, cmd.equals("ffmpeg") ? "-version" : "--version")
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            return p.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static void downloadYtDlp(Path target) throws IOException, InterruptedException {
        String url;
        if (IS_WINDOWS) {
            url = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp.exe";
        } else if (IS_MAC) {
            url = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_macos";
        } else if (IS_ARM64) {
            url = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_linux_aarch64";
        } else {
            url = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_linux";
        }
        ZetPlayMod.LOGGER.info("[ZetPlay] Downloading yt-dlp from {}", url);
        downloadFile(url, target);
    }

    private static void downloadFfmpeg(Path target) throws IOException, InterruptedException {
        if (IS_WINDOWS) {
            String url = "https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-win64-gpl.zip";
            ZetPlayMod.LOGGER.info("[ZetPlay] Downloading ffmpeg from {}", url);
            Path tmpZip = Files.createTempFile("zetplay-ffmpeg-", ".zip");
            try {
                downloadFile(url, tmpZip);
                try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(tmpZip))) {
                    ZipEntry entry;
                    while ((entry = zis.getNextEntry()) != null) {
                        if (!entry.isDirectory() && entry.getName().endsWith("/bin/ffmpeg.exe")) {
                            Files.copy(zis, target, StandardCopyOption.REPLACE_EXISTING);
                            break;
                        }
                    }
                }
            } finally {
                Files.deleteIfExists(tmpZip);
            }
        } else if (!IS_MAC) {
            String arch = IS_ARM64 ? "linuxarm64" : "linux64";
            String url = "https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-" + arch + "-gpl.tar.xz";
            ZetPlayMod.LOGGER.info("[ZetPlay] Downloading ffmpeg from {}", url);
            Path tmpTar = Files.createTempFile("zetplay-ffmpeg-", ".tar.xz");
            try {
                downloadFile(url, tmpTar);
                Process p = new ProcessBuilder(
                        "tar", "-xf", tmpTar.toAbsolutePath().toString(),
                        "--wildcards", "--strip-components=2",
                        "-C", BIN_DIR.toAbsolutePath().toString(),
                        "*/bin/ffmpeg"
                ).redirectErrorStream(true).start();
                if (p.waitFor() != 0) {
                    throw new IOException("tar exited with " + p.exitValue());
                }
            } finally {
                Files.deleteIfExists(tmpTar);
            }
        } else {
            ZetPlayMod.LOGGER.warn("[ZetPlay] Auto-download of ffmpeg is not supported on macOS; please install via Homebrew.");
        }
    }

    private static void downloadFile(String url, Path target) throws IOException, InterruptedException {
        HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.ALWAYS)
                .connectTimeout(Duration.ofSeconds(15))
                .build();
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMinutes(5))
                .GET()
                .build();
        HttpResponse<InputStream> resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
        if (resp.statusCode() != 200) {
            throw new IOException("HTTP " + resp.statusCode() + " for " + url);
        }
        try (InputStream in = resp.body()) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void makeExecutable(Path path) {
        if (!IS_WINDOWS) {
            path.toFile().setExecutable(true, false);
        }
    }
}
