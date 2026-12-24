package dev.pathpilot.core;

/** A block position. For paths it is the cell the player's feet occupy. */
public record Pos(int x, int y, int z) {
    public Pos add(int dx, int dy, int dz) { return new Pos(x + dx, y + dy, z + dz); }
    public Pos up() { return add(0, 1, 0); }
    public Pos down() { return add(0, -1, 0); }
    public double distance(Pos o) {
        double dx = x - o.x, dy = y - o.y, dz = z - o.z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
