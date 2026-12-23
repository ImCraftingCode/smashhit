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
            case "pvp", "mode" -> handlePvPMode(sender, args);
            case "status" -> {
                sender.sendMessage(plugin.isInterceptionEnabled()
                    ? "§aPacket preprocessing: enabled."
                    : "§ePacket preprocessing: disabled.");
                sender.sendMessage(plugin.isLegacyPvPEnabled()
                    ? "§aPvP timing: Old School."
                    : "§aPvP timing: Modern.");
            }
            default -> sendHelp(sender);
        }

        return true;
    }

    private void handlePvPMode(CommandSender sender, String[] args) {
        if (args.length > 2) {
            sendPvPUsage(sender);
            return;
        }

        String selection = args.length == 1
            ? "toggle"
            : args[1].toLowerCase(Locale.ROOT);

        final boolean legacyEnabled;
        switch (selection) {
            case "toggle" -> legacyEnabled = !plugin.isLegacyPvPEnabled();
            case "legacy", "old", "oldschool", "old-school" -> legacyEnabled = true;
            case "modern", "vanilla" -> legacyEnabled = false;
            default -> {
                sendPvPUsage(sender);
                return;
            }
        }

        boolean saved = plugin.setLegacyPvPEnabled(legacyEnabled);
        sender.sendMessage(legacyEnabled
            ? "§aOld School PvP enabled."
            : "§aModern PvP enabled.");

        if (!saved) {
            sender.sendMessage("§cThe mode changed for this session, but could not be saved to config.yml.");
        }
    }

    private void sendPvPUsage(CommandSender sender) {
        sender.sendMessage("§cUsage: /smashhit pvp [toggle|modern|legacy]");
    }

    private void sendHelp(CommandSender sender) {
        sender.sendMessage(new String[] {
            "§2SmashHit",
            "§a/smashhit status §7- Show packet preprocessing and PvP mode",
            "§a/smashhit toggle §7- Enable or disable packet preprocessing",
            "§a/smashhit pvp [toggle|modern|legacy] §7- Switch PvP timing live",
            "§a/smashhit reload §7- Reload the configuration"
        });
    }
}
