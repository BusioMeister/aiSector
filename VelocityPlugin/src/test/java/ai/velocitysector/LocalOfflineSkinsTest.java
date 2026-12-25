package ai.velocitysector;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalOfflineSkinsTest {
    @Test
    void lookupRunsForValidOfflineNamesFromAnyConnection() {
        assertTrue(LocalOfflineSkins.shouldLookup(false, "Premium_Player"));
    }

    @Test
    void lookupDoesNotRunForOnlineModeOrInvalidNames() {
        assertFalse(LocalOfflineSkins.shouldLookup(true, "PremiumPlayer"));
        assertFalse(LocalOfflineSkins.shouldLookup(false, "invalid name"));
        assertFalse(LocalOfflineSkins.shouldLookup(false, null));
    }
}
