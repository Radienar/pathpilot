# PathPilot

A Baritone-style pathfinder and auto-miner for Minecraft Java 1.21.11 (Fabric), run entirely from a menu and two keys.

**Status:** the pathfinding and combat rules are unit tested, and a set of scenarios is played in a real Minecraft
client on every push (see `src/gametest`). Those use small flat test arenas, so natural caves are less proven.

## Build
Needs JDK 25 and Gradle 9.8.0: run `gradle build`, then take the jar from `build/libs/`.
No local tools: upload this folder's contents (including `.github`) to a new GitHub repository,
wait for the Actions run to finish, then download the jar from the Releases page.

## Install
Install Fabric Loader for 1.21.11, then put the PathPilot jar and Fabric API in your `mods` folder.

## Use
- **B** opens the menu. **N** stops immediately. Both can be rebound in Controls.
- Go to typed coordinates or the block you're looking at.
- Mine: pick any block from the searchable list, or look at one and click Mine. It finishes each connected vein, digging to reach the rest of it even with digging off.
- Follow the nearest player, or set and return to a home point (remembered per world until you close the game).
- Digging is ON by default so it can tunnel to buried ore. Turn it off to mine only exposed blocks.

Keep the game window focused, or turn AFK mode on, which stops single player pausing when you switch away.

## The path line
While it runs, a red line shows the route ahead, fading in the distance and visible through walls. Orange boxes
are blocks it will break, small green boxes where it will place one, and a green box marks where the route ends.
Turn it off with "Path line" in the menu. The idea follows Baritone's path display; the code is PathPilot's own.

## AFK mode (long unattended mining)
1. Put a chest or barrel down, stand within 5 blocks of it and click Set home. A double chest holds more.
2. Optionally put spare pickaxes, food and torches in it.
3. Turn AFK mode on, then pick what to mine.

It then:
- unloads into the chest when the inventory is full, takes pickaxes, food and torches it is short of, and carries
  on. It keeps tools, armour, food, torches, up to two stacks of building blocks and a little crafting material;
- respawns after a death, goes back for its things if they are within 300 blocks, and resumes
  (it stays stopped after more than 3 deaths in about an hour);
- rejoins the server after a kick or dropped connection, waiting longer each time, up to 30 tries;
- stops for good when you press STOP or N, or leave to the title screen yourself.

It can't protect you from everything, and it stops if the chest is full or missing. Many servers ban AFK
automation, so check the rules first.

## Water, food, building
- Ores that would have to be mined underwater are skipped, and mining routes don't dive.
- Auto eat uses food from your inventory when hunger is low. It never eats harmful food or golden apples.
- Building bridges and pillars with dirt, cobblestone, stone-type blocks or planks. It never bridges over lava.
- Targeted ores get a red box; the rest of the vein gets yellow boxes.

## Fighting and danger
It puts on armour, holds a shield in the off hand and uses your best sword or axe.
- Creepers: one hit, step back, repeat. If one is about to blow and too close to outrun, it raises the shield.
- Skeletons and other shooters: closes in behind a raised shield, or uses a bow from range.
- Groups: fights from a narrow spot if there is one, otherwise backs away while hitting.
- Endermen: keeps its eyes down and leaves them alone unless they attack.
- Warden, ghast, guardians and the like, or when badly hurt: retreats. Eats a golden apple in an emergency.
- Escapes lava and fire, and swims up when short of air. It can still die, so watch it.

## Staying out of trouble
- It keeps out of reach of monster spawners, trial spawners and shriekers that can summon the warden, which
  covers dungeons, mineshaft spider nests, fortresses, strongholds, trial chambers and ancient cities that have them.
  Ores inside are shown grey. Structures with no such block (ocean monuments, outposts) are not recognised.
- It places torches in pitch dark, and won't place a block where a creature is standing.
- It won't mine an ore your tools can't collect. If it runs out of suitable tools, inventory space or food,
  it goes to your home point, or stops if none is set.

