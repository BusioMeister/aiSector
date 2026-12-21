package ai.aisector.sectors;

import ai.aisector.shared.net.SectorTelemetry;
import ai.aisector.shared.net.TelemetryClient;
import org.bukkit.Bukkit;
import org.bukkit.scheduler.BukkitRunnable;

public final class SectorStatsPublisher extends BukkitRunnable {
    private final TelemetryClient telemetry;

    public SectorStatsPublisher(TelemetryClient telemetry) { this.telemetry = telemetry; }

    @Override public void run() {
        double tps = Bukkit.getServer().getTPS()[0];
        Runtime runtime = Runtime.getRuntime();
        long usedMemory = (runtime.totalMemory() - runtime.freeMemory()) / 1_048_576L;
        if (Double.isFinite(tps) && tps >= 0)
            telemetry.publish(new SectorTelemetry(tps, usedMemory, SectorTelemetry.ALL_ROUTES));
    }
}
