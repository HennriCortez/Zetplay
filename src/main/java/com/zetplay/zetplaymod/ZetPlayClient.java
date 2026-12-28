package com.zetplay.zetplaymod;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.KeyMapping;

public class ZetPlayClient implements ClientModInitializer {

    public static volatile ZetPlayNetwork.PlayerStatePayload latestState = null;
    public static volatile ZetPlayNetwork.SearchResultsPayload latestSearch = null;

    private static KeyMapping openGuiKey;

    @Override
    public void onInitializeClient() {
        openGuiKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.zetplay.open_gui",
                InputConstants.KEY_Z,
                KeyMapping.Category.MISC
        ));

        ClientPlayNetworking.registerGlobalReceiver(ZetPlayNetwork.PlayerStatePayload.TYPE, (payload, context) -> {
            context.client().execute(() -> latestState = payload);
        });

        ClientPlayNetworking.registerGlobalReceiver(ZetPlayNetwork.SearchResultsPayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                latestSearch = payload;
                ZetPlayScreen.isSearching = false;
            });
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (openGuiKey.consumeClick()) {
                client.setScreenAndShow(new ZetPlayScreen());
            }
        });
    }
}
