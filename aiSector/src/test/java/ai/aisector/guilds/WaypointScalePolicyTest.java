package ai.aisector.guilds;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WaypointScalePolicyTest {
    @Test
    void hologramGrowsEnoughToRemainReadableAtDistance() {
        assertEquals(1.0f, WaypointScalePolicy.scaleForDistance(5));
        assertEquals(30.0f / 18.0f, WaypointScalePolicy.scaleForDistance(30));
        assertEquals(10.0f / 3.0f, WaypointScalePolicy.scaleForDistance(90));
    }
}
