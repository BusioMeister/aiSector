package ai.aisector.guilds;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GuildToolPlacementTest {
    @Test
    void terrainToolsStartAtThePlacedBlocksHeight() {
        assertEquals(72, GuildToolPlacement.firstTargetY(72));
        assertEquals(-60, GuildToolPlacement.firstTargetY(-60));
    }
}
