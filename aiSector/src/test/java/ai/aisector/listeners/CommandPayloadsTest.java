package ai.aisector.listeners;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommandPayloadsTest {
    @Test
    void validatesAdminUuidAndWorldControlEnums() {
        assertTrue(CommandPayloads.adminLocationRequest(JsonParser.parseString(
                "{\"adminUUID\":\"95d3a452-0e1b-4c4d-bf8e-00b9fb69f1ca\",\"targetName\":\"Player\"}")
                .getAsJsonObject()).isPresent());
        assertTrue(CommandPayloads.adminLocationRequest(JsonParser.parseString(
                "{\"adminUUID\":\"bad\",\"targetName\":\"Player\"}").getAsJsonObject()).isEmpty());
        assertEquals("thunder", CommandPayloads.weatherType(JsonParser.parseString(
                "{\"weatherType\":\"thunder\"}").getAsJsonObject()).orElseThrow());
        assertTrue(CommandPayloads.weatherType(JsonParser.parseString(
                "{\"weatherType\":\"snow\"}").getAsJsonObject()).isEmpty());
        assertEquals("night", CommandPayloads.timeType(JsonParser.parseString(
                "{\"timeType\":\"night\"}").getAsJsonObject()).orElseThrow());
        assertTrue(CommandPayloads.timeType(JsonParser.parseString(
                "{\"timeType\":true}").getAsJsonObject()).isEmpty());
    }
}
