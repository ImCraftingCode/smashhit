# SmashHit

SmashHit preprocesses player attack packets before Paper's native packet handler. It provides an asynchronous pre-attack cancellation hook and an optional packet-rate limit, then forwards accepted packets directly into Paper's ordered packet processor.

## Compatibility

- Paper 26.4.1
- Java 25
- Gradle with Paperweight userdev

This project uses Mojang-mapped server classes and Paper's channel pipeline. It does not require ProtocolLib.

## Vanilla defaults

A fresh configuration preserves vanilla combat timing and does not impose a SmashHit packet-rate cap:

- `legacy-pvp: false` leaves the native attack-speed attributes and attack-strength cooldown untouched.
- `max-cps: 0` disables SmashHit's custom packet-rate limiter.
- SmashHit does not impose its own reach value. Paper/Minecraft performs the native attack-range checks.

The Minecraft Wiki's Java Edition baseline is an entity interaction range of 3 blocks in Survival and other non-Creative modes, with Creative mode receiving a +2 block modifier (5 blocks total). Item attack-range components can define a different range, so 3 blocks should not be hardcoded as a universal limit.

The base player `attack_speed` attribute is 4. The held item can modify that value; the attack cooldown is calculated as 20 divided by the effective attack speed, in game ticks. At the unmodified base value of 4, that is 5 ticks (0.25 seconds). Weapons and tools with attack-speed modifiers have their own timings.

These values are reference baselines, not values SmashHit reimplements. Leaving combat validation to Paper preserves its native handling of game mode, attributes, item components, target hitboxes, and other combat rules.

## Attack processing

1. SmashHit installs a Netty inbound handler before Paper's `packet_handler` for each joining player.
2. It intercepts the decoded `ServerboundAttackPacket`.
3. If `max-cps` is non-zero, a per-player token bucket enforces that configured packet rate. The default value of 0 means no SmashHit rate cap.
4. `AsyncPreAttackEvent` is fired on the network thread with only the attacker's UUID and target entity ID. A listener may cancel the packet, but must not access Bukkit entities, worlds, inventories, or other live server state from this asynchronous callback.
5. Accepted attack packets are forwarded immediately to Paper's original connection handler. SmashHit does not add another scheduler hop or reorder the subsequent punch packet.
6. Paper handles entity lookup, world-border and reach validation, item checks, attack-strength checks, combat calculations, Bukkit damage events and the resulting client damage feedback.

## Hit feedback

SmashHit does not send an optimistic `ClientboundHurtAnimationPacket`. That packet could make a target appear hurt before the server has accepted damage.

Instead, the normal Minecraft damage pipeline sends its damage feedback when the native hit operation reports a successful damage operation. Attacks rejected by range checks, attackability, shields, invulnerability, cooldowns or cancelled damage events do not get SmashHit-generated fake hurt feedback.

The client still plays its own swing animation when the player clicks. That is an attack attempt, not confirmation of damage. Target hurt feedback comes from the server's authoritative damage result.

## PvP timing modes

Modern PvP is the default. With `legacy-pvp: false`, SmashHit leaves vanilla attack-speed attributes, attack-strength recharge, damage calculations and sweep behaviour untouched.

Old School is based on Java 1.8.9 combat behaviour, but deliberately retains modern equipment progression. When `legacy-pvp: true`, SmashHit applies the following server-side changes:

- **No attack-strength recharge:** a transient +1024 Attack Speed modifier keeps the attack-strength indicator effectively full. The modifier is removed when returning to Modern mode.
- **No sweep attacks:** secondary `ENTITY_SWEEP_ATTACK` damage is cancelled. Sweep particle and sound packets are filtered from the client connection, including when contained in a packet bundle.
- **1.8-style sprint criticals:** the missing sprint-jump critical bonus is restored by adding half of the attacker's effective `ATTACK_DAMAGE` attribute to the event's base damage. Modern weapon attributes remain the base; enchantment bonuses remain additive.
- **1.8-style attack knockback application:** modern knockback strength, weapon attributes and knockback resistance are retained, but the target's existing horizontal velocity is no longer halved when the attack impulse is applied. The native attacker-side sprint interruption and 0.6 horizontal momentum reduction are retained.
- **Hurt-resistance duration:** the player's maximum no-damage tick window is set to 20 ticks and restored to its previous value when leaving Old School mode. Paper continues to decide which hits are accepted during that window.
- **Sword blocking:** the currently held main-hand sword receives temporary `blocks_attacks` and `consumable` components. This requests the vanilla BLOCK hand animation and applies the 1.8 reduction formula `(1 + incoming damage) / 2` before modern armour processing. The sword is not damaged or consumed. Offhand swords and swords stored elsewhere in the inventory are not made into blocking items.

**Modern armour, armour toughness, armour sets, weapon attack attributes, enchantments, custom weapon damage attributes and the remaining native damage pipeline are preserved.** Old School changes the combat interactions around those systems; it does not replace them with pre-1.9 equipment calculations.

The implementation is server-side. Modern clients can display the BLOCK hand animation because SmashHit uses the modern item components, but exact 1.8 first-person rendering and every historical movement detail cannot be recreated without a client modification.

Administrators can switch modes while the server is running:

- `/smashhit pvp` or `/smashhit pvp toggle` — toggle between Modern and Old School.
- `/smashhit pvp modern` — select vanilla timing and combat.
- `/smashhit pvp legacy` — select the 1.8.9-inspired profile.
- `/smashhit status` — display the active PvP mode and packet-preprocessing state.

The command applies the change to all online players immediately and saves `legacy-pvp` to `config.yml`, so the selection persists after restart. The `/smashhit toggle` command remains separate and only controls packet preprocessing.

The native reach checks, damage events, armour/toughness calculations, weapon damage attributes and protection-plugin integration remain in Paper's damage pipeline. The maximum no-damage window is 20 ticks; this does not mean every attack in that entire period is ignored, as Paper retains its normal damage-acceptance rules.

The attack-speed modifier and temporary sword components are removed when returning to Modern mode or disabling the plugin. The sword blocking components are marked in the item's persistent data so SmashHit can remove only components it added, without overwriting a later component change made by another plugin.

The client still has its local miss timer when the crosshair is not on a valid target; a server plugin cannot remove that local guard without client-side code.

## Entity support

The native attack path supports the entity types vanilla players can attack, including living mobs and supported non-living targets. Mob-originated AI attacks are not player attack packets and are not processed by this feature.

Protection plugins should use the normal synchronous Paper/Bukkit damage events. The asynchronous pre-attack event is for packet-level policy only.

## Configuration

```yaml
# 0 disables SmashHit's custom packet-rate limiter.
max-cps: 0

# false preserves native Minecraft/Paper PvP; true enables the 1.8.9-inspired profile.
legacy-pvp: false
```

## Commands

- `/smashhit status`
- `/smashhit toggle` — enable or disable packet preprocessing.
- `/smashhit pvp [toggle|modern|legacy]` — switch PvP timing live.
- `/smashhit reload` — reload the configuration, including `legacy-pvp` and `max-cps`.

## Building

Run `gradle build`. The resulting plugin JAR is in `build/libs/`. The Gradle build uses Java 25 and Paperweight userdev with Mojang mappings.
