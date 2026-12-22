package ai.aisector.sectors;

import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class SectorManagerTest {
    @Test
    void normalizesNamesIndependentlyOfTheMachineLocale() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            assertEquals("sector1", SectorManager.normalizeSectorName(" Sector1 "));
            assertEquals("island", SectorManager.normalizeSectorName("ISLAND"));
            assertNull(SectorManager.normalizeSectorName(null));
        } finally {
            Locale.setDefault(previous);
        }
    }

}
