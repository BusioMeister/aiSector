package ai.aisector.listeners;

import net.kyori.adventure.nbt.BinaryTagIO;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.UUID;

/** Reads the current Paper player file without needing a running server. */
public final class TransferSaveReceipt {
    static final String NAMESPACE = "aisector";
    static final String KEY = "seam_save";
    static final String BACKUP_KEY = "backup_save";
    private static final long MAX_NBT_BYTES = 16L * 1024 * 1024;

    private TransferSaveReceipt() {}

    public static void verify(Path playerData, UUID operation) {
        if (!matches(playerData, KEY, operation.toString()))
            throw new IllegalStateException("Paper player save lacks transfer receipt " + operation);
    }

    static boolean matches(Path playerData, String key, String receipt) {
        try {
            var nbt = BinaryTagIO.reader(MAX_NBT_BYTES).read(playerData, BinaryTagIO.Compression.GZIP);
            return receipt.equals(nbt.getCompound("BukkitValues").getString(NAMESPACE + ":" + key));
        } catch (IOException error) {
            throw new UncheckedIOException("Could not read the receipt from the Paper player save", error);
        }
    }
}
