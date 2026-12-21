package ai.aisector.listeners;

import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;

import java.nio.file.Path;
import java.util.UUID;

/** A seam is committed only after the operation marker is readable in Paper's actual player save. */
final class SeamSaveReceipt {
    private static final NamespacedKey KEY = new NamespacedKey(TransferSaveReceipt.NAMESPACE, TransferSaveReceipt.KEY);

    private SeamSaveReceipt() {}

    static void mark(Player player, UUID operation) {
        player.getPersistentDataContainer().set(KEY, PersistentDataType.STRING, operation.toString());
    }

    static boolean loaded(Player player, UUID operation) {
        return operation.toString().equals(player.getPersistentDataContainer().get(KEY, PersistentDataType.STRING));
    }

    static Path playerDataPath(UUID uuid) {
        return Bukkit.getWorldContainer().toPath().resolve(Bukkit.getWorlds().getFirst().getName())
                .resolve("players").resolve("data").resolve(uuid + ".dat");
    }

}
