package dev.pathpilot.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;

public final class PathPilotClient implements ClientModInitializer {
    /** The running navigator, for the in-game tests. */
    static Navigator active;

    @Override
    public void onInitializeClient() {
        KeyMapping.Category category =
                KeyMapping.Category.register(Identifier.fromNamespaceAndPath("pathpilot", "main"));
        KeyMapping menu = KeyBindingHelper.registerKeyBinding(
                new KeyMapping("key.pathpilot.menu", InputConstants.Type.KEYSYM, InputConstants.KEY_B, category));
        KeyMapping stop = KeyBindingHelper.registerKeyBinding(
                new KeyMapping("key.pathpilot.stop", InputConstants.Type.KEYSYM, InputConstants.KEY_N, category));

        Navigator[] nav = new Navigator[1];
        Object[] world = new Object[1];
        // Home points are remembered per world, so they survive reconnecting.
        java.util.Map<String, dev.pathpilot.core.Pos> homes = new java.util.HashMap<>();
        String[] key = new String[1];
        HudRenderCallback.EVENT.register((graphics, delta) -> {
            if (nav[0] != null) nav[0].camera.frame();
        });
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (nav[0] == null) nav[0] = active = new Navigator();
            if (world[0] != mc.level) {
                nav[0].stop(null);
                if (key[0] != null) homes.put(key[0], nav[0].home);
                if (mc.level != null) {
                    String place = mc.getCurrentServer() != null ? mc.getCurrentServer().ip
                            : mc.getSingleplayerServer() != null
                                    ? mc.getSingleplayerServer().getWorldData().getLevelName() : "?";
                    key[0] = place + " " + mc.level.dimension();
                    nav[0].home = homes.get(key[0]);
                    nav[0].place = key[0];
                    nav[0].preview = null;
                    nav[0].supplyChests.clear();
                    nav[0].supplyChests.addAll(BuildStore.chests(key[0]));
                    nav[0].buildOrigin = nav[0].cornerA = nav[0].cornerB = null;
                } else {
                    key[0] = null;
                }
                world[0] = mc.level;
            }
            while (stop.consumeClick()) nav[0].halt("Stopped.");
            while (menu.consumeClick()) {
                if (mc.player != null && mc.screen == null) {
                    mc.setScreen(new PilotScreen(nav[0], mc.hitResult));
                }
            }
            nav[0].afk.tick();
            nav[0].tick();
        });
    }
}
