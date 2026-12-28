package dev.pathpilot.client;

import dev.pathpilot.core.Pos;
import dev.pathpilot.core.Schematic;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.util.datafix.fixes.BlockStateData;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

/** Reads .litematic, Sponge .schem, old .schematic and vanilla structure .nbt files. */
final class SchematicLoader {
    static Path folder() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("schematics");
    }

    static List<Path> files() {
        try {
            Files.createDirectories(folder());
            try (Stream<Path> all = Files.list(folder())) {
                return all.filter(p -> p.toString().toLowerCase(Locale.ROOT).matches(".*\\.(litematic|schem|schematic|nbt)"))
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
        if (name.endsWith(".schematic")) return legacy(root);
        return sponge(root);
    }

    /** Names that have changed since the numbered-block format was upgraded to names. */
    private static final Map<String, String> RENAMED = Map.of("minecraft:grass", "minecraft:short_grass",
            "minecraft:grass_path", "minecraft:dirt_path", "minecraft:sign", "minecraft:oak_sign",
            "minecraft:wall_sign", "minecraft:oak_wall_sign", "minecraft:chain", "minecraft:iron_chain");

    /** The pre-1.13 MCEdit format: a number and a variant per block, translated by the game's own table. */
    private static Schematic legacy(CompoundTag root) {
        Schematic s = new Schematic(root.getShortOr("Width", (short) 0) & 0xFFFF,
                root.getShortOr("Height", (short) 0) & 0xFFFF, root.getShortOr("Length", (short) 0) & 0xFFFF);
        byte[] blocks = root.getByteArray("Blocks").orElseThrow(() -> new IllegalArgumentException("No block data"));
        byte[] data = root.getByteArray("Data").orElseThrow(() -> new IllegalArgumentException("No block data"));
        byte[] high = root.getByteArray("AddBlocks").orElse(new byte[0]);
        if (blocks.length < s.volume() || data.length < s.volume()) {
            throw new IllegalArgumentException("Damaged block data");
        }
        Map<Integer, String> names = new HashMap<>();
        for (int i = 0; i < s.volume(); i++) {
            int id = blocks[i] & 255;
            if (i / 2 < high.length) id |= (i % 2 == 0 ? high[i / 2] & 15 : (high[i / 2] >> 4) & 15) << 8;
            int key = id << 4 | data[i] & 15;
            String state = names.computeIfAbsent(key, SchematicLoader::numbered);
            s.set(i % s.width, i / (s.width * s.length), (i / s.width) % s.length, state);
        }
        return s;
    }

    private static String numbered(int key) {
        if (key >> 4 == 0) return "minecraft:air";
        if (key >= 4096) return Schematic.IGNORE;
        Object tag = BlockStateData.getTag(key).convert(NbtOps.INSTANCE).getValue();
        if (!(tag instanceof CompoundTag entry)) return Schematic.IGNORE;
        String name = entry.getStringOr("Name", "minecraft:air");
        String renamed = RENAMED.get(name);
        String text = state(entry);
        return renamed == null ? text : renamed + text.substring(name.length());
    }

    /** Copies the box between two corners into a new structure file and returns its name. */
    static String save(Pos a, Pos b) throws IOException {
        var level = Minecraft.getInstance().level;
        BlockPos low = new BlockPos(Math.min(a.x(), b.x()), Math.min(a.y(), b.y()), Math.min(a.z(), b.z()));
        int w = Math.abs(a.x() - b.x()) + 1, h = Math.abs(a.y() - b.y()) + 1, l = Math.abs(a.z() - b.z()) + 1;
        if ((long) w * h * l > 200_000) throw new IOException("the area is too large");
        ListTag palette = new ListTag(), blocks = new ListTag();
        Map<BlockState, Integer> ids = new HashMap<>();
        for (int y = 0; y < h; y++) {
            for (int z = 0; z < l; z++) {
                for (int x = 0; x < w; x++) {
                    BlockPos at = low.offset(x, y, z);
                    if (!level.getChunkSource().hasChunk(at.getX() >> 4, at.getZ() >> 4)) {
                        throw new IOException("part of the area isn't loaded");
                    }
                    int id = ids.computeIfAbsent(level.getBlockState(at), state -> {
                        palette.add(NbtUtils.writeBlockState(state));
                        return palette.size() - 1;
                    });
                    CompoundTag block = new CompoundTag();
                    block.put("pos", ints(x, y, z));
                    block.putInt("state", id);
                    blocks.add(block);
                }
            }
        }
        CompoundTag root = new CompoundTag();
        root.put("size", ints(w, h, l));
        root.put("palette", palette);
        root.put("blocks", blocks);
        NbtUtils.addCurrentDataVersion(root);
        Files.createDirectories(folder());
        int n = 1;
        while (Files.exists(folder().resolve("saved-" + n + ".nbt"))) n++;
        NbtIo.writeCompressed(root, folder().resolve("saved-" + n + ".nbt"));
        return "saved-" + n + ".nbt";
    }

    private static ListTag ints(int... values) {
        ListTag list = new ListTag();
        for (int value : values) list.add(IntTag.valueOf(value));
        return list;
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
