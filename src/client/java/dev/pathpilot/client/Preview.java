package dev.pathpilot.client;

import dev.pathpilot.core.Pos;
import dev.pathpilot.core.Schematic;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * The schematic drawn as outlines where it will go, compared with what is there: blue is still to place,
 * red is the wrong block, orange is in the way of "clear air". The world is checked a slice at a time
 * and only the nearest outlines are drawn, so large builds don't stall the game.
 */
final class Preview {
    private static final int PER_TICK = 8000, SHOWN = 600;

    private record Mark(BlockPos pos, int colour) {}

    private final Minecraft mc = Minecraft.getInstance();
    private final Builder.Blueprint print;
    private final int width, height, length;
    private final Pos origin;
    private final boolean clearAir;
    private final List<Mark> found = new ArrayList<>();
    private List<Mark> shown = List.of();
    private int at, missing, wrong, extra;
    private String summary = "Preview: checking...";

    Preview(Schematic schematic, Pos origin, boolean clearAir, int turns, boolean mirror) {
        this.print = Builder.Blueprint.read(schematic, turns, mirror);
        this.width = schematic.width;
        this.height = schematic.height;
        this.length = schematic.length;
        this.origin = origin;
        this.clearAir = clearAir;
    }

    String summary() { return summary; }

    void tick() {
        int total = print.wanted().length;
        for (int n = 0; n < PER_TICK && at < total; n++, at++) {
            if (print.ignored()[at]) continue;
            BlockState want = print.wanted()[at];
            if (want == null && !clearAir) continue;
            BlockPos p = new BlockPos(origin.x() + at % width, origin.y() + at / (width * length),
                    origin.z() + (at / width) % length);
            BlockState have = mc.level.getBlockState(p);
            if (want == null) {
                if (have.isAir() || !have.getFluidState().isEmpty()) continue;
                extra++;
                mark(p, 0xFFFF9030);
            } else if (!Builder.matches(have, want)) {
                if (have.canBeReplaced()) {
                    missing++;
                    mark(p, 0xFF30D0FF);
                } else {
                    wrong++;
                    mark(p, 0xFFFF4040);
                }
            }
        }
        if (at >= total) {
            sortNearest();
            shown = List.copyOf(found.subList(0, Math.min(SHOWN, found.size())));
            summary = missing + wrong + extra == 0 ? "Matches the schematic"
                    : missing + " to place, " + wrong + " wrong, " + extra + " extra";
            found.clear();
            at = missing = wrong = extra = 0;
        }
        Gizmos.cuboid(new AABB(origin.x(), origin.y(), origin.z(), origin.x() + width, origin.y() + height,
                origin.z() + length), GizmoStyle.stroke(0xFFFFFFFF)).setAlwaysOnTop();
        for (Mark m : shown) Gizmos.cuboid(m.pos(), GizmoStyle.stroke(m.colour()));
    }

    private void mark(BlockPos p, int colour) {
        found.add(new Mark(p, colour));
        if (found.size() >= SHOWN * 8) {
            sortNearest();
            found.subList(SHOWN, found.size()).clear();
        }
    }

    private void sortNearest() {
        BlockPos here = mc.player.blockPosition();
        found.sort(Comparator.comparingDouble(m -> m.pos().distSqr(here)));
    }
}
