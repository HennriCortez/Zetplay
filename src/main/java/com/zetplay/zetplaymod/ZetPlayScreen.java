package com.zetplay.zetplaymod;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class ZetPlayScreen extends Screen {

    public static volatile boolean isSearching = false;
    private static final Map<String, Identifier> thumbnailCache = new ConcurrentHashMap<>();
    private static final Set<String> thumbnailLoading = ConcurrentHashMap.newKeySet();
    private int scrollOffset = 0;
    private boolean autoScrollLyrics = true;
    private String lastTitle = "";
    private EditBox searchBox;

    public ZetPlayScreen() {
        super(Component.literal("ZetPlay"));
    }

    @Override
    protected void init() {
        int pad = 16;
        int rightW = 140;
        int leftW = this.width - pad * 3 - rightW;
        int rightX = pad * 2 + leftW;
        int topY = 24;
        int topH = this.height - 142;

        // Top-Left bottom bar: Pause/Resume, Vocals, Skip & Stop next to progress bar
        int barY = topY + topH - 24;
        this.addRenderableWidget(Button.builder(Component.literal("⏯"), b ->
                sendAction("PAUSE_RESUME", 0)).bounds(pad + leftW - 92, barY, 20, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal("🎤"), b ->
                sendAction("TOGGLE_VOCALS", 0)).bounds(pad + leftW - 70, barY, 20, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal("⏭"), b ->
                sendAction("SKIP", 0)).bounds(pad + leftW - 48, barY, 20, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal("⏹"), b ->
                sendAction("STOP", 0)).bounds(pad + leftW - 26, barY, 20, 18).build());

        // Bottom Panel: Search Bar + Clear / Search / Play / Karaoke
        int searchY = this.height - 96;
        int searchW = this.width - pad * 2 - 178;
        this.searchBox = new EditBox(this.font, pad + 6, searchY, searchW, 20, Component.literal("Search song..."));
        this.searchBox.setMaxLength(120);
        this.addRenderableWidget(this.searchBox);
        this.setInitialFocus(this.searchBox);

        this.addRenderableWidget(Button.builder(Component.literal("✕"), b -> {
            this.searchBox.setValue("");
            ZetPlayClient.latestSearch = null;
            isSearching = false;
        }).bounds(pad + searchW + 10, searchY, 20, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("🔍"), b -> {
            String q = this.searchBox.getValue().trim();
            if (!q.isEmpty()) {
                isSearching = true;
                sendAction("SEARCH_QUERY:" + q, 0);
            }
        }).bounds(pad + searchW + 34, searchY, 26, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("▶ Play"), b -> {
            String q = this.searchBox.getValue().trim();
            if (!q.isEmpty()) sendAction("PLAY_QUERY:" + q, 0);
        }).bounds(pad + searchW + 64, searchY, 50, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("🎤"), b -> {
            String q = this.searchBox.getValue().trim();
            if (!q.isEmpty()) sendAction("KARAOKE_QUERY:" + q, 0);
        }).bounds(pad + searchW + 118, searchY, 48, 20).build());
    }

    private void sendAction(String action, int arg) {
        if (ClientPlayNetworking.canSend(ZetPlayNetwork.PlayerActionPayload.TYPE)) {
            ClientPlayNetworking.send(new ZetPlayNetwork.PlayerActionPayload(action, arg));
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
        super.extractRenderState(g, mouseX, mouseY, delta);

        int pad = 16;
        int rightW = 140;
        int leftW = this.width - pad * 3 - rightW;
        int rightX = pad * 2 + leftW;
        int topY = 24;
        int topH = this.height - 142;

        // Header
        g.text(this.font, "§d♪ ZetPlay §7Player & Karaoke", pad, 8, 0xFFFFFFFF);

        // Panel backgrounds (Dream Displays style)
        g.fill(pad, topY, pad + leftW, topY + topH, 0xB0121212);
        g.fill(rightX, topY, rightX + rightW, topY + topH, 0xB0121212);
        g.fill(pad, this.height - 110, this.width - pad, this.height - 12, 0xB0121212);

        g.text(this.font, "§7Now Playing" + (!autoScrollLyrics ? "  §e[Re-center]" : ""), pad + 8, topY + 6, 0xFFAAAAAA);
        g.text(this.font, "§7Queue", rightX + 8, topY + 6, 0xFFAAAAAA);
        g.text(this.font, "§7Search & Suggestions", pad + 8, this.height - 106, 0xFFAAAAAA);

        ZetPlayNetwork.PlayerStatePayload state = ZetPlayClient.latestState;
        String rawTitle = (state != null && !state.title().isEmpty()) ? state.title() : "Nothing playing";
        String prefix = (state != null && state.paused() ? "§e[PAUSED] §f" : "§f");
        String clippedTitle = this.font.plainSubstrByWidth(rawTitle, leftW - 24);
        if (clippedTitle.length() < rawTitle.length()) clippedTitle += "…";
        if (!rawTitle.equals(lastTitle)) {
            lastTitle = rawTitle;
            autoScrollLyrics = true;
            scrollOffset = 0;
        }
        g.text(this.font, prefix + clippedTitle, pad + 8, topY + 18, 0xFFFFFFFF);

        // Queue list inside Top-Right Panel
        if (state == null || state.queueItems().isEmpty()) {
            g.text(this.font, "§7Queue is empty", rightX + 8, topY + 22, 0xFF888888);
        } else {
            int maxQ = Math.max(1, (topH - 28) / 13);
            for (int i = 0; i < Math.min(state.queueItems().size(), maxQ); i++) {
                String q = state.queueItems().get(i);
                String shortQ = this.font.plainSubstrByWidth(q, rightW - 28);
                if (shortQ.length() < q.length()) shortQ += "…";
                g.text(this.font, "§f" + (i + 1) + ". " + shortQ, rightX + 8, topY + 22 + i * 13, 0xFFFFFFFF);
            }
            if (mouseX >= rightX && mouseX <= rightX + rightW && mouseY >= topY + 22) {
                int hoveredQ = (mouseY - (topY + 22)) / 13;
                if (hoveredQ >= 0 && hoveredQ < Math.min(state.queueItems().size(), maxQ)) {
                    String fullQ = state.queueItems().get(hoveredQ);
                    int tw = this.font.width(fullQ) + 8;
                    int tx = Math.min(mouseX, this.width - tw - 4);
                    g.fill(tx, mouseY - 16, tx + tw, mouseY - 2, 0xE0000000);
                    g.text(this.font, "§f" + fullQ, tx + 4, mouseY - 13, 0xFFFFFFFF);
                }
            }
        }

        // Lyrics list inside Top-Left Panel
        int listTop = topY + 32;
        int listBottom = topY + topH - 30;
        if (state == null || state.lyricTexts().isEmpty()) {
            g.centeredText(this.font, "§7No synced lyrics loaded", pad + leftW / 2, listTop + 20, 0xFF888888);
        } else {
            List<String> texts = state.lyricTexts();
            List<Long> times = state.lyricTimes();
            long effectiveMs = state.elapsedMs() + state.lyricShiftMs();
            int currentIdx = -1;
            for (int i = 0; i < times.size(); i++) {
                if (times.get(i) <= effectiveMs) currentIdx = i;
                else break;
            }
            int maxRows = Math.max(1, (listBottom - listTop) / 13);
            if (autoScrollLyrics && currentIdx >= 0) {
                scrollOffset = Math.max(0, Math.min(currentIdx - maxRows / 2, Math.max(0, texts.size() - maxRows)));
            }
            int start = Math.max(0, Math.min(scrollOffset, Math.max(0, texts.size() - maxRows)));
            for (int i = start; i < Math.min(texts.size(), start + maxRows); i++) {
                int y = listTop + (i - start) * 13;
                boolean isCurrent = (i == currentIdx);
                g.text(this.font, (isCurrent ? "§d▶ §f" : "§7  ") + texts.get(i), pad + 8, y, isCurrent ? 0xFFFFFFFF : 0xFFAAAAAA);
            }
        }

        // Progress bar at bottom of Top-Left Panel
        long sec = state != null ? Math.max(0, state.elapsedMs() / 1000) : 0;
        long totalSec = 240;
        if (state != null && state.durationMs() > 0) {
            totalSec = Math.max(1, state.durationMs() / 1000);
        } else if (state != null && !state.lyricTimes().isEmpty()) {
            totalSec = Math.max(60, state.lyricTimes().get(state.lyricTimes().size() - 1) / 1000 + 10);
        }
        int barX = pad + 8;
        int barY = topY + topH - 18;
        int barW = leftW - 106;
        g.fill(barX, barY, barX + barW, barY + 6, 0xFF444444);
        double ratio = Math.min(1.0, Math.max(0.0, (double) sec / totalSec));
        int fillW = (int) (barW * ratio);
        g.fill(barX, barY, barX + fillW, barY + 6, 0xFF1DB954);
        g.fill(barX + fillW - 2, barY - 2, barX + fillW + 2, barY + 8, 0xFFFFFFFF);

        String timeStr = String.format("%d:%02d / %d:%02d", sec / 60, sec % 60, totalSec / 60, totalSec % 60);
        if (mouseX >= barX && mouseX <= barX + barW && mouseY >= barY - 4 && mouseY <= barY + 10) {
            long hoverSec = Math.round(((double) (mouseX - barX) / barW) * totalSec);
            timeStr = String.format("§eSeek %d:%02d §7/ %d:%02d", hoverSec / 60, hoverSec % 60, totalSec / 60, totalSec % 60);
        }
        g.centeredText(this.font, "§f" + timeStr, barX + barW / 2, barY - 11, 0xFFFFFFFF);

        // Hover tooltip for icon buttons (⏯, 🎤, ⏭, ⏹)
        int btnY = topY + topH - 24;
        if (mouseY >= btnY && mouseY <= btnY + 18) {
            String tip = null;
            if (mouseX >= pad + leftW - 92 && mouseX <= pad + leftW - 72) tip = "Pause / Resume";
            else if (mouseX >= pad + leftW - 70 && mouseX <= pad + leftW - 50) tip = "Toggle Vocals";
            else if (mouseX >= pad + leftW - 48 && mouseX <= pad + leftW - 28) tip = "Skip";
            else if (mouseX >= pad + leftW - 26 && mouseX <= pad + leftW - 6) tip = "Stop";
            if (tip != null) {
                int tw = this.font.width(tip) + 8;
                int tx = Math.min(mouseX, this.width - tw - 4);
                g.fill(tx, btnY - 16, tx + tw, btnY - 2, 0xE0000000);
                g.text(this.font, "§f" + tip, tx + 4, btnY - 13, 0xFFFFFFFF);
            }
        }

        // Search result cards in bottom panel
        if (isSearching) {
            g.centeredText(this.font, "§eSearching YouTube...", this.width / 2, this.height - 50, 0xFFFFFF55);
        } else {
            ZetPlayNetwork.SearchResultsPayload search = ZetPlayClient.latestSearch;
            if (search != null && search.titles().isEmpty()) {
                g.centeredText(this.font, "§cNo results found", this.width / 2, this.height - 50, 0xFFFF5555);
            } else if (search != null && !search.titles().isEmpty()) {
                int cardsY = this.height - 70;
                int cardCount = Math.min(5, search.titles().size());
                int cardW = (this.width - pad * 2 - 12 - (cardCount - 1) * 4) / cardCount;
                for (int i = 0; i < cardCount; i++) {
                    int cxCard = pad + 6 + i * (cardW + 4);
                    boolean hovered = mouseX >= cxCard && mouseX <= cxCard + cardW && mouseY >= cardsY && mouseY <= cardsY + 52;
                    g.fill(cxCard, cardsY, cxCard + cardW, cardsY + 52, hovered ? 0xCC333333 : 0xCC222222);

                    String thumbUrl = i < search.urls().size() ? search.urls().get(i) : "";
                    Identifier texId = getOrLoadThumbnail(thumbUrl);
                    if (texId != null) {
                        g.blit(RenderPipelines.GUI_TEXTURED, texId, cxCard + 4, cardsY + 4, 0, 0, cardW - 8, 24, cardW - 8, 24);
                    }

                    String t = search.titles().get(i);
                    if (t.length() > 16) t = t.substring(0, 15) + "…";
                    g.text(this.font, "§f" + t, cxCard + 4, cardsY + 30, 0xFFFFFFFF);
                    boolean hoverKaraoke = hovered && mouseX >= cxCard + cardW - 22;
                    g.text(this.font, (hovered && !hoverKaraoke ? "§a§l" : "§a") + "▶ Play", cxCard + 4, cardsY + 41, 0xFF55FF55);
                    g.text(this.font, (hoverKaraoke ? "§d§l" : "§d") + "🎤", cxCard + cardW - 16, cardsY + 41, 0xFFFF55FF);
                }
                for (int i = 0; i < cardCount; i++) {
                    int cxCard = pad + 6 + i * (cardW + 4);
                    if (mouseX >= cxCard && mouseX <= cxCard + cardW && mouseY >= cardsY && mouseY <= cardsY + 52) {
                        String fullTitle = search.titles().get(i) + (search.durations().get(i).isEmpty() ? "" : " (" + search.durations().get(i) + ")");
                        int tw = this.font.width(fullTitle) + 8;
                        int tx = Math.min(mouseX, this.width - tw - 4);
                        g.fill(tx, cardsY - 16, tx + tw, cardsY - 2, 0xE0000000);
                        g.text(this.font, "§f" + fullTitle, tx + 4, cardsY - 13, 0xFFFFFFFF);
                        break;
                    }
                }
            }
        }
    }

    @Override
    public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) return true;

        int pad = 16;
        int rightW = 140;
        int leftW = this.width - pad * 3 - rightW;
        int topY = 24;
        int topH = this.height - 142;
        double mouseX = event.x();
        double mouseY = event.y();

        // Click on search result card (works even when nothing is playing yet)
        ZetPlayNetwork.SearchResultsPayload search = ZetPlayClient.latestSearch;
        if (!isSearching && search != null && !search.titles().isEmpty()) {
            int cardsY = this.height - 70;
            int cardCount = Math.min(5, search.titles().size());
            int cardW = (this.width - pad * 2 - 12 - (cardCount - 1) * 4) / cardCount;
            if (mouseY >= cardsY && mouseY <= cardsY + 52) {
                for (int i = 0; i < cardCount; i++) {
                    int cxCard = pad + 6 + i * (cardW + 4);
                    if (mouseX >= cxCard && mouseX <= cxCard + cardW) {
                        boolean isKaraoke = mouseX >= cxCard + cardW - 22;
                        String target = search.titles().get(i);
                        if (i < search.urls().size()) {
                            String thumb = search.urls().get(i);
                            int vi = thumb.indexOf("/vi/");
                            int mq = thumb.indexOf("/mqdefault.jpg");
                            if (vi >= 0 && mq > vi + 4) {
                                target = "https://www.youtube.com/watch?v=" + thumb.substring(vi + 4, mq);
                            }
                        }
                        sendAction((isKaraoke ? "KARAOKE_QUERY:" : "PLAY_QUERY:") + target, 0);
                        return true;
                    }
                }
            }
        }

        ZetPlayNetwork.PlayerStatePayload state = ZetPlayClient.latestState;
        if (state == null) return false;

        // Click [Re-center] in header to re-enable auto-scroll
        if (!autoScrollLyrics && mouseX >= pad + 70 && mouseX <= pad + 150 && mouseY >= topY && mouseY <= topY + 16) {
            autoScrollLyrics = true;
            return true;
        }

        // Click on progress bar to seek backtrack
        int barX = pad + 8;
        int barY = topY + topH - 22;
        int barW = leftW - 106;
        if (mouseX >= barX && mouseX <= barX + barW && mouseY >= barY && mouseY <= barY + 14) {
            long totalSec = 240;
            if (state.durationMs() > 0) {
                totalSec = Math.max(1, state.durationMs() / 1000);
            } else if (!state.lyricTimes().isEmpty()) {
                totalSec = Math.max(60, state.lyricTimes().get(state.lyricTimes().size() - 1) / 1000 + 10);
            }
            double ratio = (mouseX - barX) / barW;
            sendAction("SEEK_TRACK", (int) Math.round(ratio * totalSec));
            return true;
        }

        // Click on lyric line to sync
        int listTop = topY + 32;
        int listBottom = topY + topH - 30;
        if (!state.lyricTexts().isEmpty() && mouseX >= pad && mouseX <= pad + leftW && mouseY >= listTop && mouseY <= listBottom) {
            int maxRows = Math.max(1, (listBottom - listTop) / 13);
            int start = Math.max(0, Math.min(scrollOffset, Math.max(0, state.lyricTexts().size() - maxRows)));
            int idx = start + (int) ((mouseY - listTop) / 13);
            if (idx >= 0 && idx < state.lyricTexts().size()) {
                sendAction("SEEK_LYRIC", idx + 1);
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean keyPressed(net.minecraft.client.input.KeyEvent event) {
        if (this.searchBox != null && this.searchBox.isFocused()
                && (event.key() == InputConstants.KEY_RETURN || event.key() == InputConstants.KEY_NUMPADENTER)) {
            String q = this.searchBox.getValue().trim();
            if (!q.isEmpty()) {
                isSearching = true;
                sendAction("SEARCH_QUERY:" + q, 0);
            }
            return true;
        }
        if ((this.searchBox == null || !this.searchBox.isFocused()) && event.key() == InputConstants.KEY_Z) {
            this.onClose();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        autoScrollLyrics = false;
        scrollOffset = Math.max(0, scrollOffset - (int) Math.signum(verticalAmount) * 2);
        return true;
    }

    private static Identifier getOrLoadThumbnail(String url) {
        if (url == null || url.isEmpty()) return null;
        Identifier existing = thumbnailCache.get(url);
        if (existing != null) return existing;
        if (thumbnailLoading.add(url)) {
            Thread t = new Thread(() -> {
                try {
                    HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
                    HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).GET().build();
                    HttpResponse<InputStream> resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
                    if (resp.statusCode() == 200) {
                        BufferedImage bi = ImageIO.read(resp.body());
                        if (bi != null) {
                            int w = bi.getWidth();
                            int h = bi.getHeight();
                            NativeImage img = new NativeImage(w, h, false);
                            for (int y = 0; y < h; y++) {
                                for (int x = 0; x < w; x++) {
                                    img.setPixel(x, y, bi.getRGB(x, y));
                                }
                            }
                            Identifier id = Identifier.fromNamespaceAndPath(ZetPlayMod.MOD_ID, "thumb_" + Math.abs(url.hashCode()));
                            Minecraft.getInstance().execute(() -> {
                                Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(() -> "zetplay_thumb", img));
                                thumbnailCache.put(url, id);
                            });
                        }
                    }
                } catch (Exception ignored) {
                }
            }, "zetplay-thumb");
            t.setDaemon(true);
            t.start();
        }
        return null;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
