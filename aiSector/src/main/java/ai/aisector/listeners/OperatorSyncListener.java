package ai.aisector.listeners;

import ai.aisector.SectorPlugin;
import ai.aisector.shared.net.SectorQuery;
import ai.aisector.utils.BukkitTaskScheduler;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.Bukkit;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.ServerCommandEvent;

import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

public final class OperatorSyncListener implements Listener {
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private final SectorPlugin plugin;

    public OperatorSyncListener(SectorPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onConsoleCommand(ServerCommandEvent event) {
        if (event.getSender() instanceof ConsoleCommandSender) scheduleSync(event.getCommand());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerCommand(PlayerCommandPreprocessEvent event) {
        String[] parts = commandParts(event.getMessage());
        if (parts == null) return;
        boolean grant = parts[0].equals("op") || parts[0].equals("minecraft:op") || parts[0].equals("bukkit:op");
        String permission = grant ? "bukkit.command.op.give" : "bukkit.command.op.take";
        if (event.getPlayer().hasPermission(permission)) scheduleSync(event.getMessage());
    }

    public void receive(String message) {
        try {
            JsonObject data = JsonParser.parseString(message).getAsJsonObject();
            UUID uuid = UUID.fromString(data.get("uuid").getAsString());
            String name = data.get("name").getAsString();
            boolean operator = data.get("operator").getAsBoolean();
            if (!NAME.matcher(name).matches()) return;
            BukkitTaskScheduler.execute(plugin, () -> Bukkit.getOfflinePlayer(uuid).setOp(operator));
        } catch (RuntimeException invalid) {
            plugin.getLogger().warning("Ignoring invalid network operator update.");
        }
    }

    private void scheduleSync(String command) {
        String[] parts = commandParts(command);
        if (parts == null) return;
        boolean grant = parts[0].equals("op") || parts[0].equals("minecraft:op") || parts[0].equals("bukkit:op");
        String name = parts[1];
        if (!NAME.matcher(name).matches()) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            Player online = Bukkit.getPlayerExact(name);
            UUID uuid = online == null ? Bukkit.getOfflinePlayer(name).getUniqueId() : online.getUniqueId();
            JsonObject update = new JsonObject();
            update.addProperty("uuid", uuid.toString());
            update.addProperty("name", name);
            update.addProperty("operator", grant);
            plugin.publishSectorNotice(SectorQuery.Kind.OP_SYNC, update.toString()).exceptionally(error -> {
                plugin.getLogger().warning("Could not synchronize operator update: " + error.getMessage());
                return null;
            });
        });
    }

    private static String[] commandParts(String command) {
        if (command == null) return null;
        String[] parts = command.strip().replaceFirst("^/", "").split("\\s+");
        if (parts.length != 2) return null;
        String label = parts[0].toLowerCase(Locale.ROOT);
        if (!label.equals("op") && !label.equals("deop")
                && !label.equals("minecraft:op") && !label.equals("bukkit:op")
                && !label.equals("minecraft:deop") && !label.equals("bukkit:deop")) return null;
        return parts;
    }
}
