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
import net.minecraft.world.phys.HitResult;

/** The Build tab: pick a schematic, place and turn it, check it, and build it. */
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
        button("Navigate", left, y, 66, () -> minecraft.setScreen(new PilotScreen(nav, hit)));
        button("Build", left + 69, y, 66, () -> {}).active = false;
        button("Area", left + 138, y, 66, () -> minecraft.setScreen(new AreaScreen(nav, hit)));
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
        if (nav.buildOrigin == null) nav.buildOrigin = new Pos(here.getX(), here.getY(), here.getZ());
        int[] start = {nav.buildOrigin.x(), nav.buildOrigin.y(), nav.buildOrigin.z()};
        String[] names = {"X", "Y", "Z"};
        for (int i = 0; i < 3; i++) {
            coords[i] = new EditBox(font, left + i * 69, y, 66, 19, Component.literal(names[i]));
            coords[i].setValue(Integer.toString(start[i]));
            addRenderableWidget(coords[i]);
        }
        y += 20;
        for (int i = 0; i < 6; i++) {
            int axis = i / 2, by = i % 2 == 0 ? -1 : 1;
            button(names[axis] + (by < 0 ? "-1" : "+1"), left + i * 34, y, 34, () -> nudge(axis, by));
        }
        y += 20;
        button("Put lowest corner where I stand", left, y, 204, () -> {
            nav.buildOrigin = new Pos(here.getX(), here.getY(), here.getZ());
            changed();
        });
        y += 20;
        button("Turn: " + nav.turns * 90 + "\u00b0", left, y, 100, () -> {
            keep();
            nav.turns = (nav.turns + 1) % 4;
            changed();
        });
        button("Mirror: " + (nav.mirror ? "ON" : "OFF"), left + 104, y, 100, () -> {
            keep();
            nav.mirror = !nav.mirror;
            changed();
        });
        y += 20;
        button("Clear air inside: " + (nav.clearAir ? "ON" : "OFF"), left, y, 204, () -> {
            keep();
            nav.clearAir = !nav.clearAir;
            changed();
        });
        y += 20;
        button("Preview: " + (nav.preview != null ? "ON" : "OFF"), left, y, 100, () -> {
            keep();
            if (nav.preview != null) {
                nav.preview = null;
                rebuildWidgets();
            } else {
                preview();
            }
        }).active = !files.isEmpty();
        button("Materials", left + 104, y, 100, this::materials).active = !files.isEmpty();
        y += 20;
        button("Start building", left, y, 100, this::build).active = !files.isEmpty();
        BuildStore.Job last = BuildStore.job(nav.place);
        button("Resume last", left + 104, y, 100, () -> run(last)).active = last != null;
        y += 20;
        button("STOP", left, y, 204, () -> {
            nav.stop("Stopped.");
            minecraft.setScreen(null);
        });
        y += 20;
        String status = !message.isEmpty() ? message : nav.preview != null && !nav.running()
                ? nav.preview.summary() : nav.status();
        button(status, left, y, 204, this::rebuildWidgets);
    }

    /** Remember typed coordinates before the widgets are rebuilt. */
    private boolean keep() {
        try {
            nav.buildOrigin = new Pos(Integer.parseInt(coords[0].getValue().trim()),
                    Integer.parseInt(coords[1].getValue().trim()), Integer.parseInt(coords[2].getValue().trim()));
            return true;
        } catch (NumberFormatException e) {
            message = "Coordinates must be whole numbers";
            return false;
        }
    }

    private void nudge(int axis, int by) {
        if (keep()) {
            Pos o = nav.buildOrigin;
            nav.buildOrigin = o.add(axis == 0 ? by : 0, axis == 1 ? by : 0, axis == 2 ? by : 0);
        }
        changed();
    }

    /** The placement moved: an open preview follows it. */
    private void changed() {
        if (nav.preview != null) preview();
        else rebuildWidgets();
    }

    private Schematic selected() throws java.io.IOException {
        return SchematicLoader.load(files.get(nav.buildFile)).transformed(nav.turns, nav.mirror);
    }

    private void preview() {
        try {
            nav.preview = new Preview(selected(), nav.buildOrigin, nav.clearAir, nav.turns, nav.mirror);
            message = "";
        } catch (Exception e) {
            nav.preview = null;
            message = "Can't load: " + e.getMessage();
        }
        rebuildWidgets();
    }

    private void materials() {
        try {
            if (keep()) {
                minecraft.setScreen(new MaterialsScreen(this,
                        MaterialsScreen.count(selected(), nav.buildOrigin, nav.turns, nav.mirror)));
                return;
            }
        } catch (Exception e) {
            message = "Can't load: " + e.getMessage();
        }
        rebuildWidgets();
    }

    private void pick(int step) {
        keep();
        nav.buildFile += step;
        message = "";
        nav.preview = null;
        rebuildWidgets();
    }

    private void build() {
        if (!keep()) {
            rebuildWidgets();
            return;
        }
        run(new BuildStore.Job(files.get(nav.buildFile).getFileName().toString(), nav.buildOrigin, null,
                nav.turns, nav.mirror, nav.clearAir));
    }

    private void run(BuildStore.Job job) {
        String problem = nav.build(job);
        if (problem == null) {
            minecraft.setScreen(null);
        } else {
            message = problem;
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
