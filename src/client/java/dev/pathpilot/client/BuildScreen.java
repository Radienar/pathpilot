package dev.pathpilot.client;

import dev.pathpilot.core.Pos;
import dev.pathpilot.core.Schematic;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/** The Build tab: pick a schematic and where to put it, or select an area to clear. */
final class BuildScreen extends Screen {
    private final Navigator nav;
    private final HitResult hit;
    private final EditBox[] coords = new EditBox[3];
    private List<Path> files = List.of();
    private String message = "";

    BuildScreen(Navigator nav, HitResult hit) {
        super(Component.literal("PathPilot: Build"));
        this.nav = nav;
        this.hit = hit;
    }

    @Override
    protected void init() {
        int left = width / 2 - 102;
        int y = Math.max(2, height / 2 - 121);
        button("Navigate", left, y, 100, () -> minecraft.setScreen(new PilotScreen(nav, hit)));
        button("Build", left + 104, y, 100, () -> {}).active = false;
        y += 22;

        files = SchematicLoader.files();
        nav.buildFile = files.isEmpty() ? 0 : Math.floorMod(nav.buildFile, files.size());
        String name = files.isEmpty() ? "No files in 'schematics'" : files.get(nav.buildFile).getFileName().toString();
        button("<", left, y, 20, () -> pick(-1)).active = files.size() > 1;
        button(name.length() > 28 ? name.substring(0, 27) + "..." : name, left + 22, y, 160, () -> {
            message = "Folder: .minecraft/schematics";
            rebuildWidgets();
        });
        button(">", left + 184, y, 20, () -> pick(1)).active = files.size() > 1;
        y += 20;

        BlockPos here = minecraft.player.blockPosition();
        int[] start = nav.buildOrigin == null ? new int[] {here.getX(), here.getY(), here.getZ()}
                : new int[] {nav.buildOrigin.x(), nav.buildOrigin.y(), nav.buildOrigin.z()};
        String[] names = {"X", "Y", "Z"};
        for (int i = 0; i < 3; i++) {
            coords[i] = new EditBox(font, left + i * 69, y, 66, 19, Component.literal(names[i]));
            coords[i].setValue(Integer.toString(start[i]));
            addRenderableWidget(coords[i]);
        }
        y += 20;
        button("Put lowest corner where I stand", left, y, 204, () -> {
            nav.buildOrigin = new Pos(here.getX(), here.getY(), here.getZ());
            rebuildWidgets();
        });
        y += 20;
        button("Clear air inside: " + (nav.clearAir ? "ON" : "OFF"), left, y, 204, () -> {
            nav.clearAir = !nav.clearAir;
            rebuildWidgets();
        });
        y += 20;
        button("Start building", left, y, 204, this::build).active = !files.isEmpty();
        y += 24;
        button("Corner A" + mark(nav.cornerA), left, y, 100, () -> {
            nav.cornerA = pointed();
            rebuildWidgets();
        });
        button("Corner B" + mark(nav.cornerB), left + 104, y, 100, () -> {
            nav.cornerB = pointed();
            rebuildWidgets();
        });
        y += 20;
        button("Mine out A to B", left, y, 204, this::clear).active = nav.cornerA != null && nav.cornerB != null;
        y += 24;
        button("STOP", left, y, 204, () -> {
            nav.stop("Stopped.");
            minecraft.setScreen(null);
        });
        y += 20;
        button(message.isEmpty() ? nav.status() : message, left, y, 204, () -> {}).active = false;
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

    private void pick(int step) {
        nav.buildFile += step;
        message = "";
        rebuildWidgets();
    }

    private void build() {
        try {
            Pos origin = new Pos(Integer.parseInt(coords[0].getValue().trim()),
                    Integer.parseInt(coords[1].getValue().trim()), Integer.parseInt(coords[2].getValue().trim()));
            Schematic schematic = SchematicLoader.load(files.get(nav.buildFile));
            nav.buildOrigin = origin;
            nav.build(schematic, origin, nav.clearAir, false);
            minecraft.setScreen(null);
        } catch (Exception e) {
            // A bad file must never take the game down.
            message = "Can't load: " + e.getMessage();
            rebuildWidgets();
        }
    }

    private void clear() {
        Pos a = nav.cornerA, b = nav.cornerB;
        try {
            Schematic box = new Schematic(Math.abs(a.x() - b.x()) + 1, Math.abs(a.y() - b.y()) + 1,
                    Math.abs(a.z() - b.z()) + 1);
            nav.build(box, new Pos(Math.min(a.x(), b.x()), Math.min(a.y(), b.y()), Math.min(a.z(), b.z())),
                    true, true);
            minecraft.setScreen(null);
        } catch (IllegalArgumentException e) {
            message = "That area is too large";
            rebuildWidgets();
        }
    }

    private Button button(String text, int x, int y, int w, Runnable action) {
        return addRenderableWidget(Button.builder(Component.literal(text), b -> action.run()).bounds(x, y, w, 19).build());
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
