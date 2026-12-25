package ai.aisector.task;

import org.bukkit.Location;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TeleportMovementPolicyTest {
    @Test
    void cancelsForSmallRealMovementButIgnoresSubThresholdJitter() {
        Location start = new Location(null, 10, 64, 10);

        assertFalse(TeleportMovementPolicy.hasMoved(start, new Location(null, 10.05, 64, 10)));
        assertTrue(TeleportMovementPolicy.hasMoved(start, new Location(null, 10.11, 64, 10)));
        assertTrue(TeleportMovementPolicy.hasMoved(start, new Location(null, 10, 64.11, 10)));
    }

    @Test
    void movementPolicyIgnoresDirectionOnlyChanges() {
        Location start = new Location(null, 10, 64, 10, 0, 0);
        Location turned = new Location(null, 10, 64, 10, 180, 45);

        assertFalse(TeleportMovementPolicy.hasMoved(start, turned));
    }
}
