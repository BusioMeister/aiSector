package ai.aisector.commands;

import ai.aisector.utils.Messages;

import ai.aisector.SectorPlugin;
import ai.aisector.sectors.SectorManager;
import ai.aisector.utils.BukkitTaskScheduler;
import org.bson.Document;
import org.bukkit.Location;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public class SetSpawnSectorCommand implements CommandExecutor {

    private final SectorManager sectorManager;
    private final SectorPlugin plugin;

    public SetSpawnSectorCommand(SectorPlugin plugin) {
        this.plugin = plugin;
        this.sectorManager = plugin.getSectorManager();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage(Messages.text("set-spawn-sector-command.ta-komenda-moze-byc-wykonana-tylko-przez"));
            return true;
        }

        Player player = (Player) sender;
        if (!player.hasPermission("aisector.command.setspawn")) {
            player.sendMessage(Messages.text("set-spawn-sector-command.nie-masz-uprawnien-aby-uzyc-tej-komendy"));
            return true;
        }

        Location spawnLocation = player.getLocation();
        String sectorName = sectorManager.getSectorForLocation(spawnLocation.getBlockX(), spawnLocation.getBlockZ());

        if (sectorName == null || sectorName.isEmpty()) {
            player.sendMessage(Messages.text("set-spawn-sector-command.nie-mozesz-ustawic-spawnu-poniewaz-nie-stoisz"));
            return true;
        }

        Document spawnData = new Document("sector", sectorName)
                .append("x", spawnLocation.getX())
                .append("y", spawnLocation.getY())
                .append("z", spawnLocation.getZ())
                .append("yaw", spawnLocation.getYaw())
                .append("pitch", spawnLocation.getPitch());
        java.util.UUID playerId = player.getUniqueId();

        plugin.getGlobalSpawn().write(spawnData.toJson())
                 .whenComplete((result, error) -> {
                     if (error == null && plugin.usesNettyForSectorData()) {
                         plugin.querySector(ai.aisector.shared.net.SectorQuery.Kind.GLOBAL_SPAWN_CHANGED, "changed")
                                 .exceptionally(noticeError -> {
                                     plugin.getLogger().warning("Could not announce new global spawn: " + noticeError.getMessage());
                                     return null;
                                 });
                     }
                    BukkitTaskScheduler.execute(plugin, () -> {
                        if (!player.isOnline() || !player.getUniqueId().equals(playerId)
                                || Bukkit.getPlayer(playerId) != player) return;
                        if (error != null) {
                            player.sendMessage(Messages.text("set-spawn-sector-command.wystapil-blad-podczas-zapisu-spawnu"));
                        } else {
                            player.sendMessage(Messages.text("set-spawn-sector-command.pomyslnie-ustawiono-globalny-spawn-serwera-w-sektorze", sectorName));
                        }
                    });
                });
        return true;
    }
}
