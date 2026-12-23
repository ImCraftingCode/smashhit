package com.frash23.smashhit;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;

import java.util.Locale;

final class SmashHitCommand implements CommandExecutor {
    private final SmashHit plugin;

    SmashHitCommand(SmashHit plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String subcommand = args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT);

        switch (subcommand) {
            case "reload" -> {
                plugin.reloadSettings();
                sender.sendMessage("§aSmashHit configuration reloaded.");
            }
            case "toggle" -> {
                boolean enabled = plugin.toggleInterception();
                sender.sendMessage(enabled
                    ? "§aSmashHit packet preprocessing enabled."
                    : "§eSmashHit packet preprocessing disabled.");
            }
            case "status" -> {
                sender.sendMessage(plugin.isInterceptionEnabled()
                    ? "§aPacket preprocessing: enabled."
                    : "§ePacket preprocessing: disabled.");
                sender.sendMessage(plugin.isLegacyPvPEnabled()
                    ? "§aPvP timing: Legacy."
                    : "§aPvP timing: Vanilla.");
            }
            default -> sender.sendMessage(new String[] {
                "§2SmashHit",
                "§a/smashhit status §7- Show packet and PvP mode status",
                "§a/smashhit toggle §7- Enable or disable packet preprocessing",
                "§a/smashhit reload §7- Reload the configuration"
            });
        }

        return true;
    }
}
