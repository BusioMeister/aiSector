package ai.aisector.shared.net;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SectorTransferRequestTest {
    @Test
    void adminSendCanMoveAPlayerFromSpawnToAGameSector() {
        assertTrue(SectorTransferRequest.isAdminRoute("Spawn", "GameWest", SectorTransferRequest.ADMIN_SEND));
        assertTrue(SectorTransferRequest.isAdminRoute("Spawn", "GameEast", SectorTransferRequest.ADMIN_SEND));
        assertFalse(SectorTransferRequest.isAdminRoute("Spawn", "Spawn", SectorTransferRequest.ADMIN_SEND));
        assertFalse(SectorTransferRequest.isAdminRoute("GameWest", "Unknown", SectorTransferRequest.ADMIN_SEND));
    }
}
