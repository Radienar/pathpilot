package dev.pathpilot.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;

public final class PathPilotClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        KeyMapping.Category category =
                KeyMapping.Category.register(Identifier.fromNamespaceAndPath("pathpilot", "main"));
        KeyMapping menu = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.pathpilot.menu", InputConstants.Type.KEYBOARD, InputConstants.KEY_B, category));
        KeyMapping stop = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.pathpilot.stop", InputConstants.Type.KEYBOARD, InputConstants.KEY_N, category));

        Navigator[] nav = new Navigator[1];
        Object[] world = new Object[1];
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (nav[0] == null) nav[0] = new Navigator();
            if (world[0] != mc.level) {
                nav[0].stop(null);
                nav[0].home = null; // coordinates don't carry between worlds
                world[0] = mc.level;
            }
            while (stop.consumeClick()) nav[0].stop("Stopped.");
            while (menu.consumeClick()) {
                if (mc.player != null && mc.gui.screen() == null) {
                    mc.gui.setScreen(new PilotScreen(nav[0], mc.hitResult));
                }
            }
            nav[0].tick();
        });
    }
}
