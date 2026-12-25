package dev.pathpilot.client;

import dev.pathpilot.core.Goal;
import dev.pathpilot.core.Grid.Cell;
import dev.pathpilot.core.Pathfinder;
import dev.pathpilot.core.Pos;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/** Reacts to danger: gets out of hazards, fights or runs from mobs, then hands control back. */
final class Survival {
    private final Minecraft mc = Minecraft.getInstance();
    private final Navigator nav;
    private float lastHealth;
    private int alarm, ticks;
    private List<Pos> route = List.of();
    private int step;
    private Pos refuge, water;
    private boolean soughtWater, engaged;

    Survival(Navigator nav) { this.nav = nav; }

    void reset() {
        alarm = 0;
        route = List.of();
        refuge = water = null;
        soughtWater = engaged = false;
        if (mc.player != null) lastHealth = mc.player.getHealth();
    }

    /** Returns true while survival is in control this tick. */
    boolean tick(WorldGrid grid, Pos feet) {
        LocalPlayer player = mc.player;
        ticks++;
        boolean hurt = player.getHealth() < lastHealth;
        lastHealth = player.getHealth();
        boolean touching = player.isInLava() || grid.hazard(feet) || grid.hazard(feet.down());
        boolean drowning = player.isUnderWater() && player.getAirSupply() < 160;
        if (hurt) alarm = 60;
        else if (alarm > 0) alarm--;

        if (player.isInWall()) {
            Vec3 eye = player.getEyePosition();
            Pos head = new Pos((int) Math.floor(eye.x), (int) Math.floor(eye.y), (int) Math.floor(eye.z));
            if (grid.safeToMine(head)) {
                nav.dig(grid, head);
                return true;
            }
        }
        if (drowning && !touching) return breathe(grid, feet);
        // Lava or fire, or hurt while beside a cactus or the like: get out, calmly.
        if (touching || (alarm > 40 && nearHazard(grid, feet))) return escape(grid, feet);
        refuge = null;
        // Only damage that came from a creature counts as being attacked.
        var source = player.getLastDamageSource();
        LivingEntity threat = threat(alarm > 0 && source != null && source.getEntity() != null);
        engaged = threat != null;
        if (engaged) return confront(grid, feet, threat);
        if (player.isOnFire()) return douse(grid, feet);
        soughtWater = false;
        water = null;
        route = List.of();
        return false;
    }

