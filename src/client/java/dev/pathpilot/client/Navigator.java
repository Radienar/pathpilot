package dev.pathpilot.client;

import dev.pathpilot.core.Danger;
import dev.pathpilot.core.Goal;
import dev.pathpilot.core.Ores;
import dev.pathpilot.core.Targets;
import dev.pathpilot.core.Trail;
import dev.pathpilot.core.Grid.Cell;
import dev.pathpilot.core.Pathfinder;
import dev.pathpilot.core.Pos;
import dev.pathpilot.core.Spiral;
import dev.pathpilot.core.Veins;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.function.BiPredicate;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.InteractionHand;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Runs one task at a time and turns paths into key presses. */
final class Navigator {
    private enum Task { IDLE, GOTO, MINE, FOLLOW, BUILD }

    /** How far mining will travel from where it started, in chunks. 0 means don't travel. */
    static final int[] RANGES = {0, 100, 500, 1000, 2000};
    int range = 500;
    /** Anything farther than this is left until exploring brings us closer. */
    private static final int MAX_TARGET_DISTANCE = 64;

    static final Logger LOG = LoggerFactory.getLogger("pathpilot");
    private final Minecraft mc = Minecraft.getInstance();
    boolean allowDigging = true;
    boolean showPath = true;
    final Afk afk = new Afk(this);
    final Chores chores = new Chores(this);
    final OreMap oreMap = new OreMap();
    /** A crafting table we put down and still have to take back. */
    private Pos ownTable;
    boolean allowBuilding = true;
    boolean autoEat = true;
    private boolean eating;
    private int surfacing;
    private int lastProgress, errors;
    private int nextPlace, buildTicks;
    final Camera camera = new Camera();
    private final Survival survival = new Survival(this);
    private boolean defending;
    private final Kit kit = new Kit(this);
    private List<Danger> zones = List.of();
    private int knownZones, blocked, noRoom;
    private double pickCost;
    private int forgiveAt, nextLook;
    private Pos cave;
    private final List<Pos> visitedCaves = new ArrayList<>();
    private int caveFails, pause, junkTurn;
    boolean dropJunk = true;
    private final Crafter crafter = new Crafter();
    private final Loot loot = new Loot();
    private String pickaxe;
    private boolean noSpare;
    private float throwYaw;
    private int throwsLeft;
    Pos home;
    final Builder builder = new Builder(this);
    /** Choices made on the Build tab, kept while the game runs. */
    Pos buildOrigin, cornerA, cornerB;
    int buildFile;
    boolean clearAir, mirror;
    int turns;
    /** Which server or world this is, for what is remembered between sessions. */
    String place = "?";
    final List<Pos> supplyChests = new ArrayList<>();
    Preview preview;

    private Task task = Task.IDLE;
    private Goal goal;
    private Block mineBlock;
    private Pos mineTarget;
    private final Trail trail = new Trail();
    /** Cells where we got stuck, and the tick until which routes avoid them. */
    private final Map<Pos, Integer> blockages = new HashMap<>();
    /** Veins given up on; never picked again this run, so we don't bounce back to them. */
    private final Set<Pos> abandoned = new HashSet<>();
    private int loops;
    private String approach = "";
    private List<List<Pos>> veins = List.of();
    private List<Pos> previousRoute = List.of();
    private boolean routeComplete;
    private Pos chasing;
    private int lootWait;
    /** Wanted blocks we have swung at that aren't the current target, such as ones in the way of a tunnel. */
    private final Set<Pos> struck = new HashSet<>();
    private final Set<Pos> vein = new HashSet<>();
    private boolean veinStarted;
    /** Vein blocks that couldn't be reached yet; tried again once more of the vein is gone. */
    private final Set<Pos> deferred = new HashSet<>();
    private int veinRetries;
    private Pos destination, origin;
    private boolean farTravel;
    private Spiral spiral;
    private Spiral.Cell waypoint;
    private int nextScan, failedWaypoints;
    private final Set<Pos> skipped = new HashSet<>();
    private Player followed;
    private List<Pos> path = List.of();
    private int index, ticks, stuckTicks, miningTicks, replans;
    private double bestDistance, bestGoalEstimate;
    private boolean holdingKeys;

    String status() {
        return switch (task) {
            case IDLE -> "Idle";
            case GOTO -> "Travelling";
            case MINE -> (chasing != null ? "Collecting drops of "
                    : mineTarget == null && waypoint != null ? "Exploring for " : "Mining ")
                    + BuiltInRegistries.BLOCK.getKey(mineBlock).getPath() + approach;
            case FOLLOW -> "Following " + followed.getName().getString();
            case BUILD -> builder.status();
        };
    }

    void goTo(Pos target) {
        reset();
        task = Task.GOTO;
        destination = target;
    }

    boolean running() {
        return task != Task.IDLE;
    }

    /** The player asked us to stop, so nothing should restart us. */
    void halt(String reason) {
        afk.forget();
        stop(reason);
    }

    /** AFK mode picking a job back up, fetching what was dropped at {@code died} if it isn't null. */
    void resume(Block block, Pos died) {
        start(block, died != null || home != null);
        if (died != null && running()) chores.recover(died);
    }

    void mine(Block block) {
        start(block, false);
    }

    /** With toolsLater the job may start without a usable pickaxe: one can be picked up on the way. */
    private void start(Block block, boolean toolsLater) {
        reset();
        afk.forget();
        String make = null;
        if (!mc.player.hasInfiniteMaterials() && !canHarvest(block) && (make = craftable(block)) == null
                && !toolsLater) {
            say("Nothing you carry can mine " + BuiltInRegistries.BLOCK.getKey(block).getPath()
                    + ": it would drop nothing. Get the right tool first.");
            return;
        }
        task = Task.MINE;
        mineBlock = block;
        afk.job = block;
        pickaxe = make; // none that will do yet: craftTick makes this one first
        noSpare = false;
        origin = new Pos(mc.player.blockPosition().getX(), mc.player.blockPosition().getY(),
                mc.player.blockPosition().getZ());
        spiral = new Spiral();
        List<String> missing = kit.missing();
        if (!missing.isEmpty()) say("Heads up, you're not carrying " + String.join(", ", missing) + ".");
    }

    /** The simplest pickaxe that would mine this block and that we have the materials for. */
    private String craftable(Block block) {
        var state = block.defaultBlockState();
        for (var tool : List.of(Items.WOODEN_PICKAXE, Items.STONE_PICKAXE, Items.IRON_PICKAXE,
                Items.DIAMOND_PICKAXE)) {
            ItemStack stack = new ItemStack(tool);
            if (stack.isCorrectToolForDrops(state) && crafter.canMake(Crafter.id(stack))) return Crafter.id(stack);
        }
        return null;
    }

    private boolean canHarvest(Block block) {
        var state = block.defaultBlockState();
        return !state.requiresCorrectToolForDrops()
                || Supplies.has(mc.player, stack -> stack.isCorrectToolForDrops(state));
    }

    /** Room in the inventory for what is being mined. */
    private boolean roomForDrops() {
        Set<String> wanted = Ores.drops(family(mineBlock));
        for (int i = 0; i < 36; i++) {
            ItemStack stack = mc.player.getInventory().getItem(i);
            if (stack.isEmpty() || wanted.contains(Crafter.id(stack)) && stack.getCount() < stack.getMaxStackSize()) {
                return true;
            }
        }
        return false;
    }

    /** Knowing when to call it a day: carrying on would waste ore or get us killed. */
    private boolean mustTurnBack(LocalPlayer player) {
        if (ticks % 20 != 0 || chasing != null) return false;
        String why = null;
        boolean replacing = pickaxe != null && !noSpare
                && !Supplies.has(player, stack -> Crafter.id(stack).equals(pickaxe));
        if (!player.hasInfiniteMaterials() && !canHarvest(mineBlock) && !replacing) {
            why = "No tool left that can mine this.";
        } else if (!roomForDrops() && loot.junkSlot() < 0) {
            why = "Inventory full.";
        } else if (player.getFoodData().getFoodLevel() <= 6 && !Supplies.has(player, Supplies::food)) {
            why = "Out of food.";
        }
        if (why == null) return false;
        Pos refuge = home;
        if (afk.enabled && refuge != null) {
            say(why + " Going to the chest at home.");
            clearTargets();
            chores.deposit(refuge);
            return false;
        }
        // Something is in the way of what we came for: throw some of the surplus out.
        if (why.equals("Inventory full.") && makeRoom(1)) return false;
        if (refuge == null) {
            stop("Stopped: " + why);
        } else {
            goTo(refuge);
            say(why + " Heading home.");
        }
        return true;
    }

    /**
     * Starts throwing stacks of surplus out behind us, if the player lets us drop things. Thrown ahead,
     * we would walk onto it and pick it straight back up. False if there is nothing that can go.
     */
    boolean makeRoom(int stacks) {
        if (!dropJunk || loot.surplusSlot() < 0) return false;
        if (junkTurn == 0) {
            junkTurn = 1;
            throwsLeft = stacks; // all in one turn, so none of them lands where we are about to face
            throwYaw = mc.player.getYRot() + 180;
        }
        return true;
    }

    private void clearTargets() {
        vein.clear();
        deferred.clear();
        mineTarget = null;
        chasing = null;
        waypoint = null;
        cave = null;
        errand(null);
    }

