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
    private final BlockPos looking;
    private final EditBox[] coords = new EditBox[3];

    PilotScreen(Navigator nav, HitResult hit) {
        super(Component.literal("PathPilot"));
        this.nav = nav;
        this.looking = hit instanceof BlockHitResult b && hit.getType() == HitResult.Type.BLOCK ? b.getBlockPos() : null;
    }

    @Override
    protected void init() {
        int left = width / 2 - 102;
        int y = Math.max(8, height / 2 - 124);

        label("PathPilot: " + nav.status(), left, y);
        y += 24;

        BlockPos here = minecraft.player.blockPosition();
        int[] start = {here.getX(), here.getY(), here.getZ()};
        String[] names = {"X", "Y", "Z"};
        for (int i = 0; i < 3; i++) {
            coords[i] = new EditBox(font, left + i * 69, y, 66, 20, Component.literal(names[i]));
            coords[i].setValue(Integer.toString(start[i]));
            addRenderableWidget(coords[i]);
        }
        y += 24;
        button("Go to these coordinates (X Y Z)", left, y, 204, this::goToTyped);
        y += 24;

        Block block = looking == null ? null : minecraft.level.getBlockState(looking).getBlock();
        button("Go to block I'm looking at", left, y, 204, () -> {
            nav.goTo(new Pos(looking.getX(), looking.getY(), looking.getZ()));
            close();
        }).active = looking != null;
        y += 24;
        String name = block == null ? "(look at one first)" : BuiltInRegistries.BLOCK.getKey(block).getPath();
        button("Mine: " + name, left, y, 204, () -> {
            nav.mine(block);
            close();
        }).active = block != null;
        y += 24;
        button("Choose a block to mine...", left, y, 204, () -> minecraft.setScreen(new BlockPickerScreen(nav, this)));
        y += 24;
        button("Follow nearest player", left, y, 204, () -> {
            nav.follow();
            close();
        });
        y += 24;
        button("Set home here", left, y, 100, () -> {
            nav.home = new Pos(here.getX(), here.getY(), here.getZ());
            rebuildWidgets();
        });
        button("Go home", left + 104, y, 100, () -> {
            nav.goTo(nav.home);
            close();
        }).active = nav.home != null;
        y += 24;
        button("Digging: " + (nav.allowDigging ? "ON" : "OFF"), left, y, 100, () -> {
            nav.allowDigging = !nav.allowDigging;
            rebuildWidgets();
        });
        button("Path dots: " + (nav.showPath ? "ON" : "OFF"), left + 104, y, 100, () -> {
            nav.showPath = !nav.showPath;
            rebuildWidgets();
        });
        y += 24;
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
            nav.stop("Stopped.");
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

    private void label(String text, int x, int y) {
        button(text, x, y, 204, () -> {}).active = false;
    }

    private Button button(String text, int x, int y, int w, Runnable action) {
        return addRenderableWidget(Button.builder(Component.literal(text), b -> action.run()).bounds(x, y, w, 20).build());
    }

    private void close() {
        minecraft.setScreen(null);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
