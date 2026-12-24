package dev.pathpilot.client;

import dev.pathpilot.core.Schematic;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

/** Reads .litematic, Sponge .schem and vanilla structure .nbt files. */
final class SchematicLoader {
    static Path folder() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("schematics");
    }

    static List<Path> files() {
        try {
            Files.createDirectories(folder());
            try (Stream<Path> all = Files.list(folder())) {
                return all.filter(p -> p.toString().toLowerCase(Locale.ROOT).matches(".*\\.(litematic|schem|nbt)"))
                        .sorted().toList();
            }
        } catch (IOException e) {
            return List.of();
        }
    }

    static Schematic load(Path file) throws IOException {
        CompoundTag root = NbtIo.readCompressed(file, NbtAccounter.create(256L * 1024 * 1024));
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".litematic")) return litematic(root);
        if (name.endsWith(".nbt")) return structure(root);
        return sponge(root);
    }

    private static String state(CompoundTag entry) {
        String name = entry.getStringOr("Name", "minecraft:air");
        CompoundTag properties = entry.getCompoundOrEmpty("Properties");
        List<String> parts = new ArrayList<>();
        for (String key : properties.keySet()) parts.add(key + "=" + properties.getStringOr(key, ""));
        return parts.isEmpty() ? name : name + "[" + String.join(",", parts) + "]";
    }

    private static Schematic sponge(CompoundTag root) {
        CompoundTag tag = root.getCompound("Schematic").orElse(root);
        Schematic s = new Schematic(tag.getShortOr("Width", (short) 0) & 0xFFFF,
                tag.getShortOr("Height", (short) 0) & 0xFFFF, tag.getShortOr("Length", (short) 0) & 0xFFFF);
        CompoundTag blocks = tag.getCompound("Blocks").orElse(tag);
        CompoundTag palette = blocks.getCompoundOrEmpty("Palette");
        String[] names = new String[palette.keySet().size()];
        for (String key : palette.keySet()) names[palette.getIntOr(key, 0)] = key;
        byte[] data = blocks.getByteArray("Data").or(() -> blocks.getByteArray("BlockData"))
                .orElseThrow(() -> new IllegalArgumentException("No block data"));
        int[] ids = Schematic.varints(data, s.volume());
        for (int i = 0; i < ids.length; i++) {
            s.set(i % s.width, i / (s.width * s.length), (i / s.width) % s.length, names[ids[i]]);
        }
        return s;
    }

    private static Schematic structure(CompoundTag root) {
        ListTag size = root.getListOrEmpty("size");
        Schematic s = new Schematic(size.getIntOr(0, 0), size.getIntOr(1, 0), size.getIntOr(2, 0));
        ListTag palette = root.getListOrEmpty("palette");
        // Positions a structure file leaves out are to be left alone.
        for (int y = 0; y < s.height; y++) {
            for (int z = 0; z < s.length; z++) {
                for (int x = 0; x < s.width; x++) s.set(x, y, z, Schematic.IGNORE);
            }
        }
        ListTag blocks = root.getListOrEmpty("blocks");
        for (int i = 0; i < blocks.size(); i++) {
            CompoundTag block = blocks.getCompoundOrEmpty(i);
            ListTag pos = block.getListOrEmpty("pos");
            s.set(pos.getIntOr(0, 0), pos.getIntOr(1, 0), pos.getIntOr(2, 0),
                    state(palette.getCompoundOrEmpty(block.getIntOr("state", 0))));
        }
        return s;
    }

    private record Region(int x, int y, int z, int sx, int sy, int sz, CompoundTag tag) {}

    private static Schematic litematic(CompoundTag root) {
        CompoundTag regions = root.getCompoundOrEmpty("Regions");
        List<Region> list = new ArrayList<>();
        for (String key : regions.keySet()) {
            CompoundTag tag = regions.getCompoundOrEmpty(key);
            CompoundTag pos = tag.getCompoundOrEmpty("Position"), size = tag.getCompoundOrEmpty("Size");
            int sx = size.getIntOr("x", 0), sy = size.getIntOr("y", 0), sz = size.getIntOr("z", 0);
            // A negative size means the region extends backwards from its position.
            list.add(new Region(pos.getIntOr("x", 0) + Math.min(0, sx + 1), pos.getIntOr("y", 0) + Math.min(0, sy + 1),
                    pos.getIntOr("z", 0) + Math.min(0, sz + 1), Math.abs(sx), Math.abs(sy), Math.abs(sz), tag));
        }
        if (list.isEmpty()) throw new IllegalArgumentException("No regions");
        int minX = list.stream().mapToInt(Region::x).min().getAsInt();
        int minY = list.stream().mapToInt(Region::y).min().getAsInt();
        int minZ = list.stream().mapToInt(Region::z).min().getAsInt();
        Schematic s = new Schematic(list.stream().mapToInt(r -> r.x() + r.sx()).max().getAsInt() - minX,
                list.stream().mapToInt(r -> r.y() + r.sy()).max().getAsInt() - minY,
                list.stream().mapToInt(r -> r.z() + r.sz()).max().getAsInt() - minZ);
        for (Region r : list) {
            ListTag palette = r.tag().getListOrEmpty("BlockStatePalette");
            String[] names = new String[palette.size()];
            for (int i = 0; i < names.length; i++) names[i] = state(palette.getCompoundOrEmpty(i));
            long[] data = r.tag().getLongArray("BlockStates")
                    .orElseThrow(() -> new IllegalArgumentException("No block data"));
            int[] ids = Schematic.packed(data, names.length, Math.multiplyExact(r.sx() * r.sy(), r.sz()));
            for (int i = 0; i < ids.length; i++) {
                s.set(r.x() - minX + i % r.sx(), r.y() - minY + i / (r.sx() * r.sz()),
                        r.z() - minZ + (i / r.sx()) % r.sz(), names[ids[i]]);
            }
        }
        return s;
    }
}
