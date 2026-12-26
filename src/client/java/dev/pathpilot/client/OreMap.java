package dev.pathpilot.client;

import dev.pathpilot.core.Pos;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Every wanted ore the game has shown us, for drawing. Chunks are scanned a few per tick out to the render
 * distance, those nearby again and again (breaking blocks reveals what a server was hiding), and what was
 * seen is remembered after a chunk unloads.
 */
final class OreMap {
    private static final int PER_TICK = 6, NEAR = 2, MAX_SHOWN = 900;
    private final Minecraft mc = Minecraft.getInstance();
    private final Map<Long, List<Pos>> chunks = new HashMap<>();
    private final ArrayDeque<ChunkPos> queue = new ArrayDeque<>();
    private int ticks;

    void clear() {
        chunks.clear();
        queue.clear();
        ticks = 0;
    }

    /** A block here was just broken: look again at once, at this chunk and any it borders. */
    void changed(Pos p) {
        for (int x = (p.x() - 1) >> 4; x <= (p.x() + 1) >> 4; x++) {
            for (int z = (p.z() - 1) >> 4; z <= (p.z() + 1) >> 4; z++) queue.addFirst(new ChunkPos(x, z));
        }
    }

    void tick(Predicate<BlockState> wanted) {
        ChunkPos me = mc.player.chunkPosition();
        if (ticks % 40 == 0) {
            for (int x = -NEAR; x <= NEAR; x++) {
                for (int z = -NEAR; z <= NEAR; z++) queue.addFirst(new ChunkPos(me.x + x, me.z + z));
            }
        }
        if (ticks % 200 == 0) {
            int view = Math.min(16, mc.options.getEffectiveRenderDistance());
            List<ChunkPos> all = new ArrayList<>();
            for (int x = -view; x <= view; x++) {
                for (int z = -view; z <= view; z++) all.add(new ChunkPos(me.x + x, me.z + z));
            }
            all.sort(Comparator.comparingInt(c -> Math.abs(c.x - me.x) + Math.abs(c.z - me.z)));
            queue.addAll(all);
        }
        ticks++;
        for (int i = 0; i < PER_TICK && !queue.isEmpty(); i++) scan(queue.poll(), wanted);
    }

    private void scan(ChunkPos at, Predicate<BlockState> wanted) {
        if (!mc.level.getChunkSource().hasChunk(at.x, at.z)) return; // keep what we saw before
        List<Pos> found = new ArrayList<>();
        LevelChunkSection[] sections = mc.level.getChunk(at.x, at.z).getSections();
        for (int i = 0; i < sections.length; i++) {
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

    /** The nearest known ores, capped so drawing them stays smooth. */
    List<Pos> nearest(Pos here) {
        return chunks.values().stream().flatMap(List::stream)
                .sorted(Comparator.comparingDouble(p -> p.distance(here))).limit(MAX_SHOWN).toList();
    }

    int size() {
        return chunks.values().stream().mapToInt(List::size).sum();
    }
}
