package com.zetplay.zetplaymod;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;

public class ZetPlayScreen extends Screen {

    private int scrollOffset = 0;

    public ZetPlayScreen() {
        super(Component.literal("ZetPlay Player"));
    }

    @Override
    protected void init() {
        int cx = this.width / 2;
        int btnY = 64;

        // Controls: ⏪ -5s | ⏭ Skip | ⏹ Stop | ⏩ +5s
        this.addRenderableWidget(Button.builder(Component.literal("⏪ -5s"), b ->
                sendAction("SHIFT_LYRIC", -5000)).bounds(cx - 130, btnY, 60, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("⏭ Skip"), b ->
                sendAction("SKIP", 0)).bounds(cx - 65, btnY, 60, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("⏹ Stop"), b ->
                sendAction("STOP", 0)).bounds(cx + 5, btnY, 60, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("⏩ +5s"), b ->
                sendAction("SHIFT_LYRIC", 5000)).bounds(cx + 70, btnY, 60, 20).build());
    }

    private void sendAction(String action, int arg) {
        if (ClientPlayNetworking.canSend(ZetPlayNetwork.PlayerActionPayload.TYPE)) {
            ClientPlayNetworking.send(new ZetPlayNetwork.PlayerActionPayload(action, arg));
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
        this.extractBackground(g, mouseX, mouseY, delta);
        super.extractRenderState(g, mouseX, mouseY, delta);

        int cx = this.width / 2;
        ZetPlayNetwork.PlayerStatePayload state = ZetPlayClient.latestState;

        String title = (state != null && !state.title().isEmpty()) ? state.title() : "Nothing playing";
        g.centeredText(this.font, "§d♪ ZetPlay §f- " + title, cx, 22, 0xFFFFFF);

        if (state != null) {
            long sec = Math.max(0, state.elapsedMs() / 1000);
            String timeStr = String.format("%d:%02d  (Lyric shift: %.1fs)", sec / 60, sec % 60, state.lyricShiftMs() / 1000.0);
            g.centeredText(this.font, "§7" + timeStr, cx, 36, 0xAAAAAA);

            // Spotify-style clickable progress bar (assumes 4:00 max or last lyric timestamp)
            long totalSec = 240;
            if (!state.lyricTimes().isEmpty()) {
                totalSec = Math.max(60, state.lyricTimes().get(state.lyricTimes().size() - 1) / 1000 + 10);
            }
            int barW = 260;
            int barX = cx - barW / 2;
            int barY = 50;
            g.fill(barX, barY, barX + barW, barY + 6, 0xFF444444);
            double ratio = Math.min(1.0, Math.max(0.0, (double) sec / totalSec));
            g.fill(barX, barY, barX + (int) (barW * ratio), barY + 6, 0xFF1DB954);

            // Lyrics panel
            int listTop = 98;
            int listBottom = this.height - 20;
            g.fill(cx - 160, listTop, cx + 160, listBottom, 0x80000000);

            List<String> texts = state.lyricTexts();
            List<Long> times = state.lyricTimes();
            if (texts.isEmpty()) {
                g.centeredText(this.font, "§7No synced lyrics loaded", cx, listTop + 20, 0x888888);
            } else {
                long effectiveMs = state.elapsedMs() + state.lyricShiftMs();
                int currentIdx = -1;
                for (int i = 0; i < times.size(); i++) {
                    if (times.get(i) <= effectiveMs) currentIdx = i;
                    else break;
                }

                int maxRows = (listBottom - listTop - 10) / 14;
                int start = Math.max(0, Math.min(scrollOffset, Math.max(0, texts.size() - maxRows)));
                for (int i = start; i < Math.min(texts.size(), start + maxRows); i++) {
                    int y = listTop + 6 + (i - start) * 14;
                    boolean isCurrent = (i == currentIdx);
                    String line = (isCurrent ? "§d▶ §f" : "§7  ") + texts.get(i);
                    g.text(this.font, line, cx - 150, y, isCurrent ? 0xFFFFFF : 0xAAAAAA);
                }
            }
        }
    }

    @Override
    public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) return true;
        ZetPlayNetwork.PlayerStatePayload state = ZetPlayClient.latestState;
        if (state == null || state.lyricTexts().isEmpty()) return false;

        int cx = this.width / 2;
        double mouseX = event.x();
        double mouseY = event.y();

        // Click on progress bar to seek backtrack
        int barW = 260;
        int barX = cx - barW / 2;
        int barY = 48;
        if (mouseX >= barX && mouseX <= barX + barW && mouseY >= barY && mouseY <= barY + 10) {
            long totalSec = 240;
            if (!state.lyricTimes().isEmpty()) {
                totalSec = Math.max(60, state.lyricTimes().get(state.lyricTimes().size() - 1) / 1000 + 10);
            }
            double ratio = (mouseX - barX) / barW;
            int targetSec = (int) Math.round(ratio * totalSec);
            sendAction("SEEK_TRACK", targetSec);
            return true;
        }

        int listTop = 98;
        int listBottom = this.height - 20;

        if (mouseX >= cx - 160 && mouseX <= cx + 160 && mouseY >= listTop && mouseY <= listBottom) {
            int maxRows = (listBottom - listTop - 10) / 14;
            int start = Math.max(0, Math.min(scrollOffset, Math.max(0, state.lyricTexts().size() - maxRows)));
            int clickedRow = (int) ((mouseY - (listTop + 6)) / 14);
            int idx = start + clickedRow;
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
