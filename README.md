# SmashHit

SmashHit preprocesses player attack packets before Paper hands them to its normal server-thread packet handler. The goal is to provide immediate attacker-side hit feedback and an asynchronous decision hook without moving world mutation or damage calculation onto a network thread.

## Compatibility

- Paper 26.4.1
- Java 25
- Gradle with Paperweight userdev

This project uses Paper's internal channel-initialization hook and Mojang-mapped server classes. Those are version-specific implementation details, not a stable Bukkit API. The build is deliberately pinned to the Paper 26.4.1 development bundle.

## How it works

1. SmashHit installs a Netty inbound handler before Paper's `packet_handler`.
2. It intercepts the decoded `ServerboundAttackPacket` (the modern dedicated attack packet; entity interaction packets are not treated as attacks).
3. A per-player token bucket enforces the configured maximum packet rate.
4. `AsyncPreAttackEvent` is fired on the network thread with only the attacker's UUID and target entity ID. A listener may cancel the packet, but must not access Bukkit entities, worlds, inventories, or other live server state from this asynchronous callback.
5. If accepted, SmashHit sends an immediate, attacker-only hurt animation and queues the original immutable packet.
6. On the server thread, SmashHit delegates the packet to Paper's native `ServerGamePacketListenerImpl.handleAttack`. Paper remains responsible for target lookup, reach and attackability checks, cooldown/charge validation, combat calculations, damage events, knockback, and actual damage.

Because the final step uses Paper's native attack handler, the same path supports the entity types that vanilla players can attack, including mobs and supported non-living targets. SmashHit does not cast the target to Bukkit `Damageable` or reimplement a partial damage formula. WorldGuard and other protection plugins can use the normal synchronous damage events.

## Important behaviour and limitations

- The immediate animation is optimistic and is sent only to the attacking player's client. The server can still reject the queued attack, for example because the target is out of reach or the attack is on cooldown; in that case the client may briefly see feedback for a hit that did not cause damage.
- Paper's native attack cooldown and combat rules are intentionally retained. This implementation accelerates preprocessing and visual feedback; it does **not** bypass vanilla attack-charge validation or promise damage at arbitrary network packet frequency.
- Damage and Bukkit damage events are never executed on the Netty thread.
- `AsyncPreAttackEvent` intentionally does not expose Bukkit `Player` or `Entity` instances. Use normal synchronous Bukkit damage events when you need to inspect or modify live game state.
- Folia is not declared supported. The final attack handler is dispatched through Bukkit's global scheduler; region-threaded execution needs a separate design for cross-region attacker/target ownership.
- Paper's `ChannelInitializeListenerHolder` is internal API. A Paper update may require changes to the packet interception hook even when Bukkit API signatures remain compatible.

## Configuration

```yaml
# Token-bucket rate per player. A bucket can burst up to this many packets.
# Set 0 to disable SmashHit's limiter.
max-cps: 12

# Bound memory and stale work if the main thread falls behind.
max-queued-attacks-per-player: 64
```

A full pending queue drops additional attack packets until queued work drains. The token bucket is reset when that player's connection closes.

## Commands

- `/smashhit status`
- `/smashhit toggle`
- `/smashhit reload`

## Building

Run `gradle build`. The resulting plugin JAR is in `build/libs/`. The Gradle build uses Java 25 and Paperweight userdev with Mojang mappings.
