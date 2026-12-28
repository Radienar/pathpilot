package dev.pathpilot.core;

/**
 * A box of block-state strings, such as "minecraft:oak_stairs[facing=east]". Null means air.
 * Cells are ordered by y, then z, then x.
 */
public final class Schematic {
    public static final String IGNORE = "minecraft:structure_void";
    public static final int MAX_VOLUME = 2_000_000;

    public final int width, height, length;
    private final String[] states;

    public Schematic(int width, int height, int length) {
        long volume = (long) width * height * length;
        if (width <= 0 || height <= 0 || length <= 0 || volume > MAX_VOLUME) {
            throw new IllegalArgumentException("Unsupported size " + width + "x" + height + "x" + length);
        }
        this.width = width;
        this.height = height;
        this.length = length;
        this.states = new String[(int) volume];
    }

    public int volume() { return states.length; }

    public String get(int x, int y, int z) { return states[(y * length + z) * width + x]; }

    public void set(int x, int y, int z, String state) {
        boolean air = state == null || state.equals("minecraft:air") || state.equals("minecraft:cave_air")
                || state.equals("minecraft:void_air");
        states[(y * length + z) * width + x] = air ? null : state;
    }

    /** A copy mirrored east-west (first) and then turned clockwise in quarter turns, seen from above. */
    public Schematic transformed(int turns, boolean mirror) {
        int quarter = Math.floorMod(turns, 4);
        boolean swap = quarter % 2 == 1;
        Schematic out = new Schematic(swap ? length : width, height, swap ? width : length);
        for (int y = 0; y < height; y++) {
            for (int z = 0; z < length; z++) {
                for (int x = 0; x < width; x++) {
                    int mx = mirror ? width - 1 - x : x;
                    int nx = quarter == 0 ? mx : quarter == 1 ? length - 1 - z : quarter == 2 ? width - 1 - mx : z;
                    int nz = quarter == 0 ? z : quarter == 1 ? mx : quarter == 2 ? length - 1 - z : width - 1 - mx;
                    out.set(nx, y, nz, get(x, y, z));
                }
            }
        }
        return out;
    }

    /** Sponge .schem block data: one variable-length integer per block. */
    public static int[] varints(byte[] data, int count) {
        int[] out = new int[count];
        int at = 0;
        for (int i = 0; i < count; i++) {
            int value = 0, shift = 0;
            byte b;
            do {
                if (at >= data.length || shift > 28) throw new IllegalArgumentException("Damaged block data");
                b = data[at++];
                value |= (b & 127) << shift;
                shift += 7;
            } while ((b & 128) != 0);
            out[i] = value;
        }
        return out;
    }

    /** Litematica block data: fixed-width entries packed end to end, allowed to straddle longs. */
    public static int[] packed(long[] data, int paletteSize, int count) {
        int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(1, paletteSize - 1)));
        if ((long) count * bits > data.length * 64L) throw new IllegalArgumentException("Damaged block data");
        long mask = (1L << bits) - 1;
        int[] out = new int[count];
        for (int i = 0; i < count; i++) {
            long start = (long) i * bits;
            int word = (int) (start >>> 6), offset = (int) (start & 63);
            long value = data[word] >>> offset;
            if (offset + bits > 64) value |= data[word + 1] << (64 - offset);
            out[i] = (int) (value & mask);
        }
        return out;
    }
}
