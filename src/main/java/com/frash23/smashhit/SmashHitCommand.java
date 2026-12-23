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
                    ? "§aSmashHit packet interception enabled."
                    : "§eSmashHit packet interception disabled.");
            }
            case "status" -> sender.sendMessage(plugin.isInterceptionEnabled()
                ? "§aSmashHit is enabled."
                : "§eSmashHit is disabled.");
            default -> sender.sendMessage(new String[] {
                "§2SmashHit",
                "§a/smashhit status §7- Show interceptor status",
                "§a/smashhit toggle §7- Enable or disable hit preprocessing",
                "§a/smashhit reload §7- Reload the configuration"
            });
        }

        return true;
    }
}
