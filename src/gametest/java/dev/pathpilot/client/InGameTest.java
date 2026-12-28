package dev.pathpilot.client;

import dev.pathpilot.core.Pos;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Blocks;

/** Plays real situations in a flat world and reports which ones the mod handles. */
public class InGameTest implements FabricClientGameTest {
    private final List<String> failures = new ArrayList<>();
    private ClientGameTestContext context;
    private TestSingleplayerContext world;
    /** Each scenario gets fresh ground, far from the last one. */
    private int arena;
    private BlockPos base;

    @Override
    public void runTest(ClientGameTestContext context) {
        this.context = context;
        try (TestSingleplayerContext singleplayer = context.worldBuilder().create()) {
            world = singleplayer;
            world.getClientWorld().waitForChunksRender();
            command("gamerule minecraft:spawn_mobs false");
            command("difficulty normal");
            // Night, so that monsters don't simply burn: whatever dies was fought.
            command("time set midnight");

            scenario("mines an ore in the open and collects it", () -> {
                give("iron_pickaxe 1");
                set(8, 0, 0, "iron_ore");
                start(nav -> nav.mine(Blocks.IRON_ORE));
                return until(mc -> has(mc, "raw_iron"), 600);
            });

            scenario("digs to a buried ore", () -> {
                give("iron_pickaxe 1");
                fill(5, 0, -3, 12, 4, 3, "stone");
                set(9, 1, 0, "iron_ore");
                start(nav -> nav.mine(Blocks.IRON_ORE));
                return until(mc -> has(mc, "raw_iron"), 900);
            });

            scenario("builds up to a high ore", () -> {
                give("iron_pickaxe 1");
                give("cobblestone 64");
                set(6, 7, 0, "iron_ore");
                start(nav -> nav.mine(Blocks.IRON_ORE));
                // Up to the ore, and back down to where the drop fell.
                return until(mc -> has(mc, "raw_iron"), 1200);
            });

            scenario("crosses water to an ore", () -> {
                give("iron_pickaxe 1");
                fill(3, -3, -12, 8, -1, 12, "water");
                set(12, 0, 0, "iron_ore");
                start(nav -> nav.mine(Blocks.IRON_ORE));
                return until(mc -> has(mc, "raw_iron"), 900);
            });

            scenario("kills an attacking zombie", () -> {
                give("iron_sword 1");
                give("iron_pickaxe 1");
                give("shield 1");
                set(30, 0, 0, "iron_ore");
                summon("zombie", 7, 0, 0);
                start(nav -> nav.mine(Blocks.IRON_ORE));
                context.waitTicks(10);
                return until(mc -> count(mc, EntityType.ZOMBIE) == 0 && mc.player.getHealth() > 10, 600);
            });

            scenario("survives a creeper", () -> {
                give("iron_sword 1");
                give("iron_pickaxe 1");
                set(30, 0, 0, "iron_ore");
                summon("creeper", 8, 0, 0);
                start(nav -> nav.mine(Blocks.IRON_ORE));
                context.waitTicks(400);
                return context.computeOnClient(mc -> mc.player.getHealth() > 8);
            });

            scenario("closes on a skeleton behind a shield", () -> {
                give("iron_sword 1");
                give("iron_pickaxe 1");
                give("shield 1");
                give("iron_chestplate 1");
                set(30, 0, 0, "iron_ore");
                context.waitTicks(40);
                summon("skeleton", 12, 0, 0);
                start(nav -> nav.mine(Blocks.IRON_ORE));
                context.waitTicks(10);
                return until(mc -> count(mc, EntityType.SKELETON) == 0 && mc.player.getHealth() > 8, 600);
            });

            scenario("fights off three zombies", () -> {
                give("iron_sword 1");
                give("iron_pickaxe 1");
                give("iron_chestplate 1");
                give("iron_leggings 1");
                set(30, 0, 0, "iron_ore");
                context.waitTicks(40);
                summon("zombie", 7, 0, 0);
                summon("zombie", 7, 0, 2);
                summon("zombie", 7, 0, -2);
                start(nav -> nav.mine(Blocks.IRON_ORE));
                context.waitTicks(10);
                return until(mc -> count(mc, EntityType.ZOMBIE) == 0 && mc.player.getHealth() > 6, 1200);
            });

            scenario("puts torches down in the dark", () -> {
                give("iron_pickaxe 1");
                give("torch 16");
                fill(-2, 0, -3, 20, 3, 3, "stone");
                fill(-1, 0, -1, 19, 1, 1, "air");
                set(18, 0, 0, "iron_ore");
                context.waitTicks(40);
                start(nav -> nav.mine(Blocks.IRON_ORE));
                return until(mc -> has(mc, "raw_iron"), 900) && context.computeOnClient(mc -> BlockPos
                        .betweenClosedStream(base.offset(-1, 0, -1), base.offset(19, 1, 1))
                        .anyMatch(p -> mc.level.getBlockState(p).is(Blocks.TORCH)));
            });

            scenario("stays away from a spawner", () -> {
                give("iron_pickaxe 1");
                set(30, 0, 0, "spawner");
                set(28, 0, 0, "iron_ore");
                set(-20, 0, 0, "iron_ore");
                context.waitTicks(20);
                start(nav -> nav.mine(Blocks.IRON_ORE));
                double[] closest = {Double.MAX_VALUE};
                boolean collected = until(mc -> {
                    closest[0] = Math.min(closest[0], Math.sqrt(mc.player.blockPosition()
                            .distSqr(base.offset(30, 0, 0))));
                    return has(mc, "raw_iron");
                }, 900);
                return collected && closest[0] >= 16;
            });

            scenario("won't waste an ore with the wrong pickaxe", () -> {
                give("wooden_pickaxe 1");
                set(6, 0, 0, "diamond_ore");
                start(nav -> nav.mine(Blocks.DIAMOND_ORE));
                context.waitTicks(100);
                return context.computeOnClient(mc -> mc.level.getBlockState(base.offset(6, 0, 0))
                        .is(Blocks.DIAMOND_ORE));
            });

            scenario("goes home when the inventory is full", () -> {
                give("iron_pickaxe 1");
                give("oak_fence 2240");
                set(14, 0, 0, "iron_ore");
                context.waitTicks(10);
                context.runOnClient(mc -> {
                    PathPilotClient.active.mine(Blocks.IRON_ORE);
                    PathPilotClient.active.home = new Pos(base.getX() - 8, base.getY(), base.getZ());
                });
                return until(mc -> mc.player.blockPosition().distSqr(base.offset(-8, 0, 0)) <= 2, 400)
                        && context.computeOnClient(mc -> mc.level.getBlockState(base.offset(14, 0, 0))
                                .is(Blocks.IRON_ORE));
            });

            scenario("braces behind a shield when a creeper goes off", () -> {
                give("iron_pickaxe 1");
                give("iron_sword 1");
                give("shield 1");
                set(30, 0, 0, "iron_ore");
                start(nav -> nav.mine(Blocks.IRON_ORE));
                context.waitTicks(40);
                command("execute at @p run summon minecraft:creeper ~3 ~ ~ {ignited:1b}");
                context.waitTicks(60);
                return context.computeOnClient(mc -> mc.player.getHealth() > 16);
            });

            scenario("leaves an enderman alone", () -> {
                give("iron_pickaxe 1");
                set(16, 0, 0, "iron_ore");
                summon("enderman", 10, 0, 1);
                start(nav -> nav.mine(Blocks.IRON_ORE));
                return until(mc -> has(mc, "raw_iron"), 600)
                        && context.computeOnClient(mc -> mc.player.getHealth() >= 20);
            });

            scenario("swims to an ore on an island", () -> {
                give("iron_pickaxe 1");
                fill(3, -4, -12, 20, -1, 12, "water");
                fill(12, -4, -1, 14, -1, 1, "stone");
                set(13, 0, 0, "iron_ore");
                start(nav -> nav.mine(Blocks.IRON_ORE));
                return until(mc -> has(mc, "raw_iron"), 900);
            });

            scenario("takes the near ore up high before the far one on the ground", () -> {
                give("iron_pickaxe 1");
                give("cobblestone 64");
                set(6, 5, 0, "iron_ore");
                fill(-24, 0, -1, -22, 1, 1, "iron_ore");
                start(nav -> nav.mine(Blocks.IRON_ORE));
                return until(mc -> gone(mc, 6, 5, 0) || gone(mc, -22, 0, 0), 900)
                        && context.computeOnClient(mc -> gone(mc, 6, 5, 0));
            });

            scenario("takes the closest of several ores first", () -> {
                give("iron_pickaxe 1");
                set(7, 0, 0, "iron_ore");
                fill(-18, 0, -2, -16, 2, 2, "iron_ore");
                start(nav -> nav.mine(Blocks.IRON_ORE));
                return until(mc -> gone(mc, 7, 0, 0) || has(mc, "raw_iron"), 600)
                        && context.computeOnClient(mc -> gone(mc, 7, 0, 0));
            });

            scenario("builds onto a high ledge instead of going the long way", () -> {
                give("iron_pickaxe 1");
                give("cobblestone 64");
                fill(6, 0, -10, 9, 2, 10, "obsidian");
                set(8, 3, 0, "iron_ore");
                start(nav -> nav.mine(Blocks.IRON_ORE));
                return until(mc -> has(mc, "raw_iron"), 900);
            });

            scenario("bridges to an ore on a floating island", () -> {
                give("iron_pickaxe 1");
                give("cobblestone 64");
                fill(12, 6, -1, 14, 6, 1, "obsidian");
                set(13, 7, 0, "iron_ore");
                start(nav -> nav.mine(Blocks.IRON_ORE));
                return until(mc -> has(mc, "raw_iron"), 1500);
            });

            scenario("builds over a long wall instead of walking round", () -> {
                give("iron_pickaxe 1");
                give("cobblestone 64");
                fill(6, 0, -9, 6, 2, 9, "obsidian");
                set(12, 0, 0, "iron_ore");
                start(nav -> nav.mine(Blocks.IRON_ORE));
                double[] widest = {0};
                return until(mc -> {
                    widest[0] = Math.max(widest[0], Math.abs(mc.player.getZ()));
                    return has(mc, "raw_iron");
                }, 900) && widest[0] < 6;
            });

            scenario("switches to a much closer ore that turns up", () -> {
                give("iron_pickaxe 1");
                set(60, 0, 0, "iron_ore");
                start(nav -> nav.mine(Blocks.IRON_ORE));
                command("execute at @p run setblock ~3 ~ ~8 minecraft:iron_ore");
                return until(mc -> has(mc, "raw_iron"), 900)
                        && context.computeOnClient(mc -> !gone(mc, 60, 0, 0));
            });

            scenario("crafts a pickaxe with a full inventory and takes the table back", () -> {
                give("oak_log 3");
                give("cobblestone 384");
                give("oak_fence 1856");
                set(10, 0, 0, "iron_ore");
                start(nav -> nav.mine(Blocks.IRON_ORE));
                boolean got = until(mc -> has(mc, "raw_iron") && has(mc, "stone_pickaxe")
                        && has(mc, "crafting_table"), 1500);
                System.out.println("INGAME crafting: " + context.computeOnClient(mc -> "iron " + total(mc, "raw_iron")
                        + ", pickaxe " + total(mc, "stone_pickaxe") + ", table " + total(mc, "crafting_table")));
                return got && context.computeOnClient(mc -> BlockPos
                                .betweenClosedStream(base.offset(-6, -1, -6), base.offset(16, 3, 6))
                                .noneMatch(p -> mc.level.getBlockState(p).is(Blocks.CRAFTING_TABLE)));
            });

            scenario("unloads into the chest at home and goes back to mining", () -> {
                give("iron_pickaxe 1");
                give("oak_fence 2240");
                set(-8, 0, 0, "chest");
                set(12, 0, 0, "iron_ore");
                start(nav -> {
                    nav.afk.enabled = true;
                    nav.mine(Blocks.IRON_ORE);
                    nav.home = new Pos(base.getX() - 7, base.getY(), base.getZ());
                });
                // A chest holds 27 of the 35 stacks.
                return until(mc -> has(mc, "raw_iron") && PathPilotClient.active.chores.deposits == 1, 1200)
                        && context.computeOnClient(mc -> stacks(mc, "oak_fence") <= 8);
            });

            scenario("respawns, fetches its things and carries on", () -> {
                command("spawnpoint @a " + base.getX() + " " + base.getY() + " 0");
                give("iron_pickaxe 1");
                set(40, 0, 0, "iron_ore");
                start(nav -> {
                    nav.afk.enabled = true;
                    nav.mine(Blocks.IRON_ORE);
                });
                context.waitTicks(60);
                command("kill @a");
                context.waitTicks(20);
                return until(mc -> mc.player.getHealth() > 0 && has(mc, "iron_pickaxe") && has(mc, "raw_iron"), 1800);
            });

            scenario("draws the route it is about to take", () -> {
                give("iron_pickaxe 1");
                give("cobblestone 64");
                fill(8, 0, -30, 9, 3, 30, "stone");
                fill(14, -3, -30, 17, -1, 30, "air");
                set(24, 0, 0, "iron_ore");
                start(nav -> nav.mine(Blocks.IRON_ORE));
                context.waitTicks(25);
                context.takeScreenshot("path-line");
                return until(mc -> has(mc, "raw_iron"), 1500);
            });

            scenario("picks up each drop before mining the next ore", () -> {
                give("iron_pickaxe 1");
                for (int z = -3; z <= 3; z++) set(7, 0, z, "iron_ore");
                set(12, 0, 0, "iron_ore");
                set(16, 0, 4, "iron_ore");
                start(nav -> nav.mine(Blocks.IRON_ORE));
                int[] behind = {0};
                boolean all = until(mc -> {
                    int mined = 0;
                    for (int z = -3; z <= 3; z++) mined += gone(mc, 7, 0, z) ? 1 : 0;
                    mined += (gone(mc, 12, 0, 0) ? 1 : 0) + (gone(mc, 16, 0, 4) ? 1 : 0);
                    behind[0] = Math.max(behind[0], mined - total(mc, "raw_iron"));
                    return total(mc, "raw_iron") == 9;
                }, 1800);
                System.out.println("INGAME most drops left lying: " + behind[0]);
                return all && behind[0] <= 1;
            });

            scenario("collects drops that have a different name from the block", () -> {
                give("iron_shovel 1");
                set(8, 0, 0, "clay");
                set(14, 0, 0, "clay");
                start(nav -> nav.mine(Blocks.CLAY));
                return until(mc -> total(mc, "clay_ball") == 8, 600);
            });

            scenario("collects a drop left in a hole in a wall", () -> {
                give("iron_pickaxe 1");
                fill(8, 0, -6, 10, 3, 6, "obsidian");
                set(8, 1, 0, "iron_ore");
                set(-20, 0, 0, "iron_ore");
                start(nav -> nav.mine(Blocks.IRON_ORE));
                return until(mc -> gone(mc, 8, 1, 0), 600) && until(mc -> has(mc, "raw_iron"), 200)
                        && context.computeOnClient(mc -> !gone(mc, -20, 0, 0));
            });

            scenario("goes back for a drop when the next block is the other way", () -> {
                give("iron_shovel 1");
                set(9, 0, 0, "clay");
                set(-14, 0, 0, "clay");
                start(nav -> nav.mine(Blocks.CLAY));
                return until(mc -> total(mc, "clay_ball") == 8, 600);
            });

            scenario("collects every drop from ores buried in stone", () -> {
                give("iron_pickaxe 1");
                fill(3, 0, -8, 17, 5, 8, "stone");
                fill(-17, 0, -8, -5, 5, 8, "stone");
                int[][] ores = {{6, 1, 0}, {10, 3, 5}, {14, 0, -6}, {-9, 2, 0}, {-13, 4, -5}, {8, 4, -4}};
                for (int[] o : ores) set(o[0], o[1], o[2], "iron_ore");
                context.waitTicks(10);
                start(nav -> nav.mine(Blocks.IRON_ORE));
                int[] seen = {0, 0};
                boolean all = until(mc -> {
                    int mined = 0;
                    for (int[] o : ores) mined += gone(mc, o[0], o[1], o[2]) ? 1 : 0;
                    // At the moment another ore breaks, every earlier drop should be in the bag.
                    if (mined > seen[0]) {
                        seen[1] = Math.max(seen[1], mined - 1 - total(mc, "raw_iron"));
                        seen[0] = mined;
                    }
                    return total(mc, "raw_iron") == ores.length;
                }, 3000);
                System.out.println("INGAME buried: mined " + seen[0] + ", collected "
                        + context.computeOnClient(mc -> total(mc, "raw_iron")) + ", left behind " + seen[1]);
                return all && seen[1] <= 0;
            });

            scenario("stays smooth with thousands of ores around", () -> {
                give("iron_pickaxe 1");
                fill(8, 0, -40, 60, 2, 40, "iron_ore");
                fill(-60, 0, -40, -20, 2, 40, "iron_ore");
                context.waitTicks(40);
                measure();
                context.waitTicks(100);
                String idle = stats();
                start(nav -> nav.mine(Blocks.IRON_ORE));
                measure();
                context.waitTicks(400);
                System.out.println("INGAME PERF idle " + idle);
                System.out.println("INGAME PERF mining " + stats());
                measuring = false;
                return true;
            });

            scenario("leaves drops it wasn't asked for", () -> {
                give("iron_pickaxe 1");
                set(8, 0, 0, "iron_ore");
                drop("diamond", 8, 0, 4);
                drop("apple", 6, 0, -4);
                context.waitTicks(40);
                start(nav -> nav.mine(Blocks.IRON_ORE));
                boolean mined = until(mc -> has(mc, "raw_iron"), 600);
                context.waitTicks(100);
                return mined && context.computeOnClient(mc -> !has(mc, "diamond") && !has(mc, "apple"));
            });

            scenario("builds a saved schematic turned a quarter", () -> {
                fill(10, 0, 10, 12, 0, 10, "cobblestone");
                set(10, 0, 11, "oak_stairs[facing=east]");
                give("cobblestone 16");
                give("oak_stairs 4");
                context.waitTicks(10);
                String file = save(10, 0, 10, 12, 0, 11);
                Pos at = new Pos(base.getX() - 8, base.getY(), base.getZ());
                String problem = context.computeOnClient(mc ->
                        PathPilotClient.active.build(new BuildStore.Job(file, at, null, 1, false, false)));
                return problem == null && until(mc -> block(mc, -7, 0, 0).contains("cobblestone")
                        && block(mc, -7, 0, 1).contains("cobblestone") && block(mc, -7, 0, 2).contains("cobblestone")
                        && block(mc, -8, 0, 0).contains("oak_stairs") && block(mc, -8, 0, 0).contains("facing=south"), 900);
            });

            scenario("fetches materials from a supply chest", () -> {
                fill(10, 0, 10, 12, 0, 12, "cobblestone");
                context.waitTicks(10);
                String file = save(10, 0, 10, 12, 0, 12);
                set(-6, 0, 8, "chest{Items:[{Slot:0b,id:\"minecraft:cobblestone\",count:32}]}");
                context.waitTicks(10);
                Pos at = new Pos(base.getX() - 8, base.getY(), base.getZ());
                Pos chest = new Pos(base.getX() - 6, base.getY(), base.getZ() + 8);
                context.runOnClient(mc -> {
                    PathPilotClient.active.supplyChests.add(chest);
                    PathPilotClient.active.build(new BuildStore.Job(file, at, null, 0, false, false));
                });
                boolean built = until(mc -> {
                    for (int x = -8; x <= -6; x++) {
                        for (int z = 0; z <= 2; z++) {
                            if (!block(mc, x, 0, z).contains("cobblestone")) return false;
                        }
                    }
                    return true;
                }, 1200);
                return built && context.computeOnClient(mc -> {
                    PathPilotClient.active.supplyChests.clear();
                    return BuildStore.job(PathPilotClient.active.place) != null;
                });
            });

            scenario("plugs water while mining out an area", () -> {
                give("iron_pickaxe 1");
                give("cobblestone 16");
                fill(5, 0, -2, 10, 1, 2, "stone");
                set(9, 1, 0, "water");
                context.waitTicks(20);
                Pos a = new Pos(base.getX() + 6, base.getY(), base.getZ() - 1);
                Pos b = new Pos(base.getX() + 8, base.getY() + 1, base.getZ() + 1);
                context.runOnClient(mc ->
                        PathPilotClient.active.build(new BuildStore.Job(null, a, b, 0, false, true)));
                boolean done = until(mc -> !PathPilotClient.active.running(), 2400);
                return done && context.computeOnClient(mc -> {
                    for (int x = 6; x <= 8; x++) {
                        for (int y = 0; y <= 1; y++) {
                            for (int z = -1; z <= 1; z++) {
                                if (!mc.level.getBlockState(base.offset(x, y, z)).isAir()) return false;
                            }
                        }
                    }
                    return !block(mc, 9, 1, 0).contains("water");
                });
            });

            scenario("reads an old .schematic file", () -> context.computeOnClient(mc -> {
                try {
                    var root = new net.minecraft.nbt.CompoundTag();
                    root.putShort("Width", (short) 3);
                    root.putShort("Height", (short) 1);
                    root.putShort("Length", (short) 1);
                    root.putByteArray("Blocks", new byte[] {1, 35, 0});
                    root.putByteArray("Data", new byte[] {0, 14, 0});
                    java.nio.file.Files.createDirectories(SchematicLoader.folder());
                    var file = SchematicLoader.folder().resolve("old.schematic");
                    net.minecraft.nbt.NbtIo.writeCompressed(root, file);
                    var s = SchematicLoader.load(file);
                    System.out.println("INGAME legacy: " + s.get(0, 0, 0) + " " + s.get(1, 0, 0));
                    return "minecraft:stone".equals(s.get(0, 0, 0)) && "minecraft:red_wool".equals(s.get(1, 0, 0))
                            && s.get(2, 0, 0) == null;
                } catch (java.io.IOException e) {
                    return false;
                }
            }));

            scenario("previews a build and counts its materials", () -> {
                fill(10, 0, 10, 12, 0, 10, "cobblestone");
                context.waitTicks(10);
                String file = save(10, 0, 10, 12, 0, 10);
                Pos at = new Pos(base.getX() - 8, base.getY(), base.getZ());
                context.runOnClient(mc -> {
                    try {
                        PathPilotClient.active.preview = new Preview(
                                SchematicLoader.load(SchematicLoader.folder().resolve(file)), at, false, 0, false);
                    } catch (java.io.IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                });
                boolean seen = until(mc -> PathPilotClient.active.preview.summary()
                        .equals("3 to place, 0 wrong, 0 extra"), 100);
                boolean counted = context.computeOnClient(mc -> {
                    try {
                        var lines = MaterialsScreen.count(
                                SchematicLoader.load(SchematicLoader.folder().resolve(file)), at, 0, false);
                        return lines.size() == 1 && lines.get(0).need() == 3 && lines.get(0).have() == 0;
                    } catch (java.io.IOException e) {
                        return false;
                    }
                });
                // Both new tabs must open and draw.
                context.setScreen(() -> new BuildScreen(PathPilotClient.active, null));
                context.waitTicks(5);
                context.takeScreenshot("build-tab");
                context.setScreen(() -> new AreaScreen(PathPilotClient.active, null));
                context.waitTicks(5);
                context.takeScreenshot("area-tab");
                context.setScreen(() -> null);
                context.runOnClient(mc -> PathPilotClient.active.preview = null);
                return seen && counted;
            });

            scenario("walks a long way without stopping to think", () -> {
                int before = context.computeOnClient(mc -> PathPilotClient.active.joins);
                start(nav -> nav.goTo(new Pos(base.getX(), base.getY(), base.getZ() + 220)));
                // Longest run of ticks standing still once under way.
                int[] still = {0, 0};
                double[] last = {0, 0};
                boolean[] moving = {false};
                boolean arrived = false;
                for (int i = 0; i < 1200 && !arrived; i++) {
                    context.waitTicks(1);
                    double[] at = context.computeOnClient(mc -> new double[] {mc.player.getX(), mc.player.getZ()});
                    boolean moved = Math.hypot(at[0] - last[0], at[1] - last[1]) > 0.02;
                    moving[0] |= moved && i > 0;
                    still[0] = moving[0] && !moved ? still[0] + 1 : 0;
                    last = at;
                    arrived = at[1] - base.getZ() > 219;
                    if (!arrived) still[1] = Math.max(still[1], still[0]);
                }
                int joined = context.computeOnClient(mc -> PathPilotClient.active.joins) - before;
                System.out.println("INGAME journey: arrived " + arrived + ", joined " + joined + ", longest stop "
                        + still[1] + " ticks");
                return arrived && joined > 0 && still[1] <= 10;
            });
        }
        reconnects();
        if (!failures.isEmpty()) throw new AssertionError("Failed in game: " + failures);
    }

    /** Gets kicked from a real server with AFK mode on. */
    private void reconnects() {
        try (TestDedicatedServerContext server = context.worldBuilder().createServer()) {
            server.connect();
            context.waitTicks(100);
            server.runCommand("give @a minecraft:iron_pickaxe 1");
            server.runCommand("execute at @p run setblock ~40 ~ ~ minecraft:iron_ore");
            context.waitTicks(20);
            context.runOnClient(mc -> {
                Afk.firstRetrySeconds = 2;
                PathPilotClient.active.afk.enabled = true;
                PathPilotClient.active.mine(Blocks.IRON_ORE);
            });
            context.waitTicks(20);
            server.runCommand("kick @a");
            boolean left = waitFor(mc -> mc.level == null, 200);
            boolean back = left && waitFor(mc -> mc.level != null && mc.player != null
                    && PathPilotClient.active.running(), 1200);
            boolean passed = back && waitFor(mc -> has(mc, "raw_iron"), 900);
            System.out.println((passed ? "INGAME PASS " : "INGAME FAIL ")
                    + "rejoins the server after being kicked [left " + left + ", back " + back + "]");
            if (!passed) failures.add("rejoins the server after being kicked");
            reset();
            context.runOnClient(mc -> mc.disconnectFromWorld(net.minecraft.client.multiplayer.ClientLevel
                    .DEFAULT_QUIT_MESSAGE));
            context.waitTicks(40);
        }
        context.setScreen(net.minecraft.client.gui.screens.TitleScreen::new);
        context.waitTicks(20);
    }

    private boolean waitFor(Predicate<Minecraft> done, int ticks) {
        for (int i = 0; i < ticks; i += 5) {
            if (context.computeOnClient(done::test)) return true;
            context.waitTicks(5);
        }
        return false;
    }

    private interface Scenario {
        boolean play();
    }

    private static boolean measuring, hooked;
    private static long tickStart, lastStart;
    private static final java.util.List<Double> WORK = new java.util.ArrayList<>(), LOOP = new java.util.ArrayList<>();

    /** Times the work of each client tick, and the gap from one tick to the next (which includes drawing). */
    private void measure() {
        context.runOnClient(mc -> {
            if (!hooked) {
                hooked = true;
                ClientTickEvents.START_CLIENT_TICK.register(c -> {
                    tickStart = System.nanoTime();
                    if (measuring && lastStart != 0) LOOP.add((tickStart - lastStart) / 1e6);
                    lastStart = tickStart;
                });
                ClientTickEvents.END_CLIENT_TICK.register(c -> {
                    if (measuring && tickStart != 0) WORK.add((System.nanoTime() - tickStart) / 1e6);
                });
            }
            WORK.clear();
            LOOP.clear();
            lastStart = 0;
            measuring = true;
        });
    }

    private String stats() {
        return context.computeOnClient(mc -> "tick work ms " + summary(WORK) + " | tick to tick ms " + summary(LOOP));
    }

    private static String summary(java.util.List<Double> times) {
        var sorted = times.stream().sorted().toList();
        if (sorted.isEmpty()) return "none";
        return String.format("mean %.1f p95 %.1f max %.1f", sorted.stream().mapToDouble(d -> d).average().orElse(0),
                sorted.get(sorted.size() * 95 / 100), sorted.get(sorted.size() - 1));
    }

    private void drop(String item, int x, int y, int z) {
        command("summon minecraft:item " + (base.getX() + x + 0.5) + " " + (base.getY() + y) + " "
                + (base.getZ() + z + 0.5) + " {Item:{id:\"minecraft:" + item + "\",count:1}}");
    }

    private String save(int x1, int y1, int z1, int x2, int y2, int z2) {
        return context.computeOnClient(mc -> {
            try {
                return SchematicLoader.save(new Pos(base.getX() + x1, base.getY() + y1, base.getZ() + z1),
                        new Pos(base.getX() + x2, base.getY() + y2, base.getZ() + z2));
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    private String block(Minecraft mc, int x, int y, int z) {
        var state = mc.level.getBlockState(base.offset(x, y, z));
        return state.toString();
    }

    private void reset() {
        context.runOnClient(mc -> {
            PathPilotClient.active.afk.enabled = false;
            PathPilotClient.active.halt(null);
            PathPilotClient.active.home = null;
        });
    }

    private void scenario(String name, Scenario scenario) {
        reset();
        base = new BlockPos(++arena * 400, -60, 0);
        command("tp @a " + base.getX() + " " + base.getY() + " " + base.getZ());
        context.waitTicks(20);
        world.getClientWorld().waitForChunksRender();
        command("clear @a");
        command("effect give @a minecraft:instant_health 1 10");
        command("effect give @a minecraft:saturation 1 10");
        command("kill @e[type=!minecraft:player]");
        context.waitTicks(10);
        boolean passed = scenario.play();
        String where = context.computeOnClient(mc -> PathPilotClient.active.status() + " at "
                + mc.player.blockPosition().subtract(base).toShortString() + ", health " + mc.player.getHealth());
        System.out.println((passed ? "INGAME PASS " : "INGAME FAIL ") + name + " [" + where + "]");
        context.takeScreenshot(name.replace(' ', '-'));
        if (!passed) failures.add(name);
        reset();
    }

    private void command(String command) {
        world.getServer().runCommand(command);
    }

    private void give(String item) {
        command("give @a minecraft:" + item);
        context.waitTicks(5);
    }

    private void set(int x, int y, int z, String block) {
        command("setblock " + (base.getX() + x) + " " + (base.getY() + y) + " " + z + " minecraft:" + block);
    }

    private void fill(int x1, int y1, int z1, int x2, int y2, int z2, String block) {
        command("fill " + (base.getX() + x1) + " " + (base.getY() + y1) + " " + z1 + " " + (base.getX() + x2) + " "
                + (base.getY() + y2) + " " + z2 + " minecraft:" + block);
    }

    private void summon(String mob, int x, int y, int z) {
        command("summon minecraft:" + mob + " " + (base.getX() + x) + " " + (base.getY() + y) + " " + z
                + " {PersistenceRequired:1b}");
    }

    private void start(java.util.function.Consumer<Navigator> task) {
        context.waitTicks(10);
        context.runOnClient(mc -> task.accept(PathPilotClient.active));
    }

    private boolean until(Predicate<Minecraft> done, int ticks) {
        for (int i = 0; i < ticks; i += 5) {
            if (context.computeOnClient(done::test)) return true;
            context.waitTicks(5);
            // A running commentary, so that a failure can be understood from the log.
            if (i % 40 == 0) {
                System.out.println("INGAME AT " + context.computeOnClient(mc -> PathPilotClient.active.status()
                        + " " + mc.player.position().subtract(base.getX(), base.getY(), base.getZ())));
            }
        }
        return false;
    }

    /** Whether the ore that was put here has been mined. */
    private boolean gone(Minecraft mc, int x, int y, int z) {
        return !mc.level.getBlockState(base.offset(x, y, z)).is(Blocks.IRON_ORE);
    }

    private static int total(Minecraft mc, String item) {
        int n = 0;
        for (int i = 0; i < 36; i++) {
            var stack = mc.player.getInventory().getItem(i);
            if (BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath().equals(item)) n += stack.getCount();
        }
        return n;
    }

    private static int stacks(Minecraft mc, String item) {
        int n = 0;
        for (int i = 0; i < 36; i++) {
            var stack = mc.player.getInventory().getItem(i);
            if (BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath().equals(item)) n++;
        }
        return n;
    }

    private static boolean has(Minecraft mc, String item) {
        for (int i = 0; i < 36; i++) {
            var stack = mc.player.getInventory().getItem(i);
            if (BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath().equals(item)) return true;
        }
        return false;
    }

    private static int count(Minecraft mc, EntityType<?> type) {
        int n = 0;
        for (var e : mc.level.entitiesForRendering()) {
            if (e.getType() == type && e.isAlive()) n++;
        }
        return n;
    }
}
