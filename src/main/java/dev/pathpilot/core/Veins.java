package dev.pathpilot.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Splits blocks into veins: groups joined by faces, edges or corners. */
public final class Veins {
    private Veins() {}

    public static List<List<Pos>> group(Collection<Pos> blocks) {
        Set<Pos> left = new HashSet<>(blocks);
        List<List<Pos>> veins = new ArrayList<>();
        for (Pos first : blocks) {
            if (!left.remove(first)) continue;
            List<Pos> vein = new ArrayList<>();
            ArrayDeque<Pos> queue = new ArrayDeque<>(List.of(first));
            while (!queue.isEmpty()) {
                Pos p = queue.poll();
                vein.add(p);
                for (int x = -1; x <= 1; x++) {
                    for (int y = -1; y <= 1; y++) {
                        for (int z = -1; z <= 1; z++) {
                            Pos n = p.add(x, y, z);
                            if (left.remove(n)) queue.add(n);
                        }
                    }
                }
            }
            veins.add(vein);
        }
        return veins;
    }
}
