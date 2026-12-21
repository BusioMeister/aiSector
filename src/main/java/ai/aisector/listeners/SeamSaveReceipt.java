package ai.aisector.listeners;

import net.kyori.adventure.nbt.BinaryTagIO;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.UUID;

/** A seam is committed only after the operation marker is readable in Paper's actual player save. */
final class SeamSaveReceipt {
    private static final NamespacedKey KEY = new NamespacedKey("aisector", "seam_save");
    private static final long MAX_NBT_BYTES = 16L * 1024 * 1024;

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

    static void verify(Path playerData, UUID operation) {
        try {
            var nbt = BinaryTagIO.reader(MAX_NBT_BYTES).read(playerData, BinaryTagIO.Compression.GZIP);
            if (!operation.toString().equals(nbt.getCompound("BukkitValues").getString(KEY.toString())))
                throw new IllegalStateException("Paper player save lacks seam receipt " + operation);
        } catch (IOException error) {
            throw new UncheckedIOException("Could not verify Paper player save for seam " + operation, error);
        }
    }
}
