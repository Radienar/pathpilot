package dev.pathpilot.client;

import dev.pathpilot.core.Pos;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.Container;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/** The Area tab: mine out or copy a box, and mark the chests to restock from. */
final class AreaScreen extends Screen {
    private final Navigator nav;
    private final HitResult hit;
    private String message = "";

    AreaScreen(Navigator nav, HitResult hit) {
        super(Component.literal("PathPilot: Area"));
        this.nav = nav;
        this.hit = hit;
    }

    @Override
    protected void init() {
        int left = width / 2 - 102;
        int y = Math.max(2, height / 2 - 121);
        button("Navigate", left, y, 66, () -> minecraft.setScreen(new PilotScreen(nav, hit)));
        button("Build", left + 69, y, 66, () -> minecraft.setScreen(new BuildScreen(nav, hit)));
        button("Area", left + 138, y, 66, () -> {}).active = false;
        y += 22;
        button("Corner A" + mark(nav.cornerA), left, y, 204, () -> {
            nav.cornerA = pointed();
            rebuildWidgets();
        });
        y += 20;
        button("Corner B" + mark(nav.cornerB), left, y, 204, () -> {
            nav.cornerB = pointed();
            rebuildWidgets();
        });
        y += 20;
        boolean box = nav.cornerA != null && nav.cornerB != null;
        button("Mine out A to B", left, y, 204, () -> {
            String problem = nav.build(new BuildStore.Job(null, nav.cornerA, nav.cornerB, 0, false, true));
            if (problem == null) minecraft.setScreen(null);
            else show("That area is too large");
        }).active = box;
        y += 20;
        button("Save A to B as a schematic", left, y, 204, () -> {
            try {
                show("Saved " + SchematicLoader.save(nav.cornerA, nav.cornerB));
            } catch (Exception e) {
                show("Can't save: " + e.getMessage());
            }
        }).active = box;
        y += 28;
        button("Add supply chest (look at it)", left, y, 204, this::addChest);
        y += 20;
        button("Forget supply chests (" + nav.supplyChests.size() + ")", left, y, 204, () -> {
            nav.supplyChests.clear();
            BuildStore.saveChests(nav.place, nav.supplyChests);
            rebuildWidgets();
        }).active = !nav.supplyChests.isEmpty();
        y += 28;
        button("STOP", left, y, 204, () -> {
            nav.stop("Stopped.");
            minecraft.setScreen(null);
        });
        y += 20;
        button(message.isEmpty() ? nav.status() : message, left, y, 204, () -> {}).active = false;
    }

    private void addChest() {
        if (hit instanceof BlockHitResult b && hit.getType() == HitResult.Type.BLOCK
                && minecraft.level.getBlockEntity(b.getBlockPos()) instanceof Container) {
            BlockPos p = b.getBlockPos();
            Pos chest = new Pos(p.getX(), p.getY(), p.getZ());
            if (!nav.supplyChests.contains(chest)) nav.supplyChests.add(chest);
            BuildStore.saveChests(nav.place, nav.supplyChests);
            show("Chest added");
        } else {
            show("Look at a chest, then press B");
        }
    }

    private void show(String text) {
        message = text;
        rebuildWidgets();
    }

    private static String mark(Pos p) {
        return p == null ? " (set)" : ": " + p.x() + " " + p.y() + " " + p.z();
    }

    /** The block under the crosshair, or where the player stands. */
    private Pos pointed() {
        BlockPos p = hit instanceof BlockHitResult b && hit.getType() == HitResult.Type.BLOCK
                ? b.getBlockPos() : minecraft.player.blockPosition();
        return new Pos(p.getX(), p.getY(), p.getZ());
    }

    private Button button(String text, int x, int y, int w, Runnable action) {
        return addRenderableWidget(Button.builder(Component.literal(text), b -> action.run()).bounds(x, y, w, 19).build());
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