## Tools, drops and junk
- If your pickaxe breaks while mining, it crafts the same kind if you carry the materials (diamond in place of
  netherite). It uses a nearby crafting table or makes and places one, and takes back a table it placed.
  Starting a job with no suitable pickaxe, it crafts one first if you carry the materials.
- When a slot is needed and none is free, it drops junk, then building blocks beyond one stack
  (planks count as building blocks). It never drops other items. In AFK mode with a home set, it unloads instead.
- It waits for the drop from each targeted block it breaks and fetches it before starting anything else. A drop it
  can't reach is tried again twice, then left.
- Drop junk throws away only: gravel, sand, flint, calcite, clay, mud, soul sand/soil, dripstone, smooth basalt,
  amethyst blocks, sculk, odd dirt types, moss, rotten flesh, poisonous potatoes, spider eyes and seeds.

## Veins and targets
While mining, matching ores in all loaded chunks are tracked. The nearest 64 get a box each, coloured by vein,
and up to 64 veins further off get one box around the whole vein, which keeps drawing light. They update as you
dig, and stay marked after their chunk unloads. The current target is red.

## How routes are found
The route search follows the design of Baritone's (written afresh, not copied): it runs off the game thread,
costs moves by how long they take, takes the best partial route when it can't finish in time, and works out the
next stretch while you are still walking the current one. It does not do parkour jumps, ladders and vines,
water-bucket landings or elytra flight.
Grey boxes are ores it has given up on. Targets are picked within 64 blocks, one vein at a time.
A vein it gives up on is not picked again until you restart mining.

## How it gets there
- Digging and placing are priced together: digging by real mining time with your tools, placing as dearer
  (more so below 8 blocks). It takes the cheaper route, can lay a block and step up onto it, and digs back down its own pillars.
- The status line says when a route involves digging or building.
- With nothing in range it looks for caves and ravines, then tunnels at the ore's common height
  (diamond and redstone -54, gold -16, lapis 0, ancient debris 15, iron 16, copper 48; coal and emerald
  higher where the land allows).
- Only drops of what you are mining are walked to. The game itself still collects anything you happen to
  walk over. After a death in AFK mode it also goes back for your own things.
- It avoids doubling back, routes round spots where it got stuck, and abandons a vein if it starts circling.
- Routes keep clear of hostile mobs, and if it runs short of air it swims up.

## Building
Open the menu and choose the Build tab. Put .litematic, .schem, .schematic or structure .nbt files in
`.minecraft/schematics`.

- Place it: type coordinates for the lowest corner or nudge them a block at a time; turn and mirror it.
- **Preview** outlines it in the world first: blue to place, red wrong block, orange in the way (with
  "Clear air inside"). The line at the bottom counts each; click it to refresh.
- **Materials** lists what is still needed against what you carry, biggest shortage first.
- **Start building** works layer by layer from the bottom. Progress shows above the hotbar.
- **Resume last** picks the last build or area up again, also after restarting the game. Finished blocks are skipped.

On the Area tab:

- Set corners A and B, then **Mine out A to B**: it clears from the top down and plugs water and lava it
  meets with cobblestone, dirt, netherrack or similar.
- **Save A to B** writes the box to a new structure file you can build elsewhere.
- **Add supply chest**: when a build runs short, it walks to your chests and takes what it needs, plus food
  and a pickaxe if it has none. It only takes. Nothing is bought, and no server commands are used.

Not handled: fluids in schematics, block entity contents, entities. Containers are never broken.

## Range
The game only sends your client the chunks within render distance (32 at most). PathPilot searches all of those,
then walks a widening square spiral and keeps searching, out to the range set in the menu (default 500 chunks).
Covering that whole area takes many hours. Travel to typed coordinates works at any distance.
Digging is on by default. With it off, only ores with an exposed side are targeted, though buried ones are still marked.

## Not included (Baritone has these)
farming, elytra flight, parkour jumps, long-range cached maps,
and opening doors. It can also find blocks you couldn't see, because it reads all loaded chunks. A mod on your computer can't make a
server send more chunks, or show ores a server's anti-x-ray is hiding until digging reveals them.

Many servers ban automation and x-ray style searching. Use it in singleplayer or where it's allowed.
