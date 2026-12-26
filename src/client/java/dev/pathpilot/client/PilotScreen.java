package dev.pathpilot.client;

import dev.pathpilot.core.Pos;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/** The control menu. Everything is done with buttons; no commands. */
final class PilotScreen extends Screen {
    private final Navigator nav;
    private final HitResult hit;
    private final BlockPos looking;
    private final EditBox[] coords = new EditBox[3];

    PilotScreen(Navigator nav, HitResult hit) {
        super(Component.literal("PathPilot"));
        this.nav = nav;
        this.hit = hit;
        this.looking = hit instanceof BlockHitResult b && hit.getType() == HitResult.Type.BLOCK ? b.getBlockPos() : null;
    }

    @Override
    protected void init() {
        int left = width / 2 - 102;
        int y = Math.max(2, height / 2 - 121);

        button("Navigate", left, y, 100, () -> {}).active = false;
        button("Build", left + 104, y, 100, () -> minecraft.setScreen(new BuildScreen(nav, hit)));
        y += 20;

        BlockPos here = minecraft.player.blockPosition();
        int[] start = {here.getX(), here.getY(), here.getZ()};
        String[] names = {"X", "Y", "Z"};
        for (int i = 0; i < 3; i++) {
            coords[i] = new EditBox(font, left + i * 69, y, 66, 20, Component.literal(names[i]));
            coords[i].setValue(Integer.toString(start[i]));
            addRenderableWidget(coords[i]);
        }
        y += 20;
        button("Go to these coordinates (X Y Z)", left, y, 204, this::goToTyped);
        y += 20;

        Block block = looking == null ? null : minecraft.level.getBlockState(looking).getBlock();
        button("Go to block I'm looking at", left, y, 204, () -> {
            nav.goTo(new Pos(looking.getX(), looking.getY(), looking.getZ()));
            close();
        }).active = looking != null;
        y += 20;
        String name = block == null ? "(look at one first)" : BuiltInRegistries.BLOCK.getKey(block).getPath();
        button("Mine: " + name, left, y, 204, () -> {
            nav.mine(block);
            close();
        }).active = block != null;
        y += 20;
        button("Choose a block to mine...", left, y, 204, () -> minecraft.setScreen(new BlockPickerScreen(nav, this)));
        y += 20;
        button("Follow nearest player", left, y, 204, () -> {
            nav.follow();
            close();
        });
        y += 20;
        button("Set home here", left, y, 100, () -> {
            nav.home = new Pos(here.getX(), here.getY(), here.getZ());
            rebuildWidgets();
        });
        button("Go home", left + 104, y, 100, () -> {
            nav.goTo(nav.home);
            close();
        }).active = nav.home != null;
        y += 20;
        button("Digging: " + (nav.allowDigging ? "ON" : "OFF"), left, y, 100, () -> {
            nav.allowDigging = !nav.allowDigging;
            rebuildWidgets();
        });
        button("Path line: " + (nav.showPath ? "ON" : "OFF"), left + 104, y, 100, () -> {
            nav.showPath = !nav.showPath;
            rebuildWidgets();
        });
        y += 20;
        button("Building: " + (nav.allowBuilding ? "ON" : "OFF"), left, y, 100, () -> {
            nav.allowBuilding = !nav.allowBuilding;
            rebuildWidgets();
        });
        button("Auto eat: " + (nav.autoEat ? "ON" : "OFF"), left + 104, y, 100, () -> {
            nav.autoEat = !nav.autoEat;
            rebuildWidgets();
        });
        y += 20;
        button("Drop junk: " + (nav.dropJunk ? "ON" : "OFF"), left, y, 100, () -> {
            nav.dropJunk = !nav.dropJunk;
            rebuildWidgets();
        });
        button("AFK mode: " + (nav.afk.enabled ? "ON" : "OFF"), left + 104, y, 100, () -> {
            nav.afk.enabled = !nav.afk.enabled;
            rebuildWidgets();
        });
        y += 20;
        String range = nav.range == 0 ? "loaded only" : nav.range + " chunks";
        button("Range: " + range, left, y, 126, () -> {
            int next = 0;
            for (int i = 0; i < Navigator.RANGES.length; i++) {
                if (Navigator.RANGES[i] == nav.range) next = (i + 1) % Navigator.RANGES.length;
            }
            nav.range = Navigator.RANGES[next];
            rebuildWidgets();
        });
        button("STOP", left + 130, y, 74, () -> {
            nav.halt("Stopped.");
            close();
        });
    }

    private void goToTyped() {
        try {
            nav.goTo(new Pos(Integer.parseInt(coords[0].getValue().trim()),
                    Integer.parseInt(coords[1].getValue().trim()),
                    Integer.parseInt(coords[2].getValue().trim())));
            close();
        } catch (NumberFormatException e) {
            for (EditBox box : coords) {
                if (!box.getValue().trim().matches("-?\\d{1,8}")) box.setValue("");
            }
        }
    }

    private Button button(String text, int x, int y, int w, Runnable action) {
        return addRenderableWidget(Button.builder(Component.literal(text), b -> action.run()).bounds(x, y, w, 19).build());
    }

    private void close() {
        minecraft.setScreen(null);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
