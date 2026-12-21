package ai.aisector.listeners;

import ai.aisector.SectorPlugin;
import ai.aisector.sectors.SectorManager;
import ai.aisector.shared.TransferSaveRequest;
import ai.aisector.shared.net.SectorQuery;
import ai.aisector.utils.BukkitTaskScheduler;
import ai.aisector.utils.Messages;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.Bukkit;

import java.util.UUID;
import java.util.function.Consumer;

public final class CommandResponseListener {
    private final SectorPlugin plugin;
    private final SectorManager sectorManager;

    public CommandResponseListener(SectorPlugin plugin, SectorManager sectorManager) {
        this.plugin = plugin;
        this.sectorManager = sectorManager;
    }

    public void onTransferCancellation(String message) {
        receive(message, data -> {
            var cancelled = data.get("cancelled");
            if (cancelled == null || !cancelled.isJsonPrimitive() || !cancelled.getAsJsonPrimitive().isBoolean()
                    || !cancelled.getAsBoolean()) return;
            var request = TransferSaveRequest.parse(stringField(data, "requestId"), stringField(data, "uuid")).orElse(null);
            if (request == null) return;
            var player = Bukkit.getPlayer(request.playerUuid());
            if (player != null && plugin.getUserManager().abortSectorTransfer(player, UUID.fromString(request.requestId())))
                player.sendMessage(Messages.text("sector-manager.transfer-nie-powiodl-sie-pozostajesz"));
        });
    }

    public void onAdminLookup(String message) {
        receive(message, data -> {
            var request = CommandPayloads.adminLocationRequest(data).orElse(null);
            if (request == null) return;
            var player = Bukkit.getPlayerExact(request.targetName());
            String lookup = stringField(data, "requestId");
            if (player == null || !player.isOnline() || lookup == null
                    || !UUID.fromString(lookup).toString().equals(lookup)
                    || !player.getUniqueId().toString().equals(stringField(data, "targetUUID"))) return;
            var position = player.getLocation();
            if (!sectorManager.owns(position)) return;
            JsonObject response = new JsonObject();
            response.addProperty("requestId", lookup);
            response.addProperty("adminUUID", request.adminUuid().toString());
            response.addProperty("targetUUID", player.getUniqueId().toString());
            response.addProperty("targetServerName", plugin.getConfig().getString("this-sector-name", ""));
            JsonObject location = new JsonObject();
            location.addProperty("world", position.getWorld().getName());
            location.addProperty("x", position.getX());
            location.addProperty("y", position.getY());
            location.addProperty("z", position.getZ());
            location.addProperty("yaw", position.getYaw());
            location.addProperty("pitch", position.getPitch());
            response.add("location", location);
            plugin.querySector(SectorQuery.Kind.ADMIN_TP_LOCATION, response.toString()).exceptionally(error -> {
                plugin.getLogger().warning("Could not send admin teleport location: " + error.getMessage());
                return null;
            });
        });
    }

    public void onWeather(String message) {
        receive(message, data -> CommandPayloads.weatherType(data).ifPresent(weather -> Bukkit.getWorlds().forEach(world -> {
            world.setStorm(!weather.equals("clear"));
            world.setThundering(weather.equals("thunder"));
        })));
    }

    public void onTime(String message) {
        receive(message, data -> CommandPayloads.timeType(data).ifPresent(time ->
                Bukkit.getWorlds().forEach(world -> world.setTime(time.equals("night") ? 13000L : 1000L))));
    }

    private void receive(String message, Consumer<JsonObject> action) {
        BukkitTaskScheduler.execute(plugin, () -> {
            try {
                action.accept(JsonParser.parseString(message).getAsJsonObject());
            } catch (RuntimeException error) {
                plugin.getLogger().warning("Ignoring malformed sector command: " + error.getMessage());
            }
        });
    }

    private static String stringField(JsonObject data, String key) {
        var value = data.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : null;
    }
}
