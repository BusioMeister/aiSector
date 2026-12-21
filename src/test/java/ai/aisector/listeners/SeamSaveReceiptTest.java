package ai.aisector.listeners;

import net.kyori.adventure.nbt.BinaryTagIO;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SeamSaveReceiptTest {
    @TempDir Path directory;

    @Test
    void acceptsOnlyTheSeamReceiptInTheCurrentPlayerSave() throws Exception {
        UUID operation = UUID.randomUUID();
        var saved = directory.resolve("player.dat");
        var previous = directory.resolve("player.dat_old");
        var receipt = CompoundBinaryTag.builder().putString("aisector:seam_save", operation.toString()).build();
        var nbt = CompoundBinaryTag.builder().put("BukkitValues", receipt).build();
        BinaryTagIO.writer().write(nbt, previous, BinaryTagIO.Compression.GZIP);
        assertThrows(UncheckedIOException.class, () -> TransferSaveReceipt.verify(saved, operation));

        BinaryTagIO.writer().write(CompoundBinaryTag.empty(), saved, BinaryTagIO.Compression.GZIP);
        assertThrows(IllegalStateException.class, () -> TransferSaveReceipt.verify(saved, operation));
        BinaryTagIO.writer().write(nbt, saved, BinaryTagIO.Compression.GZIP);
        assertDoesNotThrow(() -> TransferSaveReceipt.verify(saved, operation));
        assertThrows(IllegalStateException.class, () -> TransferSaveReceipt.verify(saved, UUID.randomUUID()));
    }
}