    /** Back from the chest. If it didn't solve the problem, going again wouldn't either. */
    void resumeAfterDeposit() {
        LocalPlayer player = mc.player;
        if (!roomForDrops()) stop("The chest at home is full.");
        else if (!canHarvest(mineBlock) && !player.hasInfiniteMaterials() && craftable(mineBlock) == null) {
            stop("No suitable pickaxe at home and nothing to make one from.");
        } else if (player.getFoodData().getFoodLevel() <= 6 && !Supplies.has(player, Supplies::food)) {
            stop("No food left in the chest at home.");
        } else {
            if (!canHarvest(mineBlock)) {
                pickaxe = craftable(mineBlock);
                noSpare = false;
            }
            say("Unloaded. Back to mining.");
        }
    }

    /** Whether something lying in the home chest is worth taking along. */
    boolean needs(ItemStack stack) {
        LocalPlayer player = mc.player;
        if (Supplies.food(stack)) return count(Supplies::food) < 8;
        if (Crafter.id(stack).equals("torch")) return count(s -> Crafter.id(s).equals("torch")) < 16;
        var state = mineBlock.defaultBlockState();
        return Crafter.id(stack).endsWith("_pickaxe") && stack.isCorrectToolForDrops(state)
                && !Supplies.has(player, s -> Crafter.id(s).endsWith("_pickaxe") && s.isCorrectToolForDrops(state)
                        && s.getMaxDamage() - s.getDamageValue() > 8);
    }

