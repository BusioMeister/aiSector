package ai.aisector.guilds;

final class WaypointDisplayPolicy {
    private WaypointDisplayPolicy() {}

    static boolean isGameSector(String sector) {
        return "GameWest".equalsIgnoreCase(sector) || "GameEast".equalsIgnoreCase(sector);
    }
}
