package ai.aisector.commands;

import ai.aisector.SectorPlugin;
import ai.aisector.shared.database.NetworkBans.Ban;
import ai.aisector.shared.net.SectorQuery;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.concurrent.CompletableFuture;

final class BanPersistence {
    private BanPersistence() {}

    static CompletableFuture<Void> write(SectorPlugin plugin, Ban ban, String broadcast, String kick) {
        return plugin.getNetworkBans().put(ban).thenCompose(ignored -> notifyProxy(plugin, broadcast, kick)
                .handle((value, error) -> {
                    if (error != null) plugin.getLogger().warning("Ban saved; could not confirm proxy notification: " + error.getMessage());
                    return null;
                }));
    }

    static CompletableFuture<String> notifyProxy(SectorPlugin plugin, String broadcast, String kick) {
        JsonObject payload = new JsonObject();
        payload.add("broadcast", JsonParser.parseString(broadcast));
        if (kick != null) payload.add("kick", JsonParser.parseString(kick));
        return plugin.querySector(SectorQuery.Kind.MODERATION, payload.toString());
    }
}
