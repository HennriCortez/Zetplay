package com.zetplay.zetplaymod;

import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

public class ZetPlayGui {

    public static void open(ServerPlayer player) {
        player.openMenu(new SimpleMenuProvider(
                (syncId, inv, p) -> new ZetPlayChestMenu(syncId, inv),
                Component.literal("§d♪ ZetPlay Player")
        ));
    }

    private static ItemStack namedItem(Item item, String name) {
        ItemStack stack = new ItemStack(item);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(name));
        return stack;
    }

    private static class ZetPlayChestMenu extends ChestMenu {
        private final SimpleContainer guiInv;

        ZetPlayChestMenu(int syncId, Inventory playerInv) {
            this(syncId, playerInv, new SimpleContainer(27));
        }

        private ZetPlayChestMenu(int syncId, Inventory playerInv, SimpleContainer container) {
            super(MenuType.GENERIC_9x3, syncId, playerInv, container, 3);
            this.guiInv = container;
            refreshItems();
        }

        private void refreshItems() {
            for (int i = 0; i < 27; i++) {
                guiInv.setItem(i, namedItem(Items.GRAY_STAINED_GLASS_PANE, " "));
            }
            String title = ZetPlayPlugin.INSTANCE != null && ZetPlayPlugin.INSTANCE.playQueue.getCurrent() != null
                    ? ZetPlayPlugin.INSTANCE.playQueue.getCurrent().title()
                    : "Nothing playing";

            long totalSec = 240;
            // Row 1 (slots 0..8): Clickable progress bar
            for (int i = 0; i < 9; i++) {
                long targetSec = (i * totalSec) / 9;
                String timeLabel = String.format("%d:%02d", targetSec / 60, targetSec % 60);
                guiInv.setItem(i, namedItem(Items.LIME_STAINED_GLASS_PANE, "§aSeek to " + timeLabel));
            }

            // Row 2: Controls + Now Playing
            guiInv.setItem(10, namedItem(Items.CLOCK, "§e⏪ -5s Lyrics"));
            guiInv.setItem(12, namedItem(Items.ARROW, "§a⏮ Restart"));
            guiInv.setItem(13, namedItem(Items.JUKEBOX, "§d♪ §f" + title));
            guiInv.setItem(14, namedItem(Items.SPECTRAL_ARROW, "§b⏭ Skip"));
            guiInv.setItem(15, namedItem(Items.BARRIER, "§c⏹ Stop"));
            guiInv.setItem(16, namedItem(Items.CLOCK, "§e⏩ +5s Lyrics"));

            // Row 3: Lyrics Sync
            guiInv.setItem(22, namedItem(Items.NOTE_BLOCK, "§d[Sync Lyrics to Line #1]"));
        }

        @Override
        public void clicked(int slotId, int button, ClickType clickType, Player player) {
            if (slotId < 0 || slotId >= 27) return;
            ZetPlayPlugin plugin = ZetPlayPlugin.INSTANCE;
            if (slotId >= 0 && slotId < 9) {
                long targetSec = (slotId * 240L) / 9;
                if (plugin != null) plugin.playQueue.requestSeek(targetSec);
                player.sendSystemMessage(Component.literal(String.format("§a[ZetPlay] Seeked to %d:%02d", targetSec / 60, targetSec % 60)));
                refreshItems();
                return;
            }
            switch (slotId) {
                case 10 -> {
                    KaraokeManager.shiftLyrics(-5.0);
                    player.sendSystemMessage(Component.literal("§a[ZetPlay] Shifted lyrics -5s."));
                }
                case 12 -> {
                    if (plugin != null) plugin.playQueue.requestSeek(0);
                    player.sendSystemMessage(Component.literal("§a[ZetPlay] Restarted track."));
                }
                case 14 -> {
                    if (plugin != null) plugin.playQueue.requestSkip();
                    player.sendSystemMessage(Component.literal("§b[ZetPlay] Skipped track."));
                }
                case 15 -> {
                    if (plugin != null) plugin.playQueue.requestStop();
                    KaraokeManager.stopSession();
                    player.sendSystemMessage(Component.literal("§c[ZetPlay] Stopped playback."));
                }
                case 16 -> {
                    KaraokeManager.shiftLyrics(5.0);
                    player.sendSystemMessage(Component.literal("§a[ZetPlay] Shifted lyrics +5s."));
                }
                case 22 -> {
                    if (KaraokeManager.syncLyricsToFirstLine()) {
                        player.sendSystemMessage(Component.literal("§a[ZetPlay] Synced lyrics to line #1!"));
                    }
                }
            }
            refreshItems();
        }

        @Override
        public boolean stillValid(Player player) {
            return true;
        }
    }
}
