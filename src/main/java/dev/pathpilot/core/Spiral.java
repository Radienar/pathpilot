package dev.pathpilot.core;

/** Grid cells in a square spiral outward from (0, 0), which itself is not returned. */
public final class Spiral {
    private int x, z, dx = 1, dz = 0, leg = 1, done, turns;

    public record Cell(int x, int z) {
        /** Which square ring the cell is on. */
        public int ring() { return Math.max(Math.abs(x), Math.abs(z)); }
    }

    public Cell next() {
        x += dx;
        z += dz;
        if (++done == leg) {
            done = 0;
            int old = dx;
            dx = -dz;
            dz = old;
            if (++turns % 2 == 0) leg++;
        }
        return new Cell(x, z);
    }
}
