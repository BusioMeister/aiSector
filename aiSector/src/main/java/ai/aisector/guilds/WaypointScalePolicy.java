package ai.aisector.guilds;

final class WaypointScalePolicy {
    private static final double BLOCKS_PER_SCALE = 18.0;
    private static final double MAX_SCALE = 10.0 / 3.0;

    private WaypointScalePolicy() {}

    static float scaleForDistance(double distance) {
        return (float) Math.clamp(distance / BLOCKS_PER_SCALE, 1.0, MAX_SCALE);
    }
}
