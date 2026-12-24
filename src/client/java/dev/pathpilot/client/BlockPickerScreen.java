package dev.pathpilot.client;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Block;

/** Searchable list of every block; picking one starts mining it. */
final class BlockPickerScreen extends Screen {
    private final Navigator nav;
    private final Screen parent;
    private final List<Block> all = new ArrayList<>();
    private final List<Block> matches = new ArrayList<>();
    private Button[] rows;
    private Button previous, next;
    private String query = "";
    private int page;

    BlockPickerScreen(Navigator nav, Screen parent) {
        super(Component.literal("Choose a block to mine"));
        this.nav = nav;
        this.parent = parent;
        for (Block block : BuiltInRegistries.BLOCK) {
            if (!block.defaultBlockState().isAir()) all.add(block);
        }
        // Ores first, then alphabetical.
        all.sort(Comparator.<Block, Boolean>comparing(b -> !id(b).endsWith("_ore")).thenComparing(BlockPickerScreen::id));
    }

    private static String id(Block block) {
        return BuiltInRegistries.BLOCK.getKey(block).getPath();
    }

    @Override
    protected void init() {
        int left = width / 2 - 102;
        EditBox search = new EditBox(font, left, 10, 204, 20, Component.literal("Search"));
        search.setValue(query);
        search.setHint(Component.literal("Type to search, e.g. iron"));
        search.setResponder(text -> {
            query = text;
            page = 0;
            refresh();
        });
        addRenderableWidget(search);
        setInitialFocus(search);

        rows = new Button[Math.max(1, Math.min(10, (height - 100) / 22))];
        for (int i = 0; i < rows.length; i++) {
            int row = i;
            rows[i] = addRenderableWidget(Button.builder(Component.empty(), b -> {
                nav.mine(matches.get(page * rows.length + row));
                minecraft.setScreen(null);
            }).bounds(left, 36 + i * 22, 204, 20).build());
        }
        int bottom = 36 + rows.length * 22 + 4;
        previous = addRenderableWidget(Button.builder(Component.literal("< Previous"), b -> {
            page--;
            refresh();
        }).bounds(left, bottom, 66, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Back"), b -> onClose())
                .bounds(left + 69, bottom, 66, 20).build());
        next = addRenderableWidget(Button.builder(Component.literal("Next >"), b -> {
            page++;
            refresh();
        }).bounds(left + 138, bottom, 66, 20).build());
        refresh();
    }

    private void refresh() {
        String wanted = query.trim().toLowerCase(Locale.ROOT);
        matches.clear();
        for (Block block : all) {
            if (id(block).contains(wanted.replace(' ', '_'))
                    || block.getName().getString().toLowerCase(Locale.ROOT).contains(wanted)) {
                matches.add(block);
            }
        }
        for (int i = 0; i < rows.length; i++) {
            int at = page * rows.length + i;
            rows[i].visible = at < matches.size();
            if (rows[i].visible) rows[i].setMessage(matches.get(at).getName());
        }
        previous.active = page > 0;
        next.active = (page + 1) * rows.length < matches.size();
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
