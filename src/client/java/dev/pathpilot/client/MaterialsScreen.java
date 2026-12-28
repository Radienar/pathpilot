package dev.pathpilot.client;

import dev.pathpilot.core.Pos;
import dev.pathpilot.core.Schematic;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

/** What the build still needs against what is carried, the biggest shortage first. */
final class MaterialsScreen extends Screen {
    record Line(String name, int need, int have) {}

    private static final int ROWS = 9;

    private final Screen back;
    private final List<Line> lines;
    private int page;

    MaterialsScreen(Screen back, List<Line> lines) {
        super(Component.literal("PathPilot: Materials"));
        this.back = back;
        this.lines = lines;
    }

    static List<Line> count(Schematic schematic, Pos origin, int turns, boolean mirror) {
        var mc = net.minecraft.client.Minecraft.getInstance();
        Builder.Blueprint print = Builder.Blueprint.read(schematic, turns, mirror);
        Map<Item, Integer> need = new HashMap<>();
        for (int i = 0; i < print.wanted().length; i++) {
            BlockState want = print.wanted()[i];
            if (want == null) continue;
            BlockPos p = new BlockPos(origin.x() + i % schematic.width,
                    origin.y() + i / (schematic.width * schematic.length),
                    origin.z() + (i / schematic.width) % schematic.length);
            if (!Builder.matches(mc.level.getBlockState(p), want)) {
                need.merge(want.getBlock().asItem(), 1, Integer::sum);
            }
        }
        List<Line> lines = new ArrayList<>();
        need.forEach((item, n) -> {
            int have = 0;
            for (ItemStack stack : mc.player.getInventory().getNonEquipmentItems()) {
                if (stack.is(item)) have += stack.getCount();
            }
            lines.add(new Line(BuiltInRegistries.ITEM.getKey(item).getPath(), n, have));
        });
        lines.sort(Comparator.comparingInt((Line l) -> l.have() - l.need()).thenComparing(Line::name));
        return lines;
    }

    @Override
    protected void init() {
        int left = width / 2 - 102, y = Math.max(2, height / 2 - 112);
        int pages = Math.max(1, (lines.size() + ROWS - 1) / ROWS);
        page = Math.floorMod(page, pages);
        for (int i = page * ROWS; i < Math.min(lines.size(), (page + 1) * ROWS); i++, y += 20) {
            Line l = lines.get(i);
            row(l.name() + ": " + l.need() + " needed, " + l.have() + " carried", left, y, 204, null);
        }
        if (lines.isEmpty()) row("Nothing left to place", left, y, 204, null);
        y = Math.max(2, height / 2 - 112) + ROWS * 20 + 4;
        row("More (" + (page + 1) + "/" + pages + ")", left, y, 100, () -> {
            page++;
            rebuildWidgets();
        });
        row("Back", left + 104, y, 100, () -> minecraft.setScreen(back));
    }

    private void row(String text, int x, int y, int w, Runnable action) {
        Button b = Button.builder(Component.literal(text), pressed -> {
            if (action != null) action.run();
        }).bounds(x, y, w, 19).build();
        b.active = action != null;
        addRenderableWidget(b);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
