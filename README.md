# PathPilot

A Baritone-style pathfinder and auto-miner for Minecraft Java 1.21.11 (Fabric), run entirely from a menu and two keys.

**Status:** builds successfully and the pathfinding core is tested. It has not yet been tried in game.

## Build
Needs JDK 21 and Gradle 9.8.0: run `gradle build`, then take the jar from `build/libs/`.
No local tools: upload this folder's contents (including `.github`) to a new GitHub repository,
wait for the Actions run to finish, then download the jar from the Releases page.

## Install
Install Fabric Loader for 1.21.11, then put the PathPilot jar and Fabric API in your `mods` folder.

## Use
- **B** opens the menu. **N** stops immediately. Both can be rebound in Controls.
- Go to typed coordinates or the block you're looking at.
- Mine: look at a block, press B, click Mine. It keeps finding more of that type within 32 blocks.
- Follow the nearest player, or set and return to a home point (kept until you leave the world).
- Digging is OFF by default. Turn it on to let it tunnel (needed to reach buried ore).

It stops if you take damage. Keep the game window focused, or digging won't register.

## Not included (Baritone has these)
Bridging and pillaring, building schematics, farming, elytra flight, parkour jumps, long-range cached maps,
and opening doors. It can also find blocks you couldn't see, because it reads all loaded chunks.

Many servers ban automation and x-ray style searching. Use it in singleplayer or where it's allowed.
