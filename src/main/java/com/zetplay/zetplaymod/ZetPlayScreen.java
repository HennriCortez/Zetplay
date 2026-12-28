package com.zetplay.zetplaymod;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;

public class ZetPlayScreen extends Screen {

    private int scrollOffset = 0;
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

        // Top-Left bottom bar: Skip & Stop next to progress bar
        int barY = topY + topH - 24;
        this.addRenderableWidget(Button.builder(Component.literal("⏭"), b ->
                sendAction("SKIP", 0)).bounds(pad + leftW - 44, barY, 20, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal("⏹"), b ->
                sendAction("STOP", 0)).bounds(pad + leftW - 22, barY, 20, 18).build());

        // Top-Right Panel: Karaoke & Sync Settings
        this.addRenderableWidget(Button.builder(Component.literal("⏪ -5s Lyrics"), b ->
                sendAction("SHIFT_LYRIC", -5000)).bounds(rightX + 8, topY + 24, rightW - 16, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal("⏩ +5s Lyrics"), b ->
                sendAction("SHIFT_LYRIC", 5000)).bounds(rightX + 8, topY + 48, rightW - 16, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal("Sync Line #1"), b ->
                sendAction("SEEK_LYRIC", 1)).bounds(rightX + 8, topY + 72, rightW - 16, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal("Toggle Lyrics"), b ->
                sendAction("TOGGLE_LYRICS", 0)).bounds(rightX + 8, topY + 96, rightW - 16, 20).build());

        // Bottom Panel: Search Bar + Search / Play / Karaoke
        int searchY = this.height - 96;
        int searchW = this.width - pad * 2 - 154;
        this.searchBox = new EditBox(this.font, pad + 6, searchY, searchW, 20, Component.literal("Search song..."));
        this.searchBox.setMaxLength(120);
        this.addRenderableWidget(this.searchBox);

        this.addRenderableWidget(Button.builder(Component.literal("🔍"), b -> {
            String q = this.searchBox.getValue().trim();
            if (!q.isEmpty()) sendAction("SEARCH_QUERY:" + q, 0);
        }).bounds(pad + searchW + 10, searchY, 26, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("▶ Play"), b -> {
            String q = this.searchBox.getValue().trim();
            if (!q.isEmpty()) sendAction("PLAY_QUERY:" + q, 0);
        }).bounds(pad + searchW + 40, searchY, 50, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("🎤"), b -> {
            String q = this.searchBox.getValue().trim();
            if (!q.isEmpty()) sendAction("KARAOKE_QUERY:" + q, 0);
        }).bounds(pad + searchW + 94, searchY, 48, 20).build());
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

        g.text(this.font, "§7Lyrics & Preview", pad + 8, topY + 6, 0xFFAAAAAA);
        g.text(this.font, "§7Karaoke Settings", rightX + 8, topY + 6, 0xFFAAAAAA);
        g.text(this.font, "§7Search & Suggestions", pad + 8, this.height - 106, 0xFFAAAAAA);

        ZetPlayNetwork.PlayerStatePayload state = ZetPlayClient.latestState;
        String title = (state != null && !state.title().isEmpty()) ? state.title() : "Nothing playing";
        g.text(this.font, "§f" + title, pad + 8, topY + 18, 0xFFFFFFFF);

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
        if (state != null && !state.lyricTimes().isEmpty()) {
            totalSec = Math.max(60, state.lyricTimes().get(state.lyricTimes().size() - 1) / 1000 + 10);
        }
        int barX = pad + 8;
        int barY = topY + topH - 18;
        int barW = leftW - 60;
        g.fill(barX, barY, barX + barW, barY + 6, 0xFF444444);
        double ratio = Math.min(1.0, Math.max(0.0, (double) sec / totalSec));
        g.fill(barX, barY, barX + (int) (barW * ratio), barY + 6, 0xFF1DB954);
        String timeStr = String.format("%d:%02d / %d:%02d", sec / 60, sec % 60, totalSec / 60, totalSec % 60);
        g.centeredText(this.font, "§f" + timeStr, barX + barW / 2, barY - 10, 0xFFFFFFFF);

        // Search result cards in bottom panel
        ZetPlayNetwork.SearchResultsPayload search = ZetPlayClient.latestSearch;
        if (search != null && !search.titles().isEmpty()) {
            int cardsY = this.height - 70;
            int cardCount = Math.min(5, search.titles().size());
            int cardW = (this.width - pad * 2 - 12 - (cardCount - 1) * 4) / cardCount;
            for (int i = 0; i < cardCount; i++) {
                int cxCard = pad + 6 + i * (cardW + 4);
                g.fill(cxCard, cardsY, cxCard + cardW, cardsY + 52, 0xCC222222);
                String t = search.titles().get(i);
                if (t.length() > 16) t = t.substring(0, 15) + "…";
                g.text(this.font, "§f" + t, cxCard + 4, cardsY + 6, 0xFFFFFFFF);
                g.text(this.font, "§7" + search.durations().get(i), cxCard + 4, cardsY + 22, 0xFFAAAAAA);
                g.text(this.font, "§a▶ Click to play", cxCard + 4, cardsY + 38, 0xFF55FF55);
            }
        }
    }

    @Override
    public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) return true;
        ZetPlayNetwork.PlayerStatePayload state = ZetPlayClient.latestState;
        if (state == null) return false;

        int pad = 16;
        int rightW = 140;
        int leftW = this.width - pad * 3 - rightW;
        int topY = 24;
        int topH = this.height - 142;
        double mouseX = event.x();
        double mouseY = event.y();

        // Click on search result card
        ZetPlayNetwork.SearchResultsPayload search = ZetPlayClient.latestSearch;
        if (search != null && !search.titles().isEmpty()) {
            int cardsY = this.height - 70;
            int cardCount = Math.min(5, search.titles().size());
            int cardW = (this.width - pad * 2 - 12 - (cardCount - 1) * 4) / cardCount;
            if (mouseY >= cardsY && mouseY <= cardsY + 52) {
                for (int i = 0; i < cardCount; i++) {
                    int cxCard = pad + 6 + i * (cardW + 4);
                    if (mouseX >= cxCard && mouseX <= cxCard + cardW) {
                        sendAction("PLAY_QUERY:" + search.titles().get(i), 0);
                        return true;
                    }
                }
            }
        }

        // Click on progress bar to seek backtrack
        int barX = pad + 8;
        int barY = topY + topH - 22;
        int barW = leftW - 60;
        if (mouseX >= barX && mouseX <= barX + barW && mouseY >= barY && mouseY <= barY + 14) {
            long totalSec = 240;
            if (!state.lyricTimes().isEmpty()) {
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
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        scrollOffset = Math.max(0, scrollOffset - (int) Math.signum(verticalAmount) * 2);
        return true;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
