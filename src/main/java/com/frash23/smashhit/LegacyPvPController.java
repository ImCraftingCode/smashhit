package com.frash23.smashhit;

import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Applies the server-side parts of the Old School combat profile while leaving
 * modern equipment, damage attributes, armour and toughness calculations to
 * native Minecraft/Paper.
 */
final class LegacyPvPController implements Listener {
    /*
     * With Minecraft's attack delay formula (20 / attack speed), this leaves
     * less than 0.02 ticks of refill time. At normal frame rates the local HUD
     * is effectively full immediately after a click, and the server sees full
     * attack strength when validating and calculating the attack.
     */
    private static final double ATTACK_SPEED_BONUS = 1_024.0D;

    /*
     * Java 1.8.9 used a 20-tick maximum hurt-resistance window. Paper exposes
     * this value through LivingEntity#setMaximumNoDamageTicks.
     */
    private static final int LEGACY_MAX_NO_DAMAGE_TICKS = 20;

    private final JavaPlugin plugin;
    private final AttributeModifier attackSpeedModifier;
    private final Map<UUID, Integer> originalMaximumNoDamageTicks = new HashMap<>();

    private boolean enabled;

    LegacyPvPController(JavaPlugin plugin) {
        this.plugin = plugin;
        this.attackSpeedModifier = new AttributeModifier(
            new NamespacedKey(plugin, "legacy_attack_speed"),
            ATTACK_SPEED_BONUS,
            AttributeModifier.Operation.ADD_NUMBER
        );
    }

    void start(boolean enabled) {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        setEnabled(enabled);
    }

    void setEnabled(boolean enabled) {
        this.enabled = enabled;

        for (Player player : Bukkit.getOnlinePlayers()) {
            if (enabled) {
                apply(player);
            } else {
                remove(player);
            }
        }
    }

    void stop() {
        enabled = false;
        HandlerList.unregisterAll(this);

        for (Player player : Bukkit.getOnlinePlayers()) {
            remove(player);
        }
        originalMaximumNoDamageTicks.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        if (enabled) {
            apply(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerRespawn(PlayerRespawnEvent event) {
        if (!enabled) {
            return;
        }

        // Respawn replaces the server-side player entity. Reapply after Paper
        // has completed the replacement; retain the pre-mode baseline captured
        // when the player first entered Old School mode.
        Player player = event.getPlayer();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (enabled && player.isOnline()) {
                apply(player);
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        remove(event.getPlayer());
    }

    /**
     * Sweep damage is a separate secondary damage operation in modern
     * Minecraft. Cancelling the original attack would also cancel the primary
     * hit, so suppress only the distinct sweep damage event.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSweepDamage(EntityDamageByEntityEvent event) {
        if (!enabled || event.getCause() != EntityDamageEvent.DamageCause.ENTITY_SWEEP_ATTACK) {
            return;
        }

        if (event.getDamager() instanceof Player) {
            event.setCancelled(true);
        }
    }

    private void apply(Player player) {
        originalMaximumNoDamageTicks.putIfAbsent(
            player.getUniqueId(),
            player.getMaximumNoDamageTicks()
        );

        if (player.getMaximumNoDamageTicks() != LEGACY_MAX_NO_DAMAGE_TICKS) {
            player.setMaximumNoDamageTicks(LEGACY_MAX_NO_DAMAGE_TICKS);
        }

        AttributeInstance attackSpeed = player.getAttribute(Attribute.ATTACK_SPEED);
        if (attackSpeed == null) {
            plugin.getLogger().warning(
                "Could not enable legacy PvP attack speed for " + player.getName()
                + ": the player has no ATTACK_SPEED attribute."
            );
            return;
        }

        if (attackSpeed.getModifier(attackSpeedModifier.getKey()) == null) {
            attackSpeed.addTransientModifier(attackSpeedModifier);
        }
    }

    private void remove(Player player) {
        AttributeInstance attackSpeed = player.getAttribute(Attribute.ATTACK_SPEED);
        if (attackSpeed != null && attackSpeed.getModifier(attackSpeedModifier.getKey()) != null) {
            attackSpeed.removeModifier(attackSpeedModifier.getKey());
        }

        Integer originalMaximum = originalMaximumNoDamageTicks.remove(player.getUniqueId());
        if (originalMaximum != null) {
            player.setMaximumNoDamageTicks(originalMaximum);
            // Do not leave a longer Old School immunity timer running after
            // switching back to Modern mode.
            if (player.getNoDamageTicks() > originalMaximum) {
                player.setNoDamageTicks(originalMaximum);
            }
        }
    }
}
