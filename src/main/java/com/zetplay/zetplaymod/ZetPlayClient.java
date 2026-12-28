package com.zetplay.zetplaymod;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.KeyMapping;
import org.lwjgl.glfw.GLFW;

public class ZetPlayClient implements ClientModInitializer {

    public static volatile ZetPlayNetwork.PlayerStatePayload latestState = null;

    private static KeyMapping openGuiKey;

    @Override
    public void onInitializeClient() {
        openGuiKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.zetplay.open_gui",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_Z,
                KeyMapping.Category.MISC
        ));

        ClientPlayNetworking.registerGlobalReceiver(ZetPlayNetwork.PlayerStatePayload.TYPE, (payload, context) -> {
            context.client().execute(() -> latestState = payload);
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (openGuiKey.consumeClick()) {
                if (client.screen == null) {
                    client.setScreen(new ZetPlayScreen());
                }
            }
        });
    }
}
