package ai.aisector.guilds;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WaypointDisplayPolicyTest {
    @Test
    void allowsWaypointsOnlyOnGameSectors() {
        assertTrue(WaypointDisplayPolicy.isGameSector("GameWest"));
        assertTrue(WaypointDisplayPolicy.isGameSector("GameEast"));
        assertTrue(WaypointDisplayPolicy.isGameSector("gamewest"));
        assertFalse(WaypointDisplayPolicy.isGameSector("Spawn"));
        assertFalse(WaypointDisplayPolicy.isGameSector("Lobby"));
    }
}
