package dev.pathpilot.client;

import dev.pathpilot.core.Pos;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import net.fabricmc.loader.api.FabricLoader;

/** The last build and the supply chests of each server or world, so they outlast the game. */
final class BuildStore {
    /** A schematic at an origin, or (with no file) the box between origin and corner to mine out. */
    record Job(String file, Pos origin, Pos corner, int turns, boolean mirror, boolean clearAir) {}

    private static Path path() {
        return FabricLoader.getInstance().getConfigDir().resolve("pathpilot-build.properties");
    }

    private static Properties read() {
        Properties p = new Properties();
        try (Reader in = Files.newBufferedReader(path())) {
            p.load(in);
        } catch (IOException | IllegalArgumentException e) {
            // Nothing saved yet, or unreadable: start fresh.
        }
        return p;
    }

    private static void write(String key, String value) {
        Properties p = read();
        p.setProperty(key, value);
        try {
            Files.createDirectories(path().getParent());
            try (Writer out = Files.newBufferedWriter(path())) {
                p.store(out, "PathPilot");
            }
        } catch (IOException e) {
            Navigator.LOG.warn("Couldn't save the build", e);
        }
    }

    private static String text(Pos p) {
        return p == null ? "" : p.x() + "," + p.y() + "," + p.z();
    }

    private static Pos pos(String text) {
        if (text.isEmpty()) return null;
        String[] n = text.split(",");
        return new Pos(Integer.parseInt(n[0]), Integer.parseInt(n[1]), Integer.parseInt(n[2]));
    }

    static void saveJob(String place, Job job) {
        write(place + " job", String.join(";", job.file() == null ? "" : job.file(), text(job.origin()),
                text(job.corner()), Integer.toString(job.turns()), Boolean.toString(job.mirror()),
                Boolean.toString(job.clearAir())));
    }

    static Job job(String place) {
        try {
            String[] f = read().getProperty(place + " job", "").split(";", -1);
            if (f.length != 6) return null;
            return new Job(f[0].isEmpty() ? null : f[0], pos(f[1]), pos(f[2]), Integer.parseInt(f[3]),
                    Boolean.parseBoolean(f[4]), Boolean.parseBoolean(f[5]));
        } catch (RuntimeException e) {
            return null;
        }
    }

    static void saveChests(String place, List<Pos> chests) {
        write(place + " chests", String.join(";", chests.stream().map(BuildStore::text).toList()));
    }

    static List<Pos> chests(String place) {
        List<Pos> out = new ArrayList<>();
        try {
            for (String text : read().getProperty(place + " chests", "").split(";")) {
                if (!text.isEmpty()) out.add(pos(text));
            }
        } catch (RuntimeException e) {
            out.clear();
        }
        return out;
    }
}
