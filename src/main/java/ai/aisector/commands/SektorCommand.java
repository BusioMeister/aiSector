package ai.aisector.commands;

import ai.aisector.utils.Messages;

import ai.aisector.SectorPlugin;
import ai.aisector.shared.RedisChannels;
import ai.aisector.shared.net.SectorQuery;
import ai.aisector.utils.BukkitTaskScheduler;
import com.google.gson.JsonObject;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public class SektorCommand implements CommandExecutor {
    private final SectorPlugin plugin;
    public SektorCommand(SectorPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!sender.hasPermission("aisector.command.sektor")) {
            sender.sendMessage(Messages.text("sektor-command.nie-masz-uprawnien"));
            return true;
        }
        if (args.length != 1) {
            sender.sendMessage(Messages.text("sektor-command.uzycie-sektor"));
            return true;
        }
        String target = args[0];
        if (!target.matches("[A-Za-z0-9_]{1,16}")) {
            sender.sendMessage(Messages.text("sektor-command.nieprawidlowa-nazwa-gracza"));
            return true;
        }
        if (plugin.usesNettyForSectorData()) {
            plugin.querySector(SectorQuery.Kind.PLAYER_SECTOR, target).whenComplete((sector, error) ->
                    BukkitTaskScheduler.execute(plugin, () -> {
                        if (sender instanceof Player player && Bukkit.getPlayer(player.getUniqueId()) != player) return;
                        if (error != null) {
                            sender.sendMessage(Messages.text("sektor-command.nie-udalo-sie-sprawdzic-sektora-gracza-proxy"));
                        } else if (sector.isEmpty()) {
                            sender.sendMessage(Messages.text("sektor-command.gracz-nie-jest-online", target));
                        } else {
                            sender.sendMessage(Messages.text("sektor-command.gracz-jest-na-sektorze", target, sector));
                        }
                    }));
            return true;
        }

        JsonObject req = new JsonObject();
        req.addProperty("requesterName", sender.getName());
        req.addProperty("targetName", target);

        plugin.getRedisManager().publishAsync(RedisChannels.SECTOR_REQUEST, req.toString()).whenComplete((subscribers, error) -> {
            if (error != null || subscribers == null || subscribers == 0) {
                BukkitTaskScheduler.execute(plugin, () -> sender.sendMessage(
                        Messages.text("sektor-command.nie-udalo-sie-sprawdzic-sektora-gracza-proxy")));
            }
        });
        return true;
    }
}
