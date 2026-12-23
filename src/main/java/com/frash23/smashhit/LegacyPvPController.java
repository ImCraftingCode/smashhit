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
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Makes the attack-strength meter refill effectively immediately for all
 * players. The transient attack-speed modifier is synchronised to the client,
 * so this changes both the server's attack-strength calculation and the
 * vanilla client attack indicator without client-side modifications.
 */
final class LegacyPvPController implements Listener {
    /*
     * With Minecraft's attack delay formula (20 / attack speed), this leaves
     * less than 0.02 ticks of refill time. At normal frame rates the local HUD
     * is effectively full immediately after a click, and the server sees full
     * attack strength when validating and calculating the attack.
     */
    private static final double ATTACK_SPEED_BONUS = 1_024.0D;

    private final JavaPlugin plugin;
    private final AttributeModifier modifier;

    private boolean enabled;

    LegacyPvPController(JavaPlugin plugin) {
        this.plugin = plugin;
        this.modifier = new AttributeModifier(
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
        // has completed the replacement so the modifier is on the new handle.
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

    private void apply(Player player) {
        AttributeInstance attackSpeed = player.getAttribute(Attribute.ATTACK_SPEED);
        if (attackSpeed == null) {
            plugin.getLogger().warning(
                "Could not enable legacy PvP attack speed for " + player.getName()
                + ": the player has no ATTACK_SPEED attribute."
            );
            return;
        }

        if (attackSpeed.getModifier(modifier.getKey()) == null) {
            attackSpeed.addTransientModifier(modifier);
        }
    }

    private void remove(Player player) {
        AttributeInstance attackSpeed = player.getAttribute(Attribute.ATTACK_SPEED);
        if (attackSpeed != null && attackSpeed.getModifier(modifier.getKey()) != null) {
            attackSpeed.removeModifier(modifier.getKey());
        }
    }
}
