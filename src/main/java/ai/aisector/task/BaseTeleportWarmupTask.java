package ai.aisector.task;

import ai.aisector.utils.Messages;

import ai.aisector.SectorPlugin;
import ai.aisector.sectors.SectorManager;
import ai.aisector.user.UserManager;
import ai.aisector.utils.BukkitTaskScheduler;
import com.google.gson.Gson;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class BaseTeleportWarmupTask extends BukkitRunnable {

    private static final Gson GSON = new Gson();

    private final Player player;
    private final SectorPlugin plugin;
    private final SectorManager sectorManager;
    private final UserManager userManager;

    private final Location startLocation;

    private final String targetSector;
    private final Location targetLocation;
    private final String targetWorldName;

    private final TeleportCountdown countdown;
    private final String successMessage;

    private final String redisKey;
    private final int redisTtlSeconds;

    private final BossBar bossBar;
    private final boolean personalHome;

    public BaseTeleportWarmupTask(Player player, Location targetLocation, String targetWorldName,
                                  String targetSector, int warmupSeconds, String successMessage, String redisKey,
                                  int redisTtlSeconds, SectorPlugin plugin) {
        this(player, targetLocation, targetWorldName, targetSector, warmupSeconds, successMessage, redisKey,
                redisTtlSeconds, plugin, false);
    }

    BaseTeleportWarmupTask(Player player, Location targetLocation, String targetWorldName,
                           String targetSector, int warmupSeconds, String successMessage, String redisKey,
                           int redisTtlSeconds, SectorPlugin plugin, boolean personalHome) {
        this.player = player;
        this.personalHome = personalHome;
        this.startLocation = player.getLocation();

        this.targetSector = targetSector;
        this.targetLocation = targetLocation;
        this.targetWorldName = targetWorldName;

        this.countdown = new TeleportCountdown(warmupSeconds);
        this.successMessage = successMessage;

        this.redisKey = redisKey;
        this.redisTtlSeconds = redisTtlSeconds;

        this.plugin = plugin;
        this.sectorManager = plugin.getSectorManager();
        this.userManager = plugin.getUserManager();

        this.bossBar = Bukkit.createBossBar(
                "",
                BarColor.GREEN,
                BarStyle.SOLID
        );
    }

    public void start() {
        start(false);
    }

    public void start(boolean skipCountdown) {
        if (!isCurrentSession() || plugin.isShutdownDraining()) return;
        if (!allowedDestination()) {
            player.sendMessage(Messages.text("guild-panel.permission-denied"));
            return;
        }
        if (plugin.isCombatTagged(player)) {
            player.sendMessage(Messages.text("combat.command-blocked"));
            return;
        }
        if (!TeleportWarmupRegistry.registerWarmup(player, this)) {
            bossBar.removeAll();
            player.sendMessage(Messages.text("base-teleport-warmup-task.poprzednia-teleportacja-jest-juz-w-trakcie-wykonywania"));
            return;
        }
        try {
            if (skipCountdown) {
                teleportNow();
                return;
            }
            countdown.start();
            countdown.show(player, bossBar);
            bossBar.addPlayer(player);
            runTaskTimer(plugin, 1L, 1L);
        } catch (RuntimeException exception) {
            TeleportWarmupRegistry.unregister(player, this);
            bossBar.removeAll();
            countdown.clear(player);
            throw exception;
        }
    }

    @Override
    public void run() {
        if (!isCurrentSession() || plugin.isShutdownDraining()) {
            cancel();
            return;
        }

        if (!player.getWorld().equals(startLocation.getWorld())) {
            player.sendMessage(Messages.text("base-teleport-warmup-task.teleportacja-anulowana-zmieniles-swiat"));
            cancel();
            return;
        }
        if (player.getLocation().distanceSquared(startLocation) > 1.0) {
            player.sendMessage(Messages.text("base-teleport-warmup-task.teleportacja-anulowana-ruszyles-sie"));
            cancel();
            return;
        }

        if (!countdown.show(player, bossBar)) teleportNow();
    }

    @Override
    public synchronized void cancel() throws IllegalStateException {
        try {
            super.cancel();
        } catch (IllegalStateException ignored) {
            // The task may be cancelled before the scheduler starts it.
        } finally {
            TeleportWarmupRegistry.unregister(player, this);
            bossBar.removeAll();
            countdown.clear(player);
        }
    }

    private void teleportNow() {
        Object operationToken = TeleportWarmupRegistry.beginPendingOperation(player, this);
        if (operationToken == null) {
            cancel();
            return;
        }
        try {
            super.cancel();
        } catch (IllegalStateException ignored) {
            // The scheduled warmup has already ended.
        }
        bossBar.removeAll();

        if (!allowedDestination()) {
            player.sendMessage(Messages.text("guild-panel.permission-denied"));
            TeleportWarmupRegistry.completePendingOperation(player, operationToken);
            return;
        }

        if (targetSector == null || targetSector.isBlank()) {
            player.sendMessage(Messages.text("base-teleport-warmup-task.nie-udalo-sie-ustalic-sektora-docelowego"));
            TeleportWarmupRegistry.completePendingOperation(player, operationToken);
            return;
        }

        String currentSector = plugin.getConfig().getString("this-sector-name", "");

        if (targetSector.equalsIgnoreCase(currentSector)) {
            if (targetLocation.getWorld() == null) {
                player.sendMessage(Messages.text("base-teleport-warmup-task.wystapil-blad-swiat-docelowy-nie-istnieje"));
                TeleportWarmupRegistry.completePendingOperation(player, operationToken);
                return;
            }
            try {
                player.teleportAsync(targetLocation).whenComplete((teleported, error) -> {
                    boolean scheduled = BukkitTaskScheduler.execute(plugin, () -> {
                        try {
                            if (!isCurrentSession()) return;
                            if (error == null && Boolean.TRUE.equals(teleported)) {
                                player.sendMessage(successMessage);
                                plugin.getWorldBorderManager().sendWorldBorder(player,
                                        sectorManager.getSectorByName(targetSector));
                            } else player.sendMessage(Messages.text("base-teleport-warmup-task.nie-udalo-sie-wykonac-teleportacji"));
                        } finally {
                            TeleportWarmupRegistry.completePendingOperation(player, operationToken);
                        }
                    });
                    if (!scheduled) TeleportWarmupRegistry.completePendingOperation(player, operationToken);
                });
            } catch (RuntimeException exception) {
                player.sendMessage(Messages.text("base-teleport-warmup-task.nie-udalo-sie-wykonac-teleportacji"));
                plugin.getLogger().warning("Could not teleport " + player.getName() + ": " + exception.getMessage());
                TeleportWarmupRegistry.completePendingOperation(player, operationToken);
            }
            return;
        }

        player.sendMessage(Messages.text("base-teleport-warmup-task.ukonczono-odliczanie-rozpoczynam-transfer"));

        try {
            if (targetWorldName == null || targetWorldName.isBlank()) {
                throw new IllegalArgumentException("Missing target world name");
            }
            String snapshot = userManager.serializePlayerDataForTransfer(player, player.getLocation());
            var target = locationData(targetLocation, targetWorldName);
            if (personalHome) target.put("personalHome", true);
            sectorManager.transferAfterTeleportWarmup(player, targetSector, snapshot, redisKey, GSON.toJson(target), redisTtlSeconds)
                    .whenComplete((ignored, error) ->
                            TeleportWarmupRegistry.completePendingOperation(player, operationToken));
        } catch (RuntimeException exception) {
            player.sendMessage(Messages.text("base-teleport-warmup-task.nie-udalo-sie-przygotowac-transferu", exception.getMessage()));
            plugin.getLogger().warning("Could not prepare warmup transfer for " + player.getName()
                    + ": " + exception.getMessage());
            TeleportWarmupRegistry.completePendingOperation(player, operationToken);
        }
    }

    private boolean allowedDestination() {
        if (targetWorldName == null) return true; // The existing invalid-target handling reports this separately.
        var guilds = plugin.getGuildManager();
        UUID id = player.getUniqueId();
        int x = targetLocation.getBlockX(), z = targetLocation.getBlockZ();
        if (!guilds.allowsAt(id, targetWorldName, x, z, ai.aisector.guilds.GuildRank.Right.TELEPORT)) return false;
        if (!personalHome) return true;
        Location source = player.getLocation();
        var home = ai.aisector.guilds.GuildRank.Right.HOME;
        return guilds.allowsAt(id, source.getWorld().getName(), source.getBlockX(), source.getBlockZ(), home)
                && guilds.allowsAt(id, targetWorldName, x, z, home);
    }

    public static String locationToJson(Location loc) {
        if (loc == null || loc.getWorld() == null) throw new IllegalArgumentException("Location world is missing");
        return GSON.toJson(locationData(loc, loc.getWorld().getName()));
    }

    private static Map<String, Object> locationData(Location loc, String worldName) {
        Map<String, Object> data = new HashMap<>();
        data.put("world", worldName);
        data.put("x", loc.getX());
        data.put("y", loc.getY());
        data.put("z", loc.getZ());
        data.put("yaw", loc.getYaw());
        data.put("pitch", loc.getPitch());
        return data;
    }

    private boolean isCurrentSession() {
        return player.isOnline() && Bukkit.getPlayer(player.getUniqueId()) == player;
    }
}
