package ai.aisector.commands;

import ai.aisector.utils.Messages;

import ai.aisector.SectorPlugin;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import ai.aisector.utils.BukkitTaskScheduler;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

public final class BanListCommand implements CommandExecutor {
    private static final int MAX_DISPLAY_PER_CATEGORY = 200;
    private final SectorPlugin plugin;

    public BanListCommand(SectorPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("aisector.ban.list")) {
            sender.sendMessage(Messages.text("ban-list-command.brak-uprawnien"));
            return true;
        }
        sender.sendMessage(Messages.text("ban-list-command.pobieram-aktywne-bany"));
        var lookup = plugin.getNetworkBans().list("user", MAX_DISPLAY_PER_CATEGORY + 1)
                        .thenCombine(plugin.getNetworkBans().list("ip", MAX_DISPLAY_PER_CATEGORY + 1), (users, ips) -> {
                            List<String> lines = new ArrayList<>();
                            appendMongoSection(lines, users, false);
                            appendMongoSection(lines, ips, true);
                            return lines;
                        });
        lookup
                .whenComplete((lines, error) -> BukkitTaskScheduler.execute(plugin, () -> {
                    if (sender instanceof Player player && !player.isOnline()) return;
                    if (error != null) {
                        plugin.getLogger().warning("Could not read ban list: " + error.getMessage());
                        sender.sendMessage(Messages.text("ban-list-command.nie-udalo-sie-pobrac-listy-banow"));
                        return;
                    }
                    if (lines != null) lines.forEach(sender::sendMessage);
                }));
        return true;
    }

    private void appendMongoSection(List<String> lines, List<ai.aisector.shared.database.NetworkBans.Ban> bans, boolean ip) {
        lines.add(ip ? "§6Aktywne bany IP:" : "§6Aktywne bany graczy:");
        bans.stream().limit(MAX_DISPLAY_PER_CATEGORY).forEach(ban -> lines.add(Messages.text("ban-list-command.by",
                ban.name(), ip ? " §7(IP)" : "", formatExpiration(ban.expires()), ban.reason(), ban.by())));
        if (bans.size() > MAX_DISPLAY_PER_CATEGORY)
            lines.add(Messages.text("ban-list-command.lista-ograniczona-do-wpisow-w-tej-kategorii", MAX_DISPLAY_PER_CATEGORY));
    }

    private String formatExpiration(long expiresAt) {
        return expiresAt == -1 ? "perm" : Instant.ofEpochMilli(expiresAt).toString();
    }
}
