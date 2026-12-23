# SmashHit

SmashHit preprocesses player attack packets before Paper's native packet handler. It applies packet-rate policy and an asynchronous cancellation hook on the Netty event loop, then forwards accepted packets directly into Paper's ordered packet processor.

## Compatibility

- Paper 26.4.1
- Java 25
- Gradle with Paperweight userdev

This project uses Mojang-mapped server classes and Paper's channel pipeline. It does not require ProtocolLib.

## Attack processing

1. SmashHit installs a Netty inbound handler before Paper's `packet_handler` for each joining player.
2. It intercepts the decoded `ServerboundAttackPacket`.
3. A per-player token bucket enforces the configured maximum packet rate.
4. `AsyncPreAttackEvent` is fired on the network thread with only the attacker's UUID and target entity ID. A listener may cancel the packet, but must not access Bukkit entities, worlds, inventories, or other live server state from this asynchronous callback.
5. Accepted attack packets are forwarded immediately to Paper's original connection handler. SmashHit does not add another scheduler hop or reorder the subsequent punch packet.
6. Paper handles entity lookup, world-border and reach validation, item checks, attack-strength checks, combat calculations, Bukkit damage events and the resulting client damage feedback.

## Hit feedback

SmashHit does not send an optimistic `ClientboundHurtAnimationPacket`. That packet could make a target appear hurt before the server has accepted damage.

Instead, the normal Minecraft damage pipeline sends its `ClientboundDamageEventPacket` only when the native hit operation reports that something was actually damaged. Attacks rejected by range checks, attackability, shields, invulnerability, cooldowns or cancelled damage events do not get SmashHit-generated fake hurt feedback.

The client still plays its own swing animation when the player clicks. That is an attack attempt, not confirmation of damage. Target hurt feedback comes from the server's authoritative damage result.

## Legacy PvP timing

When `legacy-pvp: true`, SmashHit adds a transient +1024 Attack Speed modifier to each player. Paper synchronises the attribute to the client, so both the client attack indicator and server attack-strength calculation refill effectively immediately.

This means:
- The vanilla attack indicator stays effectively full instead of visibly recharging.
- The server's attack-strength gate no longer rejects repeated clicks for lack of charge.
- Base damage, enchantment scaling and critical-hit eligibility use full attack strength on each accepted attack.

The modifier is transient, so it is not written to player data. It is applied on join/respawn and removed on quit/plugin disable. Set `legacy-pvp: false` to restore vanilla attack timing.

This removes the modern attack-strength cooldown; it does not reproduce every historical combat rule such as 1.8 sword blocking, the old knockback model, or all old hit-stun behaviour. The client still has its local miss timer when the crosshair is not on a valid target; a server plugin cannot remove that local guard without client-side code.

## Entity support

The native attack path supports the entity types vanilla players can attack, including living mobs and supported non-living targets. Mob-originated AI attacks are not player attack packets and are not processed by this feature.

Protection plugins should use the normal synchronous Paper/Bukkit damage events. The asynchronous pre-attack event is for packet-level policy only.

## Configuration

```yaml
# Token-bucket rate per player. A bucket can briefly burst up to this many packets.
# Set 0 to disable SmashHit's limiter and rely on Paper's own packet limits.
max-cps: 12

# Remove modern attack-strength recharge.
legacy-pvp: true
```

## Commands

- `/smashhit status`
- `/smashhit toggle`
- `/smashhit reload`

## Building

Run `gradle build`. The resulting plugin JAR is in `build/libs/`. The Gradle build uses Java 25 and Paperweight userdev with Mojang mappings.