    private int count(java.util.function.Predicate<ItemStack> wanted) {
        int total = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = mc.player.getInventory().getItem(i);
            if (wanted.test(stack)) total += stack.getCount();
        }
        return total;
    }

    /** Walk toward a goal for an errand; a different one (by key) starts a new route. */
    void errand(Goal next, Object key) {
        if (next == null || !key.equals(goalKey)) {
            path = List.of();
            replans = 0;
            bestGoalEstimate = Double.MAX_VALUE;
            goal = next;
            goalKey = next == null ? null : key;
            mineTarget = null; // the errand replaced the route to it, so choose again afterwards
        } else if (goal == null) {
            goal = next;
        }
    }

    void errand(Goal next) {
        errand(next, chores.job());
    }

    private Object goalKey;

    /** True inside the reach of a spawner or shrieker. */
    boolean dangerous(Pos p) {
        for (Danger zone : zones) {
            if (zone.contains(p)) return true;
        }
        return false;
    }

    private void scanHazards() {
        List<Danger> found = Hazards.scan();
        // A place the player asked to be taken to is not off limits.
        if (task == Task.GOTO) found.removeIf(zone -> zone.contains(destination));
        if (found.size() > knownZones) {
            say("Spawner or shrieker nearby: keeping away from it.");
            path = previousRoute = List.of();
        }
        knownZones = found.size();
        zones = found;
        survival.avoid(found);
    }

    /** Starts, or picks up again, a build or an area to mine out. Returns why not, or null. */
    String build(BuildStore.Job job) {
        dev.pathpilot.core.Schematic schematic;
        Pos at = job.origin();
        try {
            if (job.file() == null) {
                Pos a = job.origin(), b = job.corner();
                at = new Pos(Math.min(a.x(), b.x()), Math.min(a.y(), b.y()), Math.min(a.z(), b.z()));
                schematic = new dev.pathpilot.core.Schematic(Math.abs(a.x() - b.x()) + 1,
                        Math.abs(a.y() - b.y()) + 1, Math.abs(a.z() - b.z()) + 1);
            } else {
                schematic = SchematicLoader.load(SchematicLoader.folder().resolve(job.file()))
                        .transformed(job.turns(), job.mirror());
            }
        } catch (Exception e) {
            // A bad file must never take the game down.
            return "Can't load: " + e.getMessage();
        }
        reset();
        preview = null;
        boolean area = job.file() == null;
        String warning = builder.start(schematic, at, area || job.clearAir(), area,
                area ? 0 : job.turns(), !area && job.mirror());
        task = Task.BUILD;
        BuildStore.saveJob(place, job);
        if (warning != null) say(warning);
        return null;
    }

    /** Used by the builder to steer the shared route following. */
    void head(Goal target) {
        goal = target;
        path = List.of();
        replans = 0;
        bestGoalEstimate = Double.MAX_VALUE;
    }

    boolean needsGoal() { return goal == null; }

    boolean arrived(Pos feet) { return goal != null && goal.reached(feet); }

    void progressed() { lastProgress = ticks; }

    void tell(String text) { say(text); }

    void follow() {
        reset();
        Player nearest = mc.level.players().stream()
                .filter(p -> p != mc.player)
                .min(Comparator.comparingDouble(p -> mc.player.distanceTo(p)))
                .orElse(null);
        if (nearest == null) {
            say("No other player in sight.");
            return;
        }
        followed = nearest;
        task = Task.FOLLOW;
    }

    void stop(String reason) {
        boolean wasRunning = task != Task.IDLE;
        // A stop with a reason is final; a silent one (leaving the world) may be resumed by AFK mode.
        if (wasRunning && reason != null) afk.forget();
        reset();
        if (wasRunning && reason != null) say(reason);
    }

    private void reset() {
        release();
        builder.cancel();
        task = Task.IDLE;
        goal = null;
        followed = null;
        mineTarget = null;
        eating = false;
        surfacing = 0;
        nextPlace = buildTicks = 0;
        destination = null;
        waypoint = null;
        farTravel = false;
        nextScan = failedWaypoints = 0;
        skipped.clear();
        abandoned.clear();
        blockages.clear();
        trail.clear();
        loops = 0;
        approach = "";
        vein.clear();
        deferred.clear();
        veinRetries = 0;
        veinStarted = false;
        veins = List.of();
        previousRoute = List.of();
        chasing = null;
        lootWait = 0;
        struck.clear();
        path = List.of();
        index = ticks = stuckTicks = miningTicks = replans = 0;
        bestGoalEstimate = Double.MAX_VALUE;
        survival.reset();
        survival.avoid(List.of());
        kit.reset();
        chores.reset();
        oreMap.clear();
        outlines = List.of();
        veins = List.of();
        pending = ahead = null;
        picking = null;
        ownTable = null;
        zones = List.of();
        knownZones = blocked = noRoom = 0;
        forgiveAt = nextLook = 0;
        defending = false;
        cave = null;
        visitedCaves.clear();
        caveFails = 0;
        pause = junkTurn = 0;
        crafter.cancel();
        loot.reset();
        pickaxe = null;
        noSpare = false;
        WorldGrid.PLACED.clear();
        WorldGrid.JUNK.clear();
        WorldGrid.UNPLACEABLE.clear();
        Supplies.RESERVED.clear();
        lastProgress = 0;
        errors = 0;
    }

    void say(String text) {
        if (mc.player != null) mc.player.displayClientMessage(Component.literal("[PathPilot] " + text), false);
    }

    void tick() {
        try {
            if (preview != null && mc.player != null && mc.level != null) {
                try (var scope = mc.collectPerTickGizmos()) {
                    preview.tick();
                }
            }
            run();
        } catch (RuntimeException e) {
            LOG.error("PathPilot tick failed", e);
            release();
            path = List.of();
            goal = null;
            mineTarget = null;
            waypoint = null;
            cave = null;
            if (++errors == 1) say("Hit an error and recovered. Details are in the game log.");
            if (errors > 100) stop("Stopped after repeated errors. Please send logs/latest.log.");
        }
    }

    private void run() {
        if (task == Task.IDLE) return;
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) {
            stop(null);
            return;
        }
        // Our own crafting screen is allowed; any screen the player opens pauses everything.
        if (player.getHealth() <= 0) {
            if (afk.enabled && afk.job != null) {
                afk.died(new Pos(player.getBlockX(), player.getBlockY(), player.getBlockZ()));
                stop(null);
            } else {
                stop("Stopped: you died.");
            }
            return;
        }
        if (mc.screen != null && !crafter.busy() && !chores.usingScreen() && !builder.usingScreen()) {
            release();
            return;
        }
        ticks++;
        release();
        loot.tick(task == Task.MINE ? Ores.drops(family(mineBlock)) : Set.of());
        blockages.values().removeIf(until -> until < ticks);
        // Keep stroking for a few ticks after the head breaks the surface, to avoid twitching.
        if (player.isUnderWater()) surfacing = 5;
        else if (surfacing > 0) surfacing--;
        drawOres();
        if (showPath) drawRoute();
        // Out of our depth, keep treading water even while standing by; steering may override this.
        if (player.isInWater() && deepWater(player)) press(mc.options.keyJump);
        if (task == Task.BUILD) {
            try (var scope = mc.collectPerTickGizmos()) {
                builder.draw();
            }
        }

        WorldGrid grid = new WorldGrid(mc.level);
        Pos feet = new Pos((int) Math.floor(player.getX()), (int) Math.floor(player.getY() + 0.5),
                (int) Math.floor(player.getZ()));
        // Bobbing at the surface can put the feet in the air cell above the water.
        if (player.isInWater() && grid.cell(feet) != Cell.WATER && grid.cell(feet.down()) == Cell.WATER) {
            feet = feet.down();
        }

        // Sunk under open water: plan from the surface above, so routes swim across the top
        // instead of following the bottom.
        if (player.isInWater() && grid.cell(feet) == Cell.WATER) {
            Pos top = feet;
            for (int i = 0; i < 12 && grid.cell(top.up()) == Cell.WATER; i++) top = top.up();
            if (grid.cell(top.up()) == Cell.OPEN) feet = top;
        }

        if (player.onGround() && !player.isInWater() && grid.cell(feet.down()) != Cell.SOLID) {
            feet = supportedCell(grid, player, feet);
        }

        if (survival.tick(grid, feet)) {
            crafter.cancel(); // can't move with a crafting screen open
            if (chores.usingScreen()) player.closeContainer();
            builder.cancel();
            if (!defending) say("In danger: dealing with it, then carrying on.");
            defending = true;
            return;
        }
        if (defending) {
            defending = false;
            path = List.of();
            miningTicks = buildTicks = 0;
        }
        if (task != Task.BUILD && task != Task.FOLLOW && (player.onGround() || player.isInWater()) && trail.visit(feet)) {
            breakLoop(feet);
        }
        if (task != Task.BUILD && ticks % 40 == 1) scanHazards();
        if (!crafter.busy() && !builder.usingScreen()) kit.equip();
        if (craftTick(grid, feet)) return;
        if (task == Task.MINE && chores.job() == Chores.Job.NONE) {
            if (ownTable != null) {
                chores.takeTable(ownTable);
                ownTable = null;
            } else if (mustTurnBack(player)) {
                return;
            }
        }
        if (autoEat && !builder.usingScreen() && eat(player)) return;
        if (task == Task.MINE && kit.light(grid, feet)) return;
        if (dropJunk && task != Task.BUILD && !chores.usingScreen() && junkTick(player)) return;

        if (task == Task.MINE) {
            if (chores.job() != Chores.Job.NONE) {
                if (chores.tick(grid, feet)) {
                    path = List.of();
                    return;
                }
            } else if (mineTick(grid, feet)) {
                return;
            }
        }
        if (task == Task.BUILD) {
            if (ticks % 40 == 0) player.displayClientMessage(Component.literal(builder.status()), true);
            if (builder.tick(grid, feet)) return;
        }

        if (task == Task.FOLLOW) {
            if (followed.isRemoved()) {
                stop("Lost sight of the player.");
                return;
            }
            Pos there = new Pos((int) Math.floor(followed.getX()), (int) Math.floor(followed.getY() + 0.5),
                    (int) Math.floor(followed.getZ()));
            if (goal == null || !there.equals(followedAt)) {
                followedAt = there;
                goal = Goal.near(there, 3);
            }
            if (goal.reached(feet)) {
                path = List.of();
                return;
            }
            if (ticks % 20 == 0) path = List.of();
        }

        if (task == Task.GOTO) aim(grid, feet);
        if (goal == null) return;
        if (task == Task.GOTO && goal.reached(feet)) {
            stop("Arrived.");
            return;
        }
        if (path.isEmpty() || index >= path.size()) {
            if (!plan(grid, feet)) return;
        } else {
            planAhead(grid);
        }
        walk(grid, feet);
    }

    /** We keep coming back to the same spot: shut that way off, and give up on the target if it persists. */
    private void breakLoop(Pos feet) {
        trail.clear();
        blockages.put(feet, ticks + 900);
        if (path.size() > index) blockages.put(path.get(index), ticks + 900);
        path = previousRoute = List.of();
        if (++loops < 3 || task != Task.MINE) return;
        loops = 0;
        if (mineTarget != null) abandonVein("Going in circles; leaving that vein for another.");
        waypoint = null;
        cave = null;
        goal = null;
    }

    private void abandonVein(String why) {
        LOG.info("Abandoning vein at {}: {}", mineTarget, why);
        abandoned.addAll(vein);
        if (mineTarget != null) abandoned.add(mineTarget);
        vein.clear();
        deferred.clear();
        mineTarget = null;
        goal = null;
        path = List.of();
        miningTicks = 0;
        say(why);
    }

    /** Water at the chest and below the feet, so we are swimming rather than wading. */
    private boolean deepWater(LocalPlayer player) {
        WorldGrid grid = new WorldGrid(mc.level);
        Pos chest = new Pos((int) Math.floor(player.getX()), (int) Math.floor(player.getY() + 0.9),
                (int) Math.floor(player.getZ()));
        return grid.cell(chest) == Cell.WATER && grid.cell(chest.down()) == Cell.WATER;
    }

    /** Step the last bit of the way onto an item lying in our own cell. */
    void nudge(Pos at) {
        double dx = at.x() + 0.5 - mc.player.getX(), dz = at.z() + 0.5 - mc.player.getZ();
        if (Math.hypot(dx, dz) < 0.25) return;
        camera.look(yawTo(dx, dz), 30);
        if (camera.facing(25)) press(mc.options.keyUp);
    }

    /** Replace a pickaxe that has broken. True while crafting. */
    private boolean craftTick(WorldGrid grid, Pos feet) {
        if (crafter.busy()) {
            Crafter.State state = crafter.tick();
            if (state == Crafter.State.FAILED) {
                say("Couldn't craft a new pickaxe.");
                pickaxe = null;
                noSpare = true;
            }
            if (!crafter.busy()) ownTable = crafter.takePlaced();
            path = List.of();
            return true;
        }
        if (task != Task.MINE || ticks % 10 != 0 || chores.usingScreen()) return false;
        String held = null, worn = null;
        for (int i = 0; i < 36; i++) {
            String name = Crafter.id(mc.player.getInventory().getItem(i));
            if (name.endsWith("_pickaxe")) {
                ItemStack stack = mc.player.getInventory().getItem(i);
                // One on its last legs no longer counts, so a replacement is made while it can still mine.
                if (stack.isDamageableItem() && stack.getMaxDamage() - stack.getDamageValue() <= 8) {
                    worn = name;
                    continue;
                }
                if (name.equals(pickaxe)) return false;
                var state = mineBlock.defaultBlockState();
                if (state.requiresCorrectToolForDrops() && !stack.isCorrectToolForDrops(state)) continue;
                held = name;
            }
        }
        if (worn != null && held == null && !noSpare) pickaxe = worn;
        if (pickaxe == null || held != null) {
            pickaxe = held;
            return false;
        }
        if (!mc.player.onGround()) return false;
        if (crafter.canMake(pickaxe)) {
            // Make sure the results have somewhere to go before starting.
            if (loot.freeSlots() < 3 && makeRoom(3 - loot.freeSlots())) return false;
        }
        if (crafter.start(pickaxe, grid, feet)) {
            say("Crafting a pickaxe.");
            return true;
        }
        say("Can't make a replacement pickaxe: not enough materials. Carrying on.");
        pickaxe = null;
        noSpare = true;
        return false;
    }

    /** Throw debris out behind us, one stack at a time. True while doing so. */
    private boolean junkTick(LocalPlayer player) {
        if (ticks % 20 == 0) loot.markJunk();
        if (junkTurn == 0) {
            if (ticks % 100 != 50 || !player.onGround() || loot.freeSlots() > 3 || loot.junkSlot() < 0) return false;
            junkTurn = 1;
            throwsLeft = 1;
            throwYaw = player.getYRot() + 180;
        }
        camera.look(throwYaw, 0);
        holdingKeys = true;
        if (++junkTurn > 40 || (camera.facing(15) && junkTurn > 8)) {
            int slot = loot.surplusSlot(); // junk comes first
            if (slot >= 0) loot.throwAway(slot);
            junkTurn = --throwsLeft > 0 && loot.surplusSlot() >= 0 ? 5 : 0;
            path = List.of();
        }
        return true;
    }

    private Pos supportedCell(WorldGrid grid, LocalPlayer player, Pos feet) {
        for (double x : new double[] {-0.3, 0.3, 0}) {
            for (double z : new double[] {-0.3, 0.3, 0}) {
                Pos p = new Pos((int) Math.floor(player.getX() + x), feet.y(), (int) Math.floor(player.getZ() + z));
                if (grid.cell(p.down()) == Cell.SOLID) return p;
            }
        }
        return feet;
    }

    private void aim(WorldGrid grid, Pos feet) {
        boolean far = Math.hypot(destination.x() - feet.x(), destination.z() - feet.z()) > 64;
        if (goal != null && far == farTravel) return;
        farTravel = far;
        // A solid target means "stand on top of it".
        goal = far ? Goal.column(destination.x(), destination.z(), 48)
                : Goal.block(grid.cell(destination) == Cell.SOLID ? destination.up() : destination);
        path = List.of();
        replans = 0;
        bestGoalEstimate = Double.MAX_VALUE;
    }

    /** In creative, put some dirt in a free hotbar slot to climb with. */
    private void giveScaffolding() {
        for (int slot = 0; slot < 9; slot++) {
            if (!mc.player.getInventory().getItem(slot).isEmpty()) continue;
            var dirt = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIRT, 64);
            mc.gameMode.handleCreativeModeItemAdd(dirt, 36 + slot);
            mc.player.getInventory().setItem(slot, dirt.copy());
            return;
        }
    }

    /** A search under way: where it starts from and what it is for. */
    private record Job(Future<Pathfinder.Result> future, Goal goal, Pos start) {}

    /** The search for the route from here, and the one for the stretch after the current route ends. */
    private Job pending, ahead;
    /** How many times a stretch planned ahead has been joined on. */
    int joins;
    private Pos followedAt;
    /** A route end we already searched beyond, so it isn't asked about over and over. */
    private Pos searchedFrom;

    private Job search(WorldGrid grid, Pos from, int millis) {
        // Everything the search needs is copied now; it must not read lists this thread goes on changing.
        int blocks = allowBuilding ? Supplies.countBlocks(mc.player) : 0;
        boolean noDiving = task == Task.MINE && (!mc.player.isUnderWater() || grid.cell(from.up()) == Cell.OPEN);
        boolean dig = mayDig();
        Goal aim = goal;
        List<Pos> previous = List.copyOf(previousRoute), mobs = List.copyOf(survival.hostiles());
        // Drops and follow targets are often behind us, so going back for them is fine.
        Set<Pos> retraced = chasing == null && task != Task.FOLLOW ? Set.copyOf(trail.cells()) : Set.of();
        Set<Pos> stuckAt = Set.copyOf(blockages.keySet());
        List<Danger> avoid = List.copyOf(zones);
        return new Job(Search.run(() -> new Pathfinder(grid, dig, blocks, noDiving).prefer(previous)
                .retraced(retraced).blockages(stuckAt).threats(mobs).avoiding(avoid)
                .find(from, aim, millis * 500, millis)), aim, from);
    }

    private boolean plan(WorldGrid grid, Pos feet) {
        // A player being followed moves on while we think; a route toward where they just were still helps.
        if (pending != null && pending.goal != goal && task != Task.FOLLOW) {
            pending.future.cancel(false);
            pending = null;
        }
        if (pending == null) {
            // Wait until landed so the path starts from a real standing position.
            if (!mc.player.onGround() && !mc.player.isInWater()) return false;
            int blocks = allowBuilding ? Supplies.countBlocks(mc.player) : 0;
            if (blocks == 0 && allowBuilding && task == Task.BUILD && mc.player.hasInfiniteMaterials()) {
                giveScaffolding();
            }
            ahead = null;
            pending = search(grid, feet, 150);
        }
        if (!pending.future.isDone()) {
            release();
            return false;
        }
        Job job = pending;
        pending = null;
        var result = Search.take(job.future);
        if (result == null) return false;
        // If we drifted while it was thinking, the route still serves if it passes under our feet.
        int here = result.path().indexOf(feet);
        if (here < 0) return false;
        double estimate = goal.estimate(feet);
        // A new destination restarts the clock, as does getting closer.
        if (bestGoalEstimate == Double.MAX_VALUE || estimate < bestGoalEstimate - 0.5) {
            bestGoalEstimate = estimate;
            lastProgress = ticks;
        }
        boolean stalled = task != Task.FOLLOW && ticks - lastProgress > 400;
        if (result.path().size() < 2 || stalled || !result.complete()) {
            LOG.info("Plan from {}: {} steps, complete {}, stalled {}, path {}", feet, result.path().size(),
                    result.complete(), stalled, result.path().stream().limit(8).toList());
        }
        if (result.path().size() < 2 || stalled) {
            if (task == Task.MINE && chores.job() == Chores.Job.DEPOSIT) {
                stop("Can't find a way back to the chest at home.");
            } else if (task == Task.MINE && chores.job() != Chores.Job.NONE) {
                chores.reset();
                goal = null;
                mineTarget = null;
                path = List.of();
                bestGoalEstimate = Double.MAX_VALUE;
            } else if (task == Task.MINE) {
                if (chasing != null) {
                    loot.giveUp();
                    chasing = null;
                    goal = null;
                    path = List.of();
                } else if (mineTarget != null) {
                    if (mineTarget.y() > feet.y() + 3 && (!allowBuilding || Supplies.countBlocks(mc.player) == 0)) {
                        say("That ore is too high to reach without building blocks.");
                    }
                    skip();
                } else if (cave != null) {
                    visitedCaves.add(cave);
                    cave = null;
                    caveFails++;
                    goal = null;
                    path = List.of();
                } else if (waypoint != null) {
                    waypoint = null;
                    goal = null;
                    path = List.of();
                    if (++failedWaypoints > 12) {
                        failedWaypoints = 0;
                        say("Having trouble exploring from here; still trying.");
                    }
                }
                bestGoalEstimate = Double.MAX_VALUE;
            } else if (task == Task.BUILD) {
                release();
                builder.unreachable();
                goal = null;
                path = List.of();
                bestGoalEstimate = Double.MAX_VALUE;
            } else if (task == Task.GOTO) {
                stop("Can't find a way there" + (allowDigging ? "." : ". Try turning digging on."));
            }
            return false;
        }
        path = previousRoute = result.path();
        routeComplete = result.complete();
        searchedFrom = null;
        int[] work = Pathfinder.work(grid, path);
        approach = work[1] > 0 ? " (building " + work[1] + ")" : work[0] > 0 ? " (digging " + work[0] + ")" : "";
        if (waypoint != null && mineTarget == null) failedWaypoints = 0;
        index = here + 1;
        stuckTicks = 0;
        bestDistance = Double.MAX_VALUE;
        return index < path.size();
    }

    /**
     * Baritone's planning ahead: while walking an unfinished route, work out what follows it and join the two,
     * so the player never stops at the end to think.
     */
    private void planAhead(WorldGrid grid) {
        if (ahead != null && ahead.goal != goal) ahead = null;
        if (ahead == null) {
            if (routeComplete || path.size() < 2 || path.size() - index > 24) return;
            Pos end = path.get(path.size() - 1);
            // A route ending on a block not yet placed can't be searched from.
            if (end.equals(searchedFrom) || grid.cell(end.down()) == Cell.OPEN) return;
            searchedFrom = end;
            ahead = search(grid, end, 500);
            return;
        }
        if (!ahead.future.isDone()) return;
        var result = Search.take(ahead.future);
        Pos start = ahead.start;
        ahead = null;
        if (result == null || result.path().size() < 2 || !path.get(path.size() - 1).equals(start)) return;
        List<Pos> joined = new ArrayList<>(path.subList(Math.max(0, index - 1), path.size()));
        joined.addAll(result.path().subList(1, result.path().size()));
        index = Math.min(index, 1);
        joins++;
        LOG.info("Planned ahead: joined {} more steps from {}", result.path().size() - 1, start);
        path = previousRoute = joined;
        routeComplete = result.complete();
        double estimate = goal.estimate(start);
        if (estimate < bestGoalEstimate - 0.5) {
            bestGoalEstimate = estimate;
            lastProgress = ticks;
        }
    }

    private void walk(WorldGrid grid, Pos feet) {
        LocalPlayer player = mc.player;
        for (int i = Math.min(path.size() - 2, index + 6); i > index; i--) {
            if (player.onGround() && path.get(i).equals(feet)) {
                index = i + 1;
                stuckTicks = 0;
                bestDistance = Double.MAX_VALUE;
                break;
            }
        }
        Pos from = path.get(index - 1), to = path.get(index);

        // Clear anything in the way before moving.
        List<Pos> needed = new ArrayList<>();
        if (to.y() > from.y()) needed.add(from.add(0, 2, 0));
        for (int y = Math.max(to.y(), from.y()) + 1; y >= to.y(); y--) needed.add(new Pos(to.x(), y, to.z()));
        for (Pos p : needed) {
            if (grid.cell(p) == Cell.SOLID) {
                // Straight down through a block of ours is how we get off a pillar.
                boolean ownStep = p.equals(to) && to.x() == from.x() && to.z() == from.z() && grid.placedByUs(p);
                if (!(ownStep || mayDig() && grid.safeToBreak(p)) || ++miningTicks > 400) {
                    blockages.put(to, ticks + 600);
                    path = previousRoute = List.of();
                    miningTicks = 0;
                } else {
                    Pos front = blocking(p);
                    boolean clearFirst = front != null && !front.equals(p) && grid.safeToBreak(front);
                    dig(grid, clearFirst ? front : p);
                    lastProgress = ticks;
                }
                return;
            }
            if (grid.cell(p) == Cell.BLOCKED) {
                path = List.of();
                return;
            }
        }
        miningTicks = 0;

        if (to.y() >= from.y() && !player.isInWater() && grid.cell(from) != Cell.WATER
                && grid.cell(to) != Cell.WATER && grid.cell(to.down()) == Cell.OPEN) {
            build(grid, from, to);
            return;
        }
        buildTicks = 0;

        double dx = to.x() + 0.5 - player.getX(), dz = to.z() + 0.5 - player.getZ();
        double flat = Math.sqrt(dx * dx + dz * dz);
        // Near enough to a corner counts, when the way on from here is clear.
        boolean rounding = flat < 0.8 && index + 1 < path.size() && path.get(index + 1).y() == to.y()
                && Pathfinder.straightWalk(grid, player.getX(), player.getZ(), path.get(index + 1));
        boolean level = player.isInWater() ? Math.abs(player.getY() - to.y()) < 0.9 : feet.y() == to.y();
        if ((flat < 0.35 || rounding) && level) {
            index++;
            stuckTicks = 0;
            bestDistance = Double.MAX_VALUE;
            return;
        }

        double distance = flat + Math.abs(to.y() - player.getY());
        if (distance < bestDistance - 0.05) {
            bestDistance = distance;
            stuckTicks = 0;
        } else if (++stuckTicks > (player.isInWater() ? 100 : 60) || flat > 8) {
            if (flat <= 8) blockages.put(to, ticks + 600);
            path = previousRoute = List.of();
            return;
        }

        // Cut corners: skip waypoints that can be reached in a straight line.
        while (index + 1 < path.size() && index < path.size() && feet.y() == to.y()
                && path.get(index + 1).y() == to.y() && player.onGround()
                && Math.hypot(path.get(index + 1).x() + 0.5 - player.getX(),
                        path.get(index + 1).z() + 0.5 - player.getZ()) <= 7
                && Pathfinder.straightWalk(grid, player.getX(), player.getZ(), path.get(index + 1))) {
            to = path.get(++index);
            dx = to.x() + 0.5 - player.getX();
            dz = to.z() + 0.5 - player.getZ();
            flat = Math.sqrt(dx * dx + dz * dz);
            bestDistance = Double.MAX_VALUE;
        }

        Options keys = mc.options;
        holdingKeys = true;
        if (flat > 0.15) {
            double aimX = dx, aimZ = dz;
            if (flat < 1.4 && index + 1 < path.size() && to.y() == feet.y() && path.get(index + 1).y() == to.y()) {
                Pos after = path.get(index + 1);
                double share = 1 - flat / 1.4;
                double cx = to.x() + 0.5 + (after.x() - to.x()) * share;
                double cz = to.z() + 0.5 + (after.z() - to.z()) * share;
                if (Pathfinder.straightWalk(grid, player.getX(), player.getZ(), cx, cz, to.y())) {
                    aimX = cx - player.getX();
                    aimZ = cz - player.getZ();
                }
            }
            camera.look(yawTo(aimX, aimZ), 10 + (float) Math.max(-20, Math.min(30, (feet.y() - to.y()) * 20)));
            // Turn first on sharp corners, so we don't drift off ledges.
            if (camera.facing(flat < 1.5 ? 30 : 55)) keys.keyUp.setDown(true);
            if ((flat > 4 || runway(to) >= 3) && camera.facing(20) && !player.isInWater()) {
                keys.keySprint.setDown(true);
            }
        }
        boolean stepUp = to.y() > feet.y() && player.onGround() && flat < 1.4;
        // Deep water (nothing to stand on) needs treading to keep the head out; shallow water needs no
        // swimming at all. Either way, jump to climb a bank we are pressed against.
        boolean deep = player.isInWater() && grid.cell(feet) == Cell.WATER && grid.cell(feet.down()) == Cell.WATER;
        boolean swim = player.isInWater() && to.y() >= feet.y()
                && (surfacing > 0 || player.horizontalCollision || (deep && player.getY() < feet.y() + 0.35));
        boolean dive = player.isInWater() && to.y() < feet.y();
        boolean hop = flat > 5.5 && camera.facing(6) && player.isSprinting() && player.onGround()
                && grid.cell(feet.add(0, 2, 0)) == Cell.OPEN;
        keys.keyJump.setDown(stepUp || swim || hop);
        keys.keyShift.setDown(dive);
    }

    /** How far the route carries straight on without going down, from here: room to break into a run. */
    private double runway(Pos to) {
        LocalPlayer player = mc.player;
        double dx = to.x() + 0.5 - player.getX(), dz = to.z() + 0.5 - player.getZ();
        double heading = Math.atan2(dz, dx), far = Math.hypot(dx, dz);
        for (int i = index + 1; i < Math.min(path.size(), index + 6); i++) {
            Pos a = path.get(i - 1), b = path.get(i);
            double turn = Math.atan2(b.z() - a.z(), b.x() - a.x()) - heading;
            if (b.y() < a.y() || Math.abs(Math.IEEEremainder(turn, Math.PI * 2)) > 0.5) break;
            far += Math.hypot(b.x() - a.x(), b.z() - a.z());
        }
        return far;
    }

    /** Returns true while this tick is spent on mining work that needs no path. */
    private boolean mineTick(WorldGrid grid, Pos feet) {
        // Note every vein block that has gone, including ones broken on the way, so their drops are fetched.
        for (Pos p : List.copyOf(vein)) {
            if (!p.equals(mineTarget) && !matches(grid.state(p).getBlock())) {
                loot.mined(p);
                oreMap.changed(p);
                vein.remove(p);
                veinStarted = true;
                lootWait = 12;
            }
        }
        for (Pos p : List.copyOf(struck)) {
            if (matches(grid.state(p).getBlock())) continue;
            struck.remove(p);
            if (!p.equals(mineTarget) && !vein.contains(p)) {
                loot.mined(p);
                oreMap.changed(p);
                lootWait = 12;
            }
        }
        if (mineTarget != null && !matches(grid.state(mineTarget).getBlock())) {
            loot.mined(mineTarget);
            oreMap.changed(mineTarget);
            lootWait = 12;
            vein.remove(mineTarget);
            veinStarted = true;
            deferred.clear();
            veinRetries = 0;
            loops = 0;
            // The new gap may expose nearby blocks that were out of reach.
            Pos mined = mineTarget;
            skipped.removeIf(p -> p.distance(mined) < 6);
            nextScan = 0;
            mineTarget = null;
            goal = null;
            path = List.of();
            replans = 0;
            bestGoalEstimate = Double.MAX_VALUE;
            return true;
        }
        // Only what we are mining for is ever fetched.
        Pos drop = loot.next(feet, Ores.drops(family(mineBlock)));
        if (drop != null && dangerous(drop)) {
            loot.giveUp();
            drop = null;
        }
        if (drop != null) {
            if (goal == null || !drop.equals(chasing)) {
                chasing = drop;
                goal = Goal.pickup(drop);
                path = List.of();
                replans = 0;
                bestGoalEstimate = Double.MAX_VALUE;
            }
            if (goal.reached(feet)) {
                nudge(drop);
                return true;
            }
            return false;
        }
        if (chasing != null) { // done collecting: go back to what we were doing
            chasing = null;
            goal = mineTarget == null ? null : veinGoal(grid);
            path = List.of();
            bestGoalEstimate = Double.MAX_VALUE;
        }
        // Nothing else is started until what we just broke loose has appeared, landed and has somewhere to go.
        if (lootWait > 0 || loot.falling() || (!roomForDrops() && loot.waiting())) {
            if (lootWait > 0) lootWait--;
            release(); // stand still rather than drift away from where the drop will be
            return true;
        }
        if (mineTarget != null && goal == null) goal = veinGoal(grid);
        if (mineTarget == null) {
            if (ticks >= nextScan) {
                Pos next = nextTarget(grid, feet);
                if (next == PENDING) {
                    release();
                    return true;
                }
                nextScan = ticks + 40;
                mineTarget = next;
                if (mineTarget != null) {
                    goal = veinGoal(grid);
                    waypoint = null;
                    cave = null;
                    pause = 4 + (int) (Math.random() * 6);
                    path = List.of();
                    miningTicks = 0;
                    replans = 0;
                    bestGoalEstimate = Double.MAX_VALUE;
                }
            }
            if (mineTarget == null) return !vein.isEmpty() || explore(feet);
        }
        if (Goal.submerged(grid, mineTarget)) {
            skip();
            return true;
        }
        // Every two seconds or so, at the next moment our feet are down (a sprinting player is often airborne).
        if (!veinStarted && ticks >= nextLook && mc.player.onGround() && blocking(mineTarget) != null) {
            if (reconsider(grid, feet)) nextLook = ticks + 40;
            if (mineTarget == null) return true;
        }
        // An ore already within arm's reach is taken on the spot, whichever vein it belongs to.
        if (mc.player.onGround() && blocking(mineTarget) != null) {
            Pos handy = veins.stream().flatMap(List::stream)
                    .filter(p -> p.distance(feet) <= 5 && matches(grid.state(p).getBlock()) && minable(grid, p)
                            && !(above(feet, p) && !Goal.safeBelow(grid, p)) && blocking(p) == null)
                    .findFirst().orElse(null);
            if (handy != null) {
                mineTarget = handy;
                vein.add(handy);
                miningTicks = 0;
                goal = veinGoal(grid);
            }
        }
        // Dunked on the way there: that says nothing about the ore. Keep travelling and surface.
        if (mc.player.isUnderWater()) return false;
        // A moment to look at a newly spotted block before heading off.
        if (pause > 0) {
            pause--;
            if (blocking(mineTarget) == null) lookAt(aimPoint(mineTarget));
            return true;
        }
        // Mining the floor out here would mean a fall: walk or build to another side instead.
        if (above(feet, mineTarget) && !Goal.safeBelow(grid, mineTarget)) return false;
        boolean steady = mc.player.onGround() || mc.player.isInWater();
        if (steady && blocking(mineTarget) != null) {
            // Another block of this vein may be in reach already; take it first.
            Pos here = feet;
            Pos handy = vein.stream()
                    .filter(p -> blocking(p) == null && grid.safeToMine(p)
                            && !(above(here, p) && !Goal.safeBelow(grid, p)))
                    .min(Comparator.comparingDouble(p -> p.distance(here))).orElse(null);
            if (handy != null) {
                mineTarget = handy;
                deferred.remove(handy);
                miningTicks = 0;
            }
        }
        boolean visible = blocking(mineTarget) == null;
        if (steady && !visible && goal.reached(feet) && miningTicks < 40
                && Math.hypot(feet.x() + 0.5 - mc.player.getX(), feet.z() + 0.5 - mc.player.getZ()) > 0.25) {
            miningTicks++;
            nudge(feet);
            return true;
        }
        if (steady && (visible || goal.reached(feet))) {
            Pos inTheWay = blocking(mineTarget);
            boolean stuck = ++miningTicks > 400
                    || mineTarget.equals(inTheWay)
                    || (inTheWay != null && !(mayDig() && grid.safeToBreak(inTheWay)));
            if (stuck) {
                skip();
            } else {
                dig(grid, inTheWay == null ? mineTarget : inTheWay);
                lastProgress = ticks;
            }
            return true;
        }
        return false;
    }

    private static boolean above(Pos p, Pos block) {
        return p.x() == block.x() && p.z() == block.z() && p.y() > block.y();
    }

    private Goal veinGoal(WorldGrid grid) {
        List<Pos> open = vein.stream().filter(p -> !deferred.contains(p)).toList();
        return mineGoal(grid, open.isEmpty() ? List.of(mineTarget) : open);
    }

    private void skip() {
        LOG.info("Skipping {} from {} (in water: {}, goal reached: {}, digging ticks: {})", mineTarget,
                mc.player.blockPosition().toShortString(), mc.player.isInWater(),
                goal != null && goal.reached(new Pos(mc.player.getBlockX(), mc.player.getBlockY(),
                        mc.player.getBlockZ())), miningTicks);
        (vein.contains(mineTarget) ? deferred : skipped).add(mineTarget);
        mineTarget = null;
        goal = null;
        path = List.of();
        miningTicks = 0;
        nextScan = ticks + 15;
    }

    /** Tunnelling is allowed when switched on, or to finish a vein that was already started. */
    private boolean mayDig() {
        return allowDigging || (task == Task.MINE && veinStarted && mineTarget != null && vein.contains(mineTarget));
    }

    /** Stone and deepslate forms of an ore count as the same thing. */
    private boolean matches(Block block) {
        return wanted().contains(block);
    }

    private Set<Block> wanted = Set.of();
    private Block wantedFor;

    private Set<Block> wanted() {
        if (wantedFor != mineBlock) {
            wantedFor = mineBlock;
            String kind = family(mineBlock);
            wanted = BuiltInRegistries.BLOCK.stream().filter(b -> family(b).equals(kind))
                    .collect(java.util.stream.Collectors.toSet());
        }
        return wanted;
    }

    private static String family(Block block) {
        return BuiltInRegistries.BLOCK.getKey(block).toString().replace(":deepslate_", ":");
    }

    /**
     * Once a vein is chosen it is the only thing mined until it is finished or proves unreachable.
     * Its blocks are fixed at that moment, so nothing else can pull the player away.
     */
    private Pos nextTarget(WorldGrid grid, Pos feet) {
        if (!vein.isEmpty()) {
            vein.removeIf(p -> !matches(grid.state(p).getBlock()) || !grid.safeToMine(p) || Goal.submerged(grid, p)
                    || dangerous(p));
            if (!vein.isEmpty() && deferred.containsAll(vein)) {
                if (veinRetries++ < 3) {
                    deferred.clear();
                } else {
                    say("Couldn't reach the last " + vein.size() + " of that vein.");
                    abandoned.addAll(vein);
                    vein.clear();
                }
            }
            if (!vein.isEmpty()) {
                return vein.stream().filter(p -> !deferred.contains(p))
                        .min(Comparator.comparingDouble(p -> p.distance(feet))).orElse(null);
            }
        }

        Pos found = findTarget(grid, feet, List.of());
        if (found == null || found == PENDING) return found;
        veinStarted = false;
        veinRetries = 0;
        deferred.clear();
        // Every matching block that touches the vein, or sits one block away from it.
        ArrayDeque<Pos> queue = new ArrayDeque<>(List.of(found));
        Set<Pos> seen = new HashSet<>(queue);
        while (!queue.isEmpty() && vein.size() < 128) {
            Pos p = queue.poll();
            vein.add(p);
            for (int x = -2; x <= 2; x++) {
                for (int y = -2; y <= 2; y++) {
                    for (int z = -2; z <= 2; z++) {
                        Pos n = p.add(x, y, z);
                        if (seen.add(n) && matches(grid.state(n).getBlock())) queue.add(n);
                    }
                }
            }
        }
        return found;
    }

    /** Nothing in the loaded area: walk a widening square spiral and keep looking. */
    private boolean explore(Pos feet) {
        Integer best = Ores.bestY(family(mineBlock));
        if (cave != null && goal != null && goal.reached(feet)) {
            visitedCaves.add(cave);
            cave = null;
            goal = null;
            caveFails = 0;
        }
        boolean ore = family(mineBlock).endsWith("_ore") || family(mineBlock).endsWith("ancient_debris");
        if (ore && cave == null && waypoint == null && caveFails < 6 && ticks % 40 == 0) {
            cave = findCave(new WorldGrid(mc.level), feet);
            if (cave != null) goal = null;
        }
        if (cave != null) {
            if (goal == null) {
                goal = Goal.near(cave, 3);
                path = List.of();
                replans = 0;
                bestGoalEstimate = Double.MAX_VALUE;
            }
            return false;
        }
        if (range == 0) {
            if (ticks % 600 == 0) say("Nothing reachable nearby. Waiting; raise Range to travel.");
            skipped.removeIf(p -> ticks % 600 == 0);
            return true;
        }
        // Space the legs so that neighbouring loops see overlapping terrain.
        int spacing = 96; // targets are only taken within MAX_TARGET_DISTANCE, so keep the loops close
        if (waypoint != null && goal != null && goal.reached(feet)) {
            waypoint = null;
            goal = null;
            failedWaypoints = 0;
        }
        if (waypoint == null) {
            waypoint = spiral.next();
            if ((long) waypoint.ring() * spacing > range * 16L) {
                say("Searched out to " + range + " chunks. Starting the search again.");
                spiral = new Spiral();
                waypoint = null;
                skipped.clear();
                visitedCaves.clear();
                return true;
            }
            goal = null;
        }
        if (goal == null) {
            int x = origin.x() + waypoint.x() * spacing, z = origin.z() + waypoint.z() * spacing;
            if (best != null && allowDigging) {
                // Travel at the height where this ore is commonest, tunnelling where there is no cave.
                int y = best;
                if (mc.level.getChunkSource().hasChunk(x >> 4, z >> 4)) {
                    // Never above the ground: high ores are only found where the land is that high.
                    y = Math.min(y, mc.level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 5);
                }
                goal = Goal.level(x, z, y, 16);
            } else {
                goal = Goal.column(x, z, 16);
            }
            path = List.of();
            replans = 0;
            bestGoalEstimate = Double.MAX_VALUE;
        }
        return false;
    }

    /**
     * An unvisited cave or ravine within 8 chunks, favouring ones near the ore's best height with
     * little rock in the way.
     */
    private Pos findCave(WorldGrid grid, Pos feet) {
        Pos best = null;
        double bestScore = Double.MAX_VALUE;
        Integer level = Ores.bestY(family(mineBlock));
        for (int x = feet.x() - 128; x <= feet.x() + 128; x += 4) {
            for (int z = feet.z() - 128; z <= feet.z() + 128; z += 4) {
                if (!mc.level.getChunkSource().hasChunk(x >> 4, z >> 4)) continue;
                // The land around counts too, or the floor of an open ravine would look like the surface.
                int top = mc.level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
                for (int[] side : new int[][] {{12, 0}, {-12, 0}, {0, 12}, {0, -12}}) {
                    int sx = x + side[0], sz = z + side[1];
                    if (mc.level.getChunkSource().hasChunk(sx >> 4, sz >> 4)) {
                        top = Math.max(top, mc.level.getHeight(Heightmap.Types.WORLD_SURFACE, sx, sz));
                    }
                }
                top -= 8;
                for (int y = mc.level.getMinY() + 6; y < top; y += 2) {
                    Pos p = new Pos(x, y, z);
                    if (grid.cell(p) != Cell.OPEN || grid.cell(p.up()) != Cell.OPEN
                            || grid.cell(p.down()) != Cell.SOLID) continue;
                    if (dangerous(p)) continue;
                    double d = p.distance(feet);
                    if (d >= bestScore || visitedCaves.stream().anyMatch(v -> v.distance(p) < 24)) continue;
                    if (level != null && level < 60 && Math.abs(y - level) > 40) continue;
                    double score = d + 3 * Goal.solidBetween(grid, feet.up(), p, 30)
                            + (level == null ? 0 : Math.abs(y - level));
                    if (score < bestScore) {
                        best = p;
                        bestScore = score;
                    }
                }
            }
        }
        return best;
    }

    private boolean minable(WorldGrid grid, Pos p) {
        return !skipped.contains(p) && !abandoned.contains(p) && (allowDigging || exposed(grid, p))
                && grid.safeToMine(p) && !Goal.submerged(grid, p) && !dangerous(p);
    }

    /**
     * The cheapest ore to get to, counting walking, digging and building: every nearby candidate is given
     * to one search, and whichever it reaches first wins.
     */
    private Pos findTarget(WorldGrid grid, Pos feet, List<Pos> current) {
        if (picking != null && pickingFor.equals(current)) {
            if (!picking.isDone()) return PENDING;
            Choice choice = Search.take(picking);
            picking = null;
            if (choice == null || !minable(grid, choice.ore)) return PENDING;
            pickCost = choice.cost;
            oldCost = choice.oldCost;
            return choice.ore;
        }
        // Don't call it "nothing here" before the chunks around have been read.
        if (!oreMap.covers(MAX_TARGET_DISTANCE >> 4)) return PENDING;
        findVeins();
        List<Pos> open = veins.stream().flatMap(List::stream).filter(p -> minable(grid, p))
                .sorted(Comparator.comparingDouble(p -> p.distance(feet))).limit(64).toList();
        if (open.isEmpty()) {
            // Nothing left but ones skipped earlier: give them another chance now and then.
            if (!skipped.isEmpty() && ticks >= forgiveAt) {
                forgiveAt = ticks + 600;
                skipped.clear();
            }
            return null;
        }
        int blocks = allowBuilding ? Supplies.countBlocks(mc.player) : 0;
        boolean dig = allowDigging, digOld = mayDig(), noDiving = !mc.player.isUnderWater();
        Set<Pos> stuckAt = Set.copyOf(blockages.keySet());
        List<Pos> mobs = List.copyOf(survival.hostiles());
        List<Danger> avoid = List.copyOf(zones);
        pickingFor = current;
        picking = Search.run(() -> {
            BiPredicate<Pos, Pos> spotOk = (spot, ore) -> standable(grid, spot, ore);
            double before = Double.MAX_VALUE;
            if (!current.isEmpty()) {
                var old = new Pathfinder(grid, digOld, blocks, noDiving).threats(mobs).avoiding(avoid)
                        .find(feet, new Targets(grid, current, spotOk), 40000, 80);
                if (old.complete()) before = old.cost();
            }
            Targets targets = new Targets(grid, open, spotOk);
            for (boolean exact : new boolean[] {true, false}) {
                var finder = new Pathfinder(grid, dig, blocks, noDiving).blockages(stuckAt).threats(mobs)
                        .avoiding(avoid);
                var result = (exact ? finder.exact() : finder).find(feet, targets, 100000, 120);
                if (result.complete()) {
                    Pos end = result.path().get(result.path().size() - 1);
                    return new Choice(targets.from(end), result.cost(), before);
                }
            }
            // No complete route yet: head for the closest and work it out on the way.
            return new Choice(open.get(0), Double.MAX_VALUE, before);
        });
        return PENDING;
    }

    private record Choice(Pos ore, double cost, double oldCost) {}

    /** Stands for "still thinking". Compared by identity. */
    private static final Pos PENDING = new Pos(0, Integer.MIN_VALUE, 0);
    private Future<Choice> picking;
    private List<Pos> pickingFor = List.of();
    private double oldCost;

    /**
     * Before the vein is started, switch if something far easier has come into view or range. False while
     * still working that out.
     */
    private boolean reconsider(WorldGrid grid, Pos feet) {
        List<Pos> current = List.copyOf(vein);
        Pos better = findTarget(grid, feet, current);
        if (better == PENDING) return false;
        if (better == null || current.contains(better) || pickCost == Double.MAX_VALUE) return true;
        // Well ahead only, so we don't dither between two that are about as good.
        if (oldCost != Double.MAX_VALUE && (pickCost > oldCost * 0.6 || oldCost - pickCost < 6)) return true;
        LOG.info("Switching from {} to {}, which is much easier to reach", mineTarget, better);
        vein.clear();
        mineTarget = null;
        goal = null;
        path = List.of();
        nextScan = 0;
        return true;
    }

    private boolean standable(WorldGrid grid, Pos spot, Pos ore) {
        // Not under water, not while afloat, and never on top of a block with a long drop or lava under it.
        return grid.cell(spot.up()) != Cell.WATER
                && !(grid.cell(spot) == Cell.WATER && grid.cell(spot.down()) == Cell.WATER)
                && !(above(spot, ore) && !Goal.safeBelow(grid, ore));
    }

    /** Stand anywhere from which one of these blocks can be mined safely. */
    private Goal mineGoal(WorldGrid grid, List<Pos> ores) {
        List<Goal> goals = new ArrayList<>();
        for (Pos ore : ores) goals.add(Goal.mine(grid, ore, p -> standable(grid, p, ore)));
        return Goal.any(goals);
    }

    private static boolean exposed(WorldGrid grid, Pos p) {
        Pos[] around = {p.up(), p.down(), p.add(1, 0, 0), p.add(-1, 0, 0), p.add(0, 0, 1), p.add(0, 0, -1)};
        for (Pos n : around) {
            Cell c = grid.cell(n);
            if (c == Cell.OPEN || c == Cell.WATER) return true;
        }
        return false;
    }

    /** The point on a block to look at: the near side, at middle height. */
    private Vec3 aimPoint(Pos p) {
        Vec3 eye = mc.player.getEyePosition();
        int hash = p.hashCode() * 0x9E3779B1;
        double a = ((hash >>> 8 & 255) / 255.0 - 0.5) * 0.2, b = ((hash >>> 20 & 255) / 255.0 - 0.5) * 0.2;
        return new Vec3(Math.max(p.x() + 0.15, Math.min(eye.x + a, p.x() + 0.85)), p.y() + 0.5 + b,
                Math.max(p.z() + 0.15, Math.min(eye.z - a, p.z() + 0.85)));
    }

    /** Null if the block is in reach and in sight, otherwise what is in front (or itself if too far). */
    Pos blocking(Pos p) {
        Vec3 eye = mc.player.getEyePosition(), point = aimPoint(p);
        if (eye.distanceTo(point) > mc.player.blockInteractionRange() - 0.2) return p;
        BlockHitResult hit = mc.level.clip(new ClipContext(eye, point, ClipContext.Block.OUTLINE,
                ClipContext.Fluid.NONE, mc.player));
        if (hit.getType() != HitResult.Type.BLOCK) return null;
        BlockPos at = hit.getBlockPos();
        Pos seen = new Pos(at.getX(), at.getY(), at.getZ());
        return seen.equals(p) ? null : seen;
    }

    /** Aim at a block and hold attack, only while the crosshair is really on that block. */
    void dig(WorldGrid grid, Pos p) {
        LocalPlayer player = mc.player;
        var state = grid.state(p);
        if (task == Task.MINE && matches(state.getBlock())) struck.add(p);
        int slot = player.getInventory().getSelectedSlot();
        float speed = player.getMainHandItem().getDestroySpeed(state);
        for (int i = 0; i < 36; i++) {
            float other = player.getInventory().getItem(i).getDestroySpeed(state);
            if (other > speed) {
                slot = i;
                speed = other;
            }
        }
        if (player.getMainHandItem().getDestroySpeed(state) < speed) {
            Supplies.select(mc, slot);
            return; // start once the tool is in hand
        }

        // A creature's body between us and the block takes the swing instead.
        if (mc.hitResult instanceof EntityHitResult entity && !(entity.getEntity() instanceof Enemy)) {
            if (++blocked > 60 && p.equals(mineTarget)) {
                blocked = 0;
                skip();
                return;
            }
        } else {
            blocked = 0;
        }
        // Never break the ore itself with something that would leave no drop.
        if (task == Task.MINE && matches(state.getBlock()) && !player.hasInfiniteMaterials()
                && !canHarvest(state.getBlock())) {
            return;
        }
        boolean onIt = mc.hitResult instanceof BlockHitResult seen && seen.getType() == HitResult.Type.BLOCK
                && seen.getBlockPos().equals(WorldGrid.toBlock(p));
        holdingKeys = true;
        if (!onIt) lookAt(aimPoint(p));
        if (mc.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
                && hit.getBlockPos().equals(WorldGrid.toBlock(p))) {
            mc.options.keyAttack.setDown(true);
        }
        // Stay afloat while mining from water.
        if (player.isUnderWater()) mc.options.keyJump.setDown(true);
    }

    /** Returns true while eating, which pauses everything else. */
    private boolean eat(LocalPlayer player) {
        int hunger = player.getFoodData().getFoodLevel();
        boolean hungry = hunger <= 14 || (hunger < 18 && player.getHealth() < player.getMaxHealth());
        // Once started, keep the button held until the bite is finished.
        if (!hungry && !(eating && player.isUsingItem())) {
            eating = false;
            return false;
        }
        if (!player.isUsingItem() && !Supplies.hold(mc, Supplies::food)) {
            eating = false;
            return false;
        }
        if (!player.isUsingItem() && !Supplies.food(player.getMainHandItem())) return true;
        eating = true;
        holdingKeys = true;
        // Look straight up so the use button can't open or plant anything in front.
        if (usableInFront()) {
            camera.look(player.getYRot(), -90);
            return true; // look away before using
        }
        if (player.isUnderWater()) mc.options.keyJump.setDown(true);
        mc.options.keyUse.setDown(true);
        return true;
    }

    private boolean usableInFront() {
        if (mc.hitResult == null || mc.hitResult.getType() == HitResult.Type.MISS) return false;
        if (!(mc.hitResult instanceof BlockHitResult hit)) return true; // an entity
        var state = mc.level.getBlockState(hit.getBlockPos());
        return state.hasBlockEntity() || state.getBlock() == Blocks.CRAFTING_TABLE
                || state.getBlock() == Blocks.FARMLAND || state.getBlock() == Blocks.SOUL_SAND;
    }

    /**
     * Lay the block the next step stands on, looking at the face it is placed against.
     * Bridging backs up to the edge while sneaking; pillaring looks down and jumps.
     */
    private void build(WorldGrid grid, Pos from, Pos to) {
        LocalPlayer player = mc.player;
        if (!allowBuilding || !Supplies.hold(mc, Supplies::building) || ++buildTicks > 100) {
            if (buildTicks > 100) WorldGrid.UNPLACEABLE.add(to.down());
            path = List.of();
            buildTicks = 0;
            return;
        }
        if (!Supplies.building(player.getMainHandItem())) return;
        holdingKeys = true;
        // A block can't go where a body already is.
        Entity occupant = occupant(to.down());
        if (occupant != null) {
            if (++noRoom > 40) {
                blockages.put(to, ticks + 600);
                path = previousRoute = List.of();
                noRoom = 0;
            } else if (occupant instanceof Enemy && player.getAttackStrengthScale(0) >= 0.95F
                    && player.distanceTo(occupant) < player.entityInteractionRange()) {
                lookAt(occupant.getBoundingBox().getCenter());
                mc.gameMode.attack(player, occupant);
                player.swing(InteractionHand.MAIN_HAND);
            }
            return;
        }
        noRoom = 0;
        boolean step = to.y() > from.y() && (to.x() != from.x() || to.z() != from.z());
        boolean pillar = to.y() > from.y() && !step;
        BlockPos support = WorldGrid.toBlock(step ? to.add(0, -2, 0) : from.down());
        Direction face = pillar || step ? Direction.UP
                : to.x() > from.x() ? Direction.EAST : to.x() < from.x() ? Direction.WEST
                : to.z() > from.z() ? Direction.SOUTH : Direction.NORTH;

        if (step) {
            // Stay in our own cell, clear of where the block goes, and lay it on the ground ahead.
            double dx = from.x() + 0.5 - player.getX(), dz = from.z() + 0.5 - player.getZ();
            mc.options.keyShift.setDown(true);
            if (Math.hypot(dx, dz) > 0.2) {
                camera.look(yawTo(dx, dz), 60);
                if (camera.facing(20)) mc.options.keyUp.setDown(true);
                return;
            }
            lookAt(Vec3.atCenterOf(support).add(0, 0.5, 0));
        } else if (pillar) {
            double dx = from.x() + 0.5 - player.getX(), dz = from.z() + 0.5 - player.getZ();
            if (Math.hypot(dx, dz) > 0.2 && player.onGround()) {
                camera.look(yawTo(dx, dz), 60);
                if (!camera.facing(20)) return;
                mc.options.keyShift.setDown(true);
                mc.options.keyUp.setDown(true);
                return;
            }
            camera.look(player.getYRot(), 90);
            if (player.getXRot() < 80) return;
            mc.options.keyJump.setDown(true);
            if (player.getY() < from.y() + 1.05) return;
        } else {
            // How far the player is past the middle of the support block, toward the gap.
            double past = (player.getX() - (from.x() + 0.5)) * face.getStepX()
                    + (player.getZ() - (from.z() + 0.5)) * face.getStepZ();
            mc.options.keyShift.setDown(true); // sneaking stops us walking off the edge
            if (past < 0.62) {
                double dx = from.x() + 0.5 + face.getStepX() * 0.75 - player.getX();
                double dz = from.z() + 0.5 + face.getStepZ() * 0.75 - player.getZ();
                // Face away from the direction of travel and walk backwards, looking down.
                camera.look(yawTo(-dx, -dz), 78);
                if (!camera.facing(10)) return;
                mc.options.keyDown.setDown(true);
                return;
            }
            lookAt(Vec3.atCenterOf(support).add(face.getStepX() * 0.5, 0, face.getStepZ() * 0.5));
        }

        // Only place once the crosshair is really on the right face.
        if (ticks < nextPlace || !(mc.hitResult instanceof BlockHitResult hit)
                || hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(support)
                || hit.getDirection() != face) {
            return;
        }
        mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
        if (task != Task.BUILD) WorldGrid.PLACED.add(new Pos(to.x(), to.y() - 1, to.z()));
        player.swing(InteractionHand.MAIN_HAND);
        nextPlace = ticks + 4;
    }

    /** Another creature or vehicle whose body overlaps this block space. */
    private Entity occupant(Pos p) {
        for (Entity e : mc.level.getEntities(mc.player, new AABB(WorldGrid.toBlock(p)))) {
            if (!(e instanceof ItemEntity) && e.blocksBuilding) return e;
        }
        return null;
    }

    static float yawTo(double dx, double dz) {
        return (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90);
    }

    void lookAt(Vec3 point) {
        Vec3 eye = mc.player.getEyePosition();
        double dx = point.x - eye.x, dy = point.y - eye.y, dz = point.z - eye.z;
        camera.look(yawTo(dx, dz), (float) -Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz))));
        holdingKeys = true;
    }

    /** Red box on the current target, yellow on the rest of the vein; visible through walls. */
    private static final int[] VEIN_COLOURS = {0xFFFFD000, 0xFF30D0FF, 0xFF50FF60, 0xFFFF60E0, 0xFFFF9030,
            0xFFFFFFFF};

    /** Every known ore within reach of the search, buried or not, grouped into veins, nearest first. */
    private void findVeins() {
        veins = Veins.group(oreMap.nearest(here(), MAX_TARGET_DISTANCE, 400));
    }

    private Pos here() {
        BlockPos me = mc.player.blockPosition();
        return new Pos(me.getX(), me.getY(), me.getZ());
    }

    private record Outline(List<Pos> blocks, AABB box, int colour) {}

    /** The nearest ores get a box each; veins further off share one box, so there is never much to draw. */
    private List<Outline> outlines = List.of();
    private static final int BOXED_ORES = 64, BOXED_VEINS = 64;

    private void drawOres() {
        if (task != Task.MINE) return;
        Set<Block> kinds = wanted();
        oreMap.tick(state -> kinds.contains(state.getBlock()));
        if (ticks % 20 == 1) findVeins();
        if (ticks % 10 == 2) outline();
        Vec3 eye = mc.player.getEyePosition();
        Vec3 origin = eye.add(mc.player.getViewVector(1.0F)).add(0, -0.3, 0);
        try (var scope = mc.collectPerTickGizmos()) {
            int lines = 0;
            for (Outline outline : outlines) {
                Pos first = outline.blocks.get(0);
                if (outline.box != null) {
                    Gizmos.cuboid(outline.box, GizmoStyle.stroke(outline.colour)).setAlwaysOnTop();
                } else {
                    for (Pos p : outline.blocks) {
                        BlockPos block = WorldGrid.toBlock(p);
                        // Remembered ores in unloaded chunks stay drawn; mined ones don't.
                        if (p.equals(mineTarget) || mc.level.getChunkSource().hasChunk(p.x() >> 4, p.z() >> 4)
                                && !matches(mc.level.getBlockState(block).getBlock())) continue;
                        Gizmos.cuboid(block, GizmoStyle.stroke(outline.colour)).setAlwaysOnTop();
                    }
                }
                if (lines++ < 8) {
                    Gizmos.line(origin, Vec3.atCenterOf(WorldGrid.toBlock(first)), outline.colour).setAlwaysOnTop();
                }
            }
            if (mineTarget != null) {
                Gizmos.cuboid(WorldGrid.toBlock(mineTarget), GizmoStyle.stroke(0xFFFF3030, 4.0F)).setAlwaysOnTop();
            }
        }
    }

    private void outline() {
        List<Outline> next = new ArrayList<>();
        int single = 0, shared = 0;
        for (List<Pos> group : Veins.group(oreMap.nearest(here(), Double.MAX_VALUE, 600))) {
            int colour = VEIN_COLOURS[Math.floorMod(group.get(0).hashCode(), VEIN_COLOURS.length)];
            if (group.stream().allMatch(p -> abandoned.contains(p) || skipped.contains(p) || dangerous(p))) {
                colour = 0xFF808080;
            }
            if (single < BOXED_ORES) {
                List<Pos> few = group.subList(0, Math.min(group.size(), BOXED_ORES - single));
                single += few.size();
                next.add(new Outline(List.copyOf(few), null, colour));
            } else if (shared++ < BOXED_VEINS) {
                AABB box = new AABB(WorldGrid.toBlock(group.get(0)));
                for (Pos p : group) box = box.minmax(new AABB(WorldGrid.toBlock(p)));
                next.add(new Outline(group, box, colour));
            }
        }
        outlines = next;
    }

    /**
     * The route ahead, after Baritone: a see-through line that fades into the distance, boxes on what will
     * be broken (red) or placed (green), and a marker where it ends.
     */
    private void drawRoute() {
        if (task == Task.IDLE || path.isEmpty() || index >= path.size()) return;
        WorldGrid grid = new WorldGrid(mc.level);
        try (var scope = mc.collectPerTickGizmos()) {
            Vec3 from = mc.player.position().add(0, 0.15, 0);
            int last = Math.min(path.size(), index + 48);
            for (int i = Math.max(1, index); i < last; i++) {
                Pos p = path.get(i), before = path.get(i - 1);
                Vec3 to = new Vec3(p.x() + 0.5, p.y() + 0.15, p.z() + 0.5);
                int ahead = i - index;
                int alpha = ahead < 24 ? 0xFF : Math.max(0x30, 0xFF - (ahead - 24) * 9);
                Gizmos.line(from, to, alpha << 24 | 0xFF2020, 5.0F).setAlwaysOnTop();
                from = to;
                if (ahead >= 16) continue;
                for (int y = Math.max(p.y(), before.y()) + 1; y >= p.y(); y--) {
                    Pos cell = new Pos(p.x(), y, p.z());
                    if (grid.cell(cell) == Cell.SOLID) {
                        Gizmos.cuboid(WorldGrid.toBlock(cell), GizmoStyle.stroke(0xFFFF6020, 2.5F)).setAlwaysOnTop();
                    }
                }
                if (p.y() >= before.y() && grid.cell(before) != Cell.WATER && grid.cell(p) != Cell.WATER
                        && grid.cell(p.down()) == Cell.OPEN) {
                    Gizmos.cuboid(WorldGrid.toBlock(p.down()), GizmoStyle.stroke(0xFF30FF30, 2.5F)).setAlwaysOnTop();
                }
            }
            Pos end = path.get(path.size() - 1);
            Gizmos.cuboid(WorldGrid.toBlock(end), GizmoStyle.stroke(0xFF30FF30, 3.0F)).setAlwaysOnTop();
        }
    }

    /** Only releases keys this mod pressed, so manual play is never affected. */
    void press(KeyMapping key) {
        holdingKeys = true;
        key.setDown(true);
    }

    private void release() {
        camera.rest();
        if (!holdingKeys) return;
        mc.options.keySprint.setDown(false);
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyJump.setDown(false);
        mc.options.keyShift.setDown(false);
        mc.options.keyAttack.setDown(false);
        mc.options.keyUse.setDown(false);
        holdingKeys = false;
    }
}
