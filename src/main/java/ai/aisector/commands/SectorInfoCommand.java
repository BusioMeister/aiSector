package ai.aisector.commands;

import ai.aisector.utils.Messages;

import ai.aisector.SectorPlugin;
import ai.aisector.shared.RedisChannels;
import ai.aisector.shared.net.SectorQuery;
import ai.aisector.listeners.GuiDataListener;
import com.google.gson.JsonObject;
import ai.aisector.utils.BukkitTaskScheduler;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public class SectorInfoCommand implements CommandExecutor {

    private final SectorPlugin plugin;
    private final GuiDataListener gui;

    public SectorInfoCommand(SectorPlugin plugin) {
        this.plugin = plugin;
        this.gui = new GuiDataListener(plugin, plugin.getSectorManager());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage(Messages.text("sector-info-command.gui-jest-dostepne-tylko-dla-graczy"));
            return true;
        }
        Player player = (Player) sender;
        if (!player.hasPermission("aisector.command.sectorinfo")) {
            player.sendMessage(Messages.text("sector-info-command.nie-masz-uprawnien"));
            return true;
        }

        String uuid = player.getUniqueId().toString();
        if (plugin.usesNettyForSectorData()) {
            plugin.querySector(SectorQuery.Kind.SECTOR_GUI, uuid).whenComplete((response, error) -> {
                if (error == null) {
                    gui.deliver(player.getUniqueId(), player, response);
                } else BukkitTaskScheduler.execute(plugin, () -> {
                    if (org.bukkit.Bukkit.getPlayer(player.getUniqueId()) == player)
                        player.sendMessage(Messages.text("sector-info-command.nie-udalo-sie-pobrac-informacji-o-sektorach"));
                });
            });
            return true;
        }
        JsonObject request = new JsonObject();
        request.addProperty("uuid", uuid);
        plugin.getRedisManager().publishAsync(RedisChannels.GUI_DATA_REQUEST, request.toString())
                .whenComplete((subscribers, error) -> BukkitTaskScheduler.execute(plugin, () -> {
                    if (!player.isOnline()) return;
                    if (error != null || subscribers == null || subscribers == 0) {
                        player.sendMessage(Messages.text("sector-info-command.nie-udalo-sie-pobrac-informacji-o-sektorach"));
                    }
                }));
        return true;
    }
}