    private LivingEntity threat(boolean attacked) {
        LivingEntity best = null;
        double bestDistance = attacked ? 16 : engaged ? 10 : 6;
        var source = mc.player.getLastDamageSource();
        Entity attacker = attacked && source != null ? source.getEntity() : null;
        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof LivingEntity living) || e == mc.player || !living.isAlive()) continue;
            String type = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath();
            boolean neutral = type.equals("enderman") || type.equals("zombified_piglin") || type.equals("piglin");
            if (e != attacker && (!(e instanceof Enemy) || neutral)) continue;
            double d = mc.player.distanceTo(e);
            if (d < bestDistance && mc.player.hasLineOfSight(e)) {
                best = living;
                bestDistance = d;
            }
        }
        return best;
    }

    private boolean confront(WorldGrid grid, Pos feet, LivingEntity mob) {
        LocalPlayer player = mc.player;
        Pos there = new Pos(mob.blockPosition().getX(), mob.blockPosition().getY(), mob.blockPosition().getZ());
        String type = BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()).getPath();
        boolean fight = player.getHealth() > 8 && !type.equals("creeper") && !type.equals("warden")
                && Supplies.hold(mc, Survival::weapon);
        if (!fight) return follow(grid, feet, Goal.flee(List.of(there), 18));
        if (player.distanceTo(mob) > player.entityInteractionRange() - 0.3) {
            return follow(grid, feet, Goal.near(there, 2));
        }
        nav.lookAt(mob.position().add(0, mob.getBbHeight() * 0.6, 0));
        if (nav.camera.facing(20) && player.getAttackStrengthScale(0) >= 0.95F) {
            mc.gameMode.attack(player, mob);
            player.swing(InteractionHand.MAIN_HAND);
        }
        return true;
    }

    private static boolean weapon(ItemStack stack) {
        String name = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
        return name.endsWith("_sword") || name.endsWith("_axe");
    }

    private boolean follow(WorldGrid grid, Pos feet, Goal goal) {
        if (route.isEmpty() || step >= route.size() || ticks % 10 == 0) {
            route = new Pathfinder(grid, false, 0, false).threats(hostiles()).find(feet, goal, 6000, 15).path();
            step = 1;
        }
        if (step < route.size() && feet.equals(route.get(step))) step++;
        if (step >= route.size()) return false;
        steer(route.get(step), feet);
        return true;
    }

    /** Out of breath: swim straight up, or along to the nearest spot with air above. */
    private boolean breathe(WorldGrid grid, Pos feet) {
        nav.press(mc.options.keyJump);
        boolean roofed = false;
        Pos p = feet.up();
        for (int i = 0; i < 6 && grid.cell(p) == Cell.WATER; i++) p = p.up();
        roofed = grid.cell(p) == Cell.SOLID;
        if (roofed) {
            Goal air = new Goal() {
                public boolean reached(Pos at) { return grid.cell(at.up()) == Cell.OPEN; }
                public double estimate(Pos at) { return 0; }
            };
            follow(grid, feet, air);
        }
        return true;
    }

    /** Hostile creatures close by, for routes to keep clear of. */
    List<Pos> hostiles() {
        List<Pos> found = new ArrayList<>();
        for (Entity e : mc.level.entitiesForRendering()) {
            if (e instanceof Enemy && e.isAlive() && mc.player.distanceTo(e) < 24) {
                String type = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath();
                if (type.equals("enderman") || type.equals("zombified_piglin") || type.equals("piglin")) continue;
                found.add(new Pos(e.blockPosition().getX(), e.blockPosition().getY(), e.blockPosition().getZ()));
            }
        }
        return found;
    }

    /** Still burning but clear of the fire: walk to water if there is some, otherwise carry on. */
    private boolean douse(WorldGrid grid, Pos feet) {
        if (!soughtWater) {
            soughtWater = true;
            water = nearest(grid, feet, true);
            route = List.of();
        }
        return water != null && !mc.player.isInWater() && follow(grid, feet, Goal.block(water));
    }

    /** Pick one safe spot and stick with it until there, so the player doesn't dart about. */
    private boolean escape(WorldGrid grid, Pos feet) {
        if (refuge == null || feet.equals(refuge) || !safe(grid, refuge)) refuge = nearest(grid, feet, false);
        if (refuge != null) steer(refuge, feet);
        if (mc.player.isInLava() || mc.player.isUnderWater()) nav.press(mc.options.keyJump);
        return true;
    }

    private boolean safe(WorldGrid grid, Pos p) {
        return grid.cell(p) == Cell.OPEN && grid.cell(p.up()) == Cell.OPEN && grid.cell(p.down()) == Cell.SOLID
                && !nearHazard(grid, p);
    }

    private Pos nearest(WorldGrid grid, Pos feet, boolean wantWater) {
        Pos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int x = -8; x <= 8; x++) {
            for (int y = -3; y <= 8; y++) {
                for (int z = -8; z <= 8; z++) {
                    Pos p = feet.add(x, y, z);
                    boolean good = wantWater ? grid.cell(p) == Cell.WATER && grid.cell(p.up()) == Cell.OPEN
                            : safe(grid, p);
                    if (good && p.distance(feet) < bestDistance) {
                        best = p;
                        bestDistance = p.distance(feet);
                    }
                }
            }
        }
        return best;
    }

    private void steer(Pos to, Pos feet) {
        LocalPlayer player = mc.player;
        Options keys = mc.options;
        double dx = to.x() + 0.5 - player.getX(), dz = to.z() + 0.5 - player.getZ();
        nav.camera.look(Navigator.yawTo(dx, dz), 10);
        if (nav.camera.facing(60)) {
            nav.press(keys.keyUp);
            nav.press(keys.keySprint);
        }
        if (to.y() > feet.y() || player.isUnderWater() || player.horizontalCollision) nav.press(keys.keyJump);
    }

    private static boolean nearHazard(WorldGrid grid, Pos p) {
        for (int x = -1; x <= 1; x++) {
            for (int y = -1; y <= 1; y++) {
                for (int z = -1; z <= 1; z++) {
                    if (grid.hazard(p.add(x, y, z))) return true;
                }
            }
        }
        return false;
    }
}
