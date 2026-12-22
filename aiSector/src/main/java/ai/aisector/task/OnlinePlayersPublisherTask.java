package ai.aisector.task;

import ai.aisector.shared.net.PlayerPresence;
import ai.aisector.shared.net.TelemetryClient;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.stream.Collectors;

public final class OnlinePlayersPublisherTask extends BukkitRunnable {
    private final TelemetryClient telemetry;

    public OnlinePlayersPublisherTask(TelemetryClient telemetry) { this.telemetry = telemetry; }

    @Override public void run() {
        var players = Bukkit.getOnlinePlayers();
        if (players.size() <= PlayerPresence.MAX_SECTOR)
            telemetry.publish(new PlayerPresence(players.stream().map(Player::getName).collect(Collectors.toSet())));
    }
}
