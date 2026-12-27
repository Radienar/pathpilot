package dev.pathpilot.client;

import dev.pathpilot.core.Pos;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Every wanted ore the game has shown us. Chunks are scanned a little each tick, within a fixed time budget,
 * out to the render distance; those nearby again and again (breaking blocks reveals what a server was
 * hiding), and what was seen is remembered after a chunk unloads.
 */
final class OreMap {
    private static final int NEAR = 2;
    private static final long BUDGET_NANOS = 2_000_000;
    private final Minecraft mc = Minecraft.getInstance();
    private final Map<Long, List<Pos>> chunks = new HashMap<>();
    private final Set<Long> seen = new HashSet<>();
    /** Nearby and just-changed chunks go first; the sweep of everything else fills the remaining time. */
    private final ArrayDeque<ChunkPos> urgent = new ArrayDeque<>(), sweep = new ArrayDeque<>();
    private int ticks;

    void clear() {
        chunks.clear();
        seen.clear();
        urgent.clear();
        sweep.clear();
        ticks = 0;
    }

    /** A block here was just broken: look again at once, at this chunk and any it borders. */
    void changed(Pos p) {
        for (int x = (p.x() - 1) >> 4; x <= (p.x() + 1) >> 4; x++) {
            for (int z = (p.z() - 1) >> 4; z <= (p.z() + 1) >> 4; z++) urgent.addFirst(new ChunkPos(x, z));
        }
    }

    void tick(Predicate<BlockState> wanted) {
        ChunkPos me = mc.player.chunkPosition();
        if (ticks % 40 == 0 && urgent.size() < 8) {
            for (int x = -NEAR; x <= NEAR; x++) {
                for (int z = -NEAR; z <= NEAR; z++) urgent.add(new ChunkPos(me.x + x, me.z + z));
            }
        }
        if (sweep.isEmpty() && ticks % 100 == 0) {
            int view = Math.min(16, mc.options.getEffectiveRenderDistance());
            List<ChunkPos> all = new ArrayList<>();
            for (int x = -view; x <= view; x++) {
                for (int z = -view; z <= view; z++) all.add(new ChunkPos(me.x + x, me.z + z));
            }
            all.sort(Comparator.comparingInt(c -> Math.abs(c.x - me.x) + Math.abs(c.z - me.z)));
            sweep.addAll(all);
        }
        ticks++;
        long deadline = System.nanoTime() + BUDGET_NANOS;
        do {
            ChunkPos next = urgent.isEmpty() ? sweep.poll() : urgent.poll();
            if (next == null) return;
            scan(next, wanted);
        } while (System.nanoTime() < deadline);
    }

    /** True once every loaded chunk this close has been looked at, so "no ore here" can be believed. */
    boolean covers(int radius) {
        ChunkPos me = mc.player.chunkPosition();
        for (int x = -radius; x <= radius; x++) {
            for (int z = -radius; z <= radius; z++) {
                if (mc.level.getChunkSource().hasChunk(me.x + x, me.z + z)
                        && !seen.contains(ChunkPos.asLong(me.x + x, me.z + z))) return false;
            }
        }
        return true;
    }

    private void scan(ChunkPos at, Predicate<BlockState> wanted) {
        if (!mc.level.getChunkSource().hasChunk(at.x, at.z)) return; // keep what we saw before
        seen.add(at.toLong());
        List<Pos> found = new ArrayList<>();
        LevelChunkSection[] sections = mc.level.getChunk(at.x, at.z).getSections();
        for (int i = 0; i < sections.length; i++) {
            // Most sections hold none, and their list of block kinds says so without reading them.
            if (!sections[i].maybeHas(wanted)) continue;
            int baseY = mc.level.getSectionYFromSectionIndex(i) << 4;
            for (int n = 0; n < 4096; n++) {
                int x = n & 15, y = n >> 8, z = (n >> 4) & 15;
                if (wanted.test(sections[i].getBlockState(x, y, z))) {
                    found.add(new Pos(at.getMinBlockX() + x, baseY + y, at.getMinBlockZ() + z));
                }
            }
        }
        if (found.isEmpty()) chunks.remove(at.toLong());
        else chunks.put(at.toLong(), found);
    }

    private record Ranked(Pos pos, double distance) {}

    /** The nearest known ores within reach of the given distance, at most this many, nearest first. */
    List<Pos> nearest(Pos here, double within, int most) {
        // Closest chunks first, stopping once nothing further out could make the list.
        List<List<Pos>> byChunk = new ArrayList<>(chunks.values());
        byChunk.sort(Comparator.comparingDouble(list -> flat(list.get(0), here)));
        List<Ranked> found = new ArrayList<>();
        double enough = within;
        for (List<Pos> list : byChunk) {
            double gap = flat(list.get(0), here) - 23; // a chunk's diagonal
            if (gap > enough) break;
            for (Pos p : list) {
                double d = p.distance(here);
                if (d <= within) found.add(new Ranked(p, d));
            }
            if (found.size() >= most * 4) {
                found.sort(Comparator.comparingDouble(Ranked::distance));
                found.subList(most, found.size()).clear();
                enough = found.get(most - 1).distance;
            }
        }
        found.sort(Comparator.comparingDouble(Ranked::distance));
        return found.stream().limit(most).map(Ranked::pos).toList();
    }

    private static double flat(Pos a, Pos b) {
        return Math.hypot(a.x() - b.x(), a.z() - b.z());
    }
}
