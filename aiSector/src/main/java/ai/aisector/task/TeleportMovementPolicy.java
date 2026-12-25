package ai.aisector.task;

import org.bukkit.Location;

final class TeleportMovementPolicy {
    private static final double MOVEMENT_THRESHOLD_SQUARED = 0.01; // 10 cm

    private TeleportMovementPolicy() {}

    static boolean hasMoved(Location from, Location to) {
        if (from == null || to == null || !java.util.Objects.equals(from.getWorld(), to.getWorld())) return true;
        double dx = to.getX() - from.getX();
        double dy = to.getY() - from.getY();
        double dz = to.getZ() - from.getZ();
        return dx * dx + dy * dy + dz * dz > MOVEMENT_THRESHOLD_SQUARED;
    }
}
