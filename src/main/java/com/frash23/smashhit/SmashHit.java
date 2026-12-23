package com.frash23.smashhit;

import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Objects;

public final class SmashHit extends JavaPlugin {
    private HitInterceptor hitInterceptor;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        hitInterceptor = new HitInterceptor(this);
        hitInterceptor.start(
            getConfig().getInt("max-cps", 12),
            getConfig().getInt("max-queued-attacks-per-player", 64),
            getConfig().getDouble("max-reach", 3.85D)
        );

        PluginCommand command = Objects.requireNonNull(
            getCommand("smashhit"),
            "smashhit command is missing from plugin.yml"
        );
        command.setExecutor(new SmashHitCommand(this));

        getLogger().info("SmashHit is listening for Paper attack packets.");
    }

    @Override
    public void onDisable() {
        if (hitInterceptor != null) {
            hitInterceptor.stop();
            hitInterceptor = null;
        }
    }

    void reloadSettings() {
        reloadConfig();
        if (hitInterceptor != null) {
            hitInterceptor.updateLimits(
                getConfig().getInt("max-cps", 12),
                getConfig().getInt("max-queued-attacks-per-player", 64),
                getConfig().getDouble("max-reach", 3.85D)
            );
        }
    }

    boolean toggleInterception() {
        return hitInterceptor != null && hitInterceptor.toggle();
    }

    boolean isInterceptionEnabled() {
        return hitInterceptor != null && hitInterceptor.isAccepting();
    }
}
