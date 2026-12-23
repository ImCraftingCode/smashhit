package com.frash23.smashhit;

import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Objects;
import java.util.logging.Level;

public final class SmashHit extends JavaPlugin {
    private HitInterceptor hitInterceptor;
    private LegacyPvPController legacyPvPController;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        PluginCommand command = Objects.requireNonNull(
            getCommand("smashhit"),
            "smashhit command is missing from plugin.yml"
        );
        command.setExecutor(new SmashHitCommand(this));

        legacyPvPController = new LegacyPvPController(this);
        legacyPvPController.start(getConfig().getBoolean("legacy-pvp", false));

        hitInterceptor = new HitInterceptor(this);
        hitInterceptor.start(getConfig().getInt("max-cps", 0));

        getLogger().info("SmashHit is listening for Paper attack packets.");
    }

    @Override
    public void onDisable() {
        if (hitInterceptor != null) {
            hitInterceptor.stop();
            hitInterceptor = null;
        }
        if (legacyPvPController != null) {
            legacyPvPController.stop();
            legacyPvPController = null;
        }
    }

    void reloadSettings() {
        reloadConfig();

        if (hitInterceptor != null) {
            hitInterceptor.updateLimits(getConfig().getInt("max-cps", 0));
        }

        // Legacy timing is an independent gameplay option. Disabling packet
        // preprocessing must not silently switch the server's PvP mode.
        if (legacyPvPController != null) {
            legacyPvPController.setEnabled(getConfig().getBoolean("legacy-pvp", false));
        }
    }

    boolean toggleInterception() {
        return hitInterceptor != null && hitInterceptor.toggle();
    }

    boolean isInterceptionEnabled() {
        return hitInterceptor != null && hitInterceptor.isAccepting();
    }

    boolean isLegacyPvPEnabled() {
        return getConfig().getBoolean("legacy-pvp", false);
    }

    /**
     * Changes the PvP timing mode immediately for all online players and
     * persists the selection for the next server start.
     *
     * @return true when the setting was persisted successfully
     */
    boolean setLegacyPvPEnabled(boolean enabled) {
        getConfig().set("legacy-pvp", enabled);

        if (legacyPvPController != null) {
            legacyPvPController.setEnabled(enabled);
        }

        try {
            saveConfig();
            return true;
        } catch (RuntimeException exception) {
            getLogger().log(
                Level.SEVERE,
                "PvP mode was changed for this session, but legacy-pvp could not be saved to config.yml.",
                exception
            );
            return false;
        }
    }

    boolean toggleLegacyPvP() {
        boolean enabled = !isLegacyPvPEnabled();
        setLegacyPvPEnabled(enabled);
        return enabled;
    }
}
