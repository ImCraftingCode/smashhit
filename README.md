# SmashHit

SmashHit is a Paper plugin for handling player attacks and bringing some of the feel of **1.8.9 PvP** to modern Minecraft.

It keeps Paper in charge of the actual combat checks and damage. SmashHit sits in front of the normal packet handler, where it can apply an optional attack-rate limit or let another plugin approve or cancel an attack. It also has two PvP modes: Modern, which leaves Minecraft's combat alone, and Old School, which restores selected parts of the old combat system while keeping modern armour and equipment.

## What you need

- Paper 26.4.1
- Java 25

SmashHit uses Paper's APIs and Mojang-mapped server classes. It does not need ProtocolLib and is not intended for Spigot or Bukkit-only servers.

## Install

Build the plugin with Gradle:

```bash
gradle build
```

Copy the generated JAR from `build/libs/` into your server's `plugins` folder, then restart the server.

SmashHit creates `config.yml` the first time it runs.

## Choose your combat style

Modern PvP is the default. It leaves Minecraft's normal attack timing, damage calculations, reach checks and sweeping attacks alone.

Old School is inspired by Java 1.8.9. It is not a complete recreation of an old client or a rollback of modern equipment. The aim is to bring back the combat mechanics that matter while letting newer armour sets and weapons continue to work.

With Old School enabled, SmashHit:

- Removes the modern attack-strength recharge, so attacks are no longer held back by the normal cooldown.
- Stops sword sweep attacks from dealing their extra damage and hides the associated sweep particle and sound.
- Restores sprint-jump critical hits. The critical bonus is added to the weapon's modern attack damage; enchantment damage remains additive.
- Changes attack knockback so the target's existing horizontal velocity is not halved before the new attack impulse is applied. Modern knockback strength and resistance still matter.
- Sets the player's maximum no-damage window to 20 ticks, matching the old timing. Paper still decides whether an individual hit is accepted.
- Lets the currently held main-hand sword block when the player uses it. This uses modern item components to request the BLOCK hand animation and apply the old-style damage reduction.

Your modern armour, armour toughness, weapon attributes, enchantments and custom damage attributes are kept. SmashHit does not replace those systems with pre-1.9 equipment calculations.

There are limits to what a server plugin can reproduce. The block animation comes from the modern client, so it will not look exactly like the original 1.8 animation. The client's own swing and miss behaviour is also still controlled by the client.

You can change modes while the server is running. The change applies to everyone online and is saved to the config:

```text
/smashhit pvp legacy
/smashhit pvp modern
/smashhit pvp
/smashhit status
```

The first two commands select a mode directly. The third toggles between them. Modern mode removes the temporary Old School changes and restores the previous attack-speed and no-damage settings.

## Attack handling

SmashHit forwards accepted attack packets straight to Paper's normal packet handler. It does not add another scheduler hop or run a separate damage system.

Paper remains responsible for checking the target, reach, world border, game rules, item state and attack validity. It also handles damage calculations, Bukkit/Paper damage events and the resulting hit feedback.

That matters for hit feedback: SmashHit does not send a speculative hurt animation just because a player clicked. A swing is only an attempt; the server's normal damage pipeline decides whether the target was actually hurt.

### For other plugin developers

SmashHit provides an `AsyncPreAttackEvent` with the attacker's UUID and the target's entity ID. A listener can cancel the attack before it reaches Paper's packet handler.

This event runs on the network thread. Do not access live Bukkit entities, worlds, inventories or other server state from its callback. Use the normal synchronous Paper/Bukkit damage events for protection rules and damage handling.

The native attack path supports the entity types players can normally attack, including living mobs and supported non-living targets. Mob-initiated AI attacks are not player attack packets and are not handled by SmashHit.

## Configuration

A new installation uses these defaults:

```yaml
# Maximum accepted attack packets per second for each player.
# Set to 0 to leave packet-rate handling to Minecraft/Paper.
max-cps: 0

# false uses normal Minecraft combat.
# true enables the 1.8.9-inspired Old School mode.
legacy-pvp: false
```

A non-zero `max-cps` enables SmashHit's per-player token-bucket limiter. It can allow a brief burst, so it should be treated as a rate limit rather than a strict per-tick click cap.

SmashHit does not set a custom reach distance. Paper handles reach checks using the player's game mode, target hitbox and applicable item attributes. Three blocks is the familiar Survival baseline, but it is not a universal hard-coded limit in modern Minecraft.

The normal player attack-speed attribute starts at 4, which gives a five-tick recharge before item modifiers. Weapons and tools can change that value. Modern mode leaves those timings alone; Old School mode removes the recharge.

## Commands

All commands require the `smashhit.admin` permission, which is granted to operators by default.

| Command | What it does |
|---|---|
| `/smashhit status` | Shows the active PvP mode and packet-preprocessing state. |
| `/smashhit toggle` | Enables or disables packet preprocessing. |
| `/smashhit pvp [toggle|modern|legacy]` | Switches between Modern and Old School PvP. |
| `/smashhit reload` | Reloads `max-cps` and `legacy-pvp` from the config. |

Packet preprocessing and the PvP mode are separate settings. Disabling packet preprocessing does not switch combat modes.

## Building from source

The project uses Gradle, Paperweight userdev and Mojang mappings. To build and run the tests:

```bash
gradle build
```

The plugin JAR is written to `build/libs/`.
