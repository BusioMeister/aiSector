package ai.aisector.sectors;

import ai.aisector.SectorPlugin;
import ai.aisector.shared.database.SectorTransfers;
import ai.aisector.shared.net.SectorQuery;
import ai.aisector.shared.net.SectorTransferRequest;
import ai.aisector.utils.BukkitTaskScheduler;
import org.bukkit.Bukkit;

import ai.aisector.utils.Messages;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.util.*;
import java.util.concurrent.CompletableFuture;

public class SectorManager {
    public static final String LOCKED_SPAWN_RECOVERY_TARGET = "{\"lockedSpawn\":true}";
    private final SectorPlugin plugin;
    private final Map<String, Sector> sectors = new HashMap<>();
    private SpawnLayout spawnLayout;
    private SeamChunkWarmer seamChunkWarmer;

    public SectorManager(SectorPlugin plugin) {
        this.plugin = plugin;
        loadSectorsFromFile();
        if (spawnLayout == null) throw new IllegalStateException("LastPlay requires the locked Spawn sector layout");
    }
    public void loadSectorsFromFile() {
        File file = new File(plugin.getDataFolder(), "sectors.yml");
        if (!file.exists()) {
            try {
                plugin.saveResource("sectors.yml", false);
            } catch (Exception e) {
                plugin.getLogger().severe("Could not create sectors.yml: " + e.getMessage());
                return;
            }
        }

        YamlConfiguration config = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection sectorSection = config.getConfigurationSection("sectors");
        if (sectorSection == null) {
            plugin.getLogger().warning("No 'sectors' section found in " + file.getPath());
            return;
        }

        Map<String, Sector> candidate = new HashMap<>();
        boolean malformed = false;
        for (String key : sectorSection.getKeys(false)) {
            ConfigurationSection s = sectorSection.getConfigurationSection(key);
            if (s == null) {
                plugin.getLogger().severe("Invalid sector definition '" + key + "': expected a section.");
                malformed = true;
                continue;
            }
            Integer minX = strictCoordinate(s, "minX");
            Integer maxX = strictCoordinate(s, "maxX");
            Integer minZ = strictCoordinate(s, "minZ");
            Integer maxZ = strictCoordinate(s, "maxZ");
            if (minX == null || maxX == null || minZ == null || maxZ == null) {
                plugin.getLogger().severe("Invalid integer bounds in sector definition '" + key + "'.");
                malformed = true;
                continue;
            }
            String normalizedName = normalizeSectorName(key);
            if (candidate.putIfAbsent(normalizedName, new Sector(key, minX, maxX, minZ, maxZ)) != null) {
                plugin.getLogger().severe("Duplicate sector name ignoring case: '" + key + "'.");
                malformed = true;
            }
        }
        String validationError = SectorDefinitionValidation.validate(candidate.values());
        if (malformed || validationError != null || candidate.isEmpty()) {
            plugin.getLogger().severe("Sector configuration rejected without partial registration: "
                    + (validationError == null ? "malformed or empty definition" : validationError));
            return;
        }
        SpawnLayout candidateLayout = null;
        if (config.contains("locked-spawn")) {
            try {
                ConfigurationSection spawn = config.getConfigurationSection("locked-spawn");
                if (spawn == null) throw new IllegalArgumentException("Expected locked-spawn section");
                candidateLayout = SpawnLayout.create(candidate, spawn.getString("sector"),
                        spawn.getString("spawn-world"), spawn.getString("game-world"), spawn.getStringList("game-sectors"));
            } catch (IllegalArgumentException invalid) {
                plugin.getLogger().severe("Locked spawn configuration rejected: " + invalid.getMessage());
                return;
            }
        }
        sectors.clear();
        sectors.putAll(candidate);
        spawnLayout = candidateLayout;
        plugin.getLogger().info("Załadowano sektory: " + sectors.size());
    }

    private Integer strictCoordinate(ConfigurationSection section, String key) {
        Object raw = section.get(key);
        if (!(raw instanceof Number number)) return null;
        double value = number.doubleValue();
        if (!Double.isFinite(value) || value != Math.rint(value)
                || value < -30_000_000 || value > 30_000_000) return null;
        return (int) value;
    }


    // Wyszukiwanie jest teraz bardziej wydajne dzięki pętli po wartościach mapy
    public String getSectorForLocation(int x, int z) {
        for (Sector s : sectors.values()) {
            if (s.isInside(x, z)) return s.getName();
        }
        return "";
    }

    public Sector getSector(int x, int z) {
        for (Sector s : sectors.values()) {
            if (s.isInside(x, z)) return s;
        }
        return null;
    }

    // Ta metoda jest teraz natychmiastowa dzięki użyciu Mapy
    public Sector getSectorByName(String name) {
        String key = normalizeSectorName(name);
        return key == null ? null : sectors.get(key);
    }

    public boolean isLockedSpawnBackend() {
        return spawnLayout != null && isLocalSector(spawnLayout.spawn());
    }

    public void warmGameSeam() {
        if (spawnLayout == null || spawnLayout.game().stream().noneMatch(this::isLocalSector)) return;
        World world = Bukkit.getWorld(spawnLayout.gameWorld());
        if (world == null) {
            plugin.getLogger().warning("Cannot warm sector seam: game world is not loaded");
            return;
        }
        try {
            List<SeamChunkPlan> chunks = SeamChunkPlan.between(spawnLayout.game().getFirst(), spawnLayout.game().getLast());
            stopWarmingGameSeam();
            seamChunkWarmer = new SeamChunkWarmer(plugin, world, chunks);
            seamChunkWarmer.start();
        } catch (IllegalArgumentException invalid) {
            plugin.getLogger().warning("Cannot warm sector seam: " + invalid.getMessage());
        }
    }

    public void stopWarmingGameSeam() {
        if (seamChunkWarmer != null) {
            seamChunkWarmer.close();
            seamChunkWarmer = null;
        }
    }

    public boolean owns(Location location) {
        Sector sector = getSectorAt(location);
        return sector != null && isLocalSector(sector);
    }

    public Sector getSectorAt(Location location) {
        if (!isSectorWorld(location)) return null;
        return getSector(location.getBlockX(), location.getBlockZ());
    }

    public Sector localSectorAtWorld(Location location) {
        if (!isSectorWorld(location)) return null;
        return getSectorByName(plugin.getConfig().getString("this-sector-name", ""));
    }

    private boolean isSectorWorld(Location location) {
        if (spawnLayout != null) {
            String world = isLockedSpawnBackend() ? spawnLayout.spawnWorld() : spawnLayout.gameWorld();
            return world.equals(location.getWorld().getName());
        }
        return true;
    }

    boolean isLocalSector(Sector sector) {
        return sector.getName().equalsIgnoreCase(plugin.getConfig().getString("this-sector-name", ""));
    }

    public boolean insideLockedSpawn(Location location) {
        return isLockedSpawnBackend() && location.getWorld().getName().equals(spawnLayout.spawnWorld())
                && spawnLayout.spawn().isInside(location.getBlockX(), location.getBlockZ());
    }

    public Location lockedSpawnLocation() {
        World world = Bukkit.getWorld(spawnLayout.spawnWorld());
        if (world == null) throw new IllegalStateException("Locked spawn world is unavailable");
        Location spawn = world.getSpawnLocation();
        if (!insideLockedSpawn(spawn)) throw new IllegalStateException("World spawn must be inside the locked spawn sector");
        return spawn;
    }

    private record RandomExit(String sector, String targetJson) { }

    private RandomExit chooseSpawnExit() {
        var random = java.util.concurrent.ThreadLocalRandom.current();
        Sector sector = spawnLayout.choose(random);
        return new RandomExit(sector.getName(), new org.bson.Document("world", spawnLayout.gameWorld())
                .append("x", SpawnLayout.coordinate(random, sector.getMinX(), sector.getMaxX()) + 0.5)
                .append("z", SpawnLayout.coordinate(random, sector.getMinZ(), sector.getMaxZ()) + 0.5)
                .append("surface", true).toJson());
    }

    public Sector randomArrivalSector(Location location) {
        if (spawnLayout == null || !location.getWorld().getName().equals(spawnLayout.gameWorld())) return null;
        Sector local = getSector(location.getBlockX(), location.getBlockZ());
        return local != null && spawnLayout.game().contains(local) && isLocalSector(local) ? local : null;
    }

    public Location recoveryLandingSeed(Location location) {
        if (spawnLayout == null || isLockedSpawnBackend() || randomArrivalSector(location) != null) return null;
        World world = Bukkit.getWorld(spawnLayout.gameWorld());
        if (world == null) throw new IllegalStateException("Game world is unavailable");
        Sector local = spawnLayout.game().stream().filter(this::isLocalSector).findFirst().orElseThrow();
        var random = java.util.concurrent.ThreadLocalRandom.current();
        return new Location(world, SpawnLayout.coordinate(random, local.getMinX(), local.getMaxX()) + .5,
                0, SpawnLayout.coordinate(random, local.getMinZ(), local.getMaxZ()) + .5);
    }

    CompletableFuture<Void> transferFromSpawnButton(Player player) {
        if (!insideLockedSpawn(player.getLocation()))
            return CompletableFuture.failedFuture(new IllegalStateException("Player is not on locked spawn"));
        var exit = chooseSpawnExit();
        var snapshot = plugin.getUserManager().serializePlayerDataForTransfer(player, player.getLocation());
        return transferDurable(player, exit.sector(), snapshot, null, exit.targetJson(), "spawn-button", null);
    }

    public CompletableFuture<Void> returnAfterFailedRandomArrival(Player player, Sector failedSector) {
        if (spawnLayout == null || !spawnLayout.game().contains(failedSector) || !isLocalSector(failedSector))
            return CompletableFuture.failedFuture(new IllegalStateException("Not a locked-spawn game backend"));
        Location position = player.getLocation();
        String snapshot = plugin.getUserManager().serializePlayerDataForTransfer(player, position);
        return transferDurable(player, spawnLayout.spawn().getName(), snapshot, null, LOCKED_SPAWN_RECOVERY_TARGET,
                SectorTransferRequest.WARMUP, null);
    }

    public CompletableFuture<Void> transferAcrossSeam(Player player, Sector destination, Location arrival,
                                                       String playerData, org.bukkit.event.player.PlayerMoveEvent move) {
        String target = new org.bson.Document("world", arrival.getWorld().getName())
                .append("x", arrival.getX()).append("y", arrival.getY()).append("z", arrival.getZ())
                .append("yaw", arrival.getYaw()).append("pitch", arrival.getPitch())
                 .append("seam", destination.getName()).toJson();
        return transferDurable(player, destination.getName(), playerData, move, target, "-", null);
    }

    public CompletableFuture<Void> transferAfterRespawn(Player player, String destination, String snapshot,
                                                        String target, String marker) {
        return transferDurable(player, destination, snapshot, null, target, SectorTransferRequest.RESPAWN, marker);
    }

    private CompletableFuture<Void> transferDurable(Player player, String destination, String snapshot,
                                                    org.bukkit.event.player.PlayerMoveEvent move, String target,
                                                    String kind, String respawnMarker) {
        var transfers = plugin.getDurableSeams();
        String source = plugin.getConfig().getString("this-sector-name", "");
        if (isLockedSpawnBackend() != SectorTransferRequest.isSpawnExit(kind)
                || !SectorTransferRequest.isDurableRoute(source, destination, kind)
                || snapshot == null || snapshot.isEmpty() || target == null
                || (SectorTransferRequest.RESPAWN.equals(kind) != (respawnMarker != null)))
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid durable transfer"));
        var payload = new SectorTransfers.Payload(snapshot, target, respawnMarker);
        var request = new SectorTransferRequest(player.getUniqueId(), destination, kind, UUID.randomUUID());
        var dispatch = plugin.getUserManager().prepareTransferProfileAsync(player, move, request.operation())
                .thenCompose(ignored -> plugin.querySector(SectorQuery.Kind.TRANSFER_SESSION, request.player().toString())
                        .thenApply(UUID::fromString)
                        .exceptionallyCompose(error -> {
                            releaseDurableSource(player, request.operation());
                            return CompletableFuture.failedFuture(error);
                        }))
                .thenCompose(session -> {
                    var route = new SectorTransfers.Route(request.player(), request.operation(), session, source,
                            request.destination(), request.exit());
                    return stageDurableSeam(transfers, route, payload).thenCompose(staged -> {
                        if (!staged) {
                            releaseDurableSource(player, route.operation());
                            return CompletableFuture.<Void>failedFuture(new IllegalStateException("Previous seam is unresolved"));
                        }
                        if (!plugin.getUserManager().isTransferPending(player))
                            return CompletableFuture.<Void>failedFuture(new IllegalStateException("Seam source disconnected"));
                        return plugin.querySector(SectorQuery.Kind.DURABLE_SEAM, request.encode()).<Void>thenApply(reply -> {
                            if (!"dispatched".equals(reply)) throw new IllegalStateException("Proxy rejected the durable seam");
                            return null;
                        });
                    }).exceptionallyCompose(error -> transfers.cancelPrepared(route)
                            .thenCompose(cancelled -> cancelled ? CompletableFuture.completedFuture(true)
                                    : transfers.read(route.player()).thenApply(current -> current == null
                                            || (current.route().operation().equals(route.operation())
                                            && current.phase() == SectorTransfers.Phase.CANCELLED)))
                            .whenComplete((unrouted, cleanupError) -> {
                                if (Boolean.TRUE.equals(unrouted)) releaseDurableSource(player, route.operation());
                                if (cleanupError != null) plugin.getLogger().warning("Unresolved seam " + route.operation()
                                        + ": " + cleanupError.getMessage());
                            }).thenCompose(ignored -> CompletableFuture.failedFuture(error)));
                });
        dispatch.whenComplete((ignored, error) -> {
            if (error == null) return;
            plugin.getLogger().warning("Could not dispatch durable seam " + request.operation() + " for "
                    + request.player() + ": " + error.getMessage());
            BukkitTaskScheduler.execute(plugin, () -> {
                if (Bukkit.getPlayer(request.player()) == player && player.isOnline())
                    player.sendMessage(Messages.text("sector-manager.transfer-nie-powiodl-sie-jesli-polaczenie-nie"));
            });
        });
        return dispatch;
    }

    private CompletableFuture<Boolean> stageDurableSeam(SectorTransfers transfers, SectorTransfers.Route route,
                                                        SectorTransfers.Payload payload) {
        return transfers.read(route.player()).thenCompose(previous -> {
            if (previous == null || !previous.active())
                return transfers.prepare(route, previous == null ? null : previous.route().operation(), payload);
            if (previous.phase() == SectorTransfers.Phase.PREPARED
                    && !previous.route().sourceSession().equals(route.sourceSession())) {
                return transfers.cancelPrepared(previous.route()).thenCompose(cancelled ->
                        cancelled ? transfers.prepare(route, previous.route().operation(), payload)
                                : CompletableFuture.completedFuture(false));
            }
            return CompletableFuture.completedFuture(false);
        });
    }

    private void releaseDurableSource(Player player, UUID operation) {
        BukkitTaskScheduler.execute(plugin, () -> plugin.getUserManager().abortSectorTransfer(player, operation));
    }

    public void acceptDurableAdminSave(String message) {
        var request = SectorTransferRequest.parse(message);
        var transfers = plugin.getDurableSeams();
        if (transfers == null || !SectorTransferRequest.isAdminKind(request.exit())) return;
        transfers.read(request.player()).thenAccept(transfer -> {
            if (transfer == null || transfer.phase() != SectorTransfers.Phase.PREPARED || transfer.payload() == null
                    || transfer.payload().snapshot() != null) return;
            var route = transfer.route();
            if (!route.operation().equals(request.operation()) || !route.destination().equals(request.destination())
                    || !route.exit().equals(request.exit())
                    || !route.source().equals(plugin.getConfig().getString("this-sector-name", ""))) return;
            BukkitTaskScheduler.execute(plugin, () -> saveDurableAdminTransfer(transfers, request, route, transfer.payload().target()));
        }).exceptionally(error -> {
            plugin.getLogger().warning("Could not read administrative transfer " + request.operation() + ": " + error.getMessage());
            return null;
        });
    }

    private void saveDurableAdminTransfer(SectorTransfers transfers, SectorTransferRequest request, SectorTransfers.Route route,
                                          String target) {
        Player player = Bukkit.getPlayer(route.player());
        var users = plugin.getUserManager();
        if (player == null || !player.isOnline() || users.isArriving(player) || users.isTransferPending(player)
                || (isLockedSpawnBackend() && !SectorTransferRequest.ADMIN_SUMMON.equals(route.exit())
                && !SectorTransferRequest.ADMIN_SEND.equals(route.exit())
                && !(SectorTransferRequest.ADMIN_TP.equals(route.exit()) && player.isOp()))) {
            transfers.cancelPrepared(route).whenComplete((cancelled, error) -> {
                if (error != null) plugin.getLogger().warning("Could not release rejected administrative transfer "
                        + route.operation() + ": " + error.getMessage());
            });
            return;
        }

        final String snapshot;
        try {
            snapshot = users.serializePlayerDataForTransfer(player, player.getLocation());
        } catch (RuntimeException error) {
            plugin.getLogger().warning("Could not take administrative transfer snapshot " + route.operation() + ": " + error.getMessage());
            return;
        }
        users.prepareTransferProfileAsync(player, null, route.operation())
                .thenCompose(ignored -> transfers.attachAdminSnapshot(route, snapshot, target))
                .thenCompose(saved -> {
                    if (!saved || !users.isTransferPending(player))
                        return CompletableFuture.failedFuture(new IllegalStateException("Administrative transfer is no longer pending"));
                    return plugin.querySector(SectorQuery.Kind.DURABLE_SEAM, request.encode());
                })
                .thenAccept(reply -> {
                    if (!"dispatched".equals(reply)) throw new IllegalStateException("Proxy refused the administrative transfer");
                })
                .whenComplete((ignored, error) -> {
                    if (error == null) return;
                    plugin.getLogger().warning("Could not dispatch administrative transfer " + route.operation() + ": " + error.getMessage());
                    transfers.cancelPrepared(route).thenCompose(cancelled -> cancelled ? CompletableFuture.completedFuture(true)
                            : transfers.read(route.player()).thenApply(current -> current == null
                                    || (current.route().operation().equals(route.operation())
                                    && current.phase() == SectorTransfers.Phase.CANCELLED)))
                            .thenAccept(released -> {
                                if (released) releaseDurableSource(player, route.operation());
                            }).exceptionally(cleanupError -> {
                                plugin.getLogger().warning("Unresolved administrative transfer " + route.operation()
                                        + ": " + cleanupError.getMessage());
                                return null;
                            });
                });
    }

    public CompletableFuture<Void> transferToCoordinates(Player player, String destination, String snapshot, String target) {
        return transferDurable(player, destination, snapshot, null, target, SectorTransferRequest.WARMUP, null);
    }

    /** Called only after a home, guild-home or accepted TPA route completes its warmup. */
    public CompletableFuture<Void> transferAfterTeleportWarmup(Player player, String destination, String snapshot, String target) {
        String route = SectorTransferRequest.WARMUP;
        if (isLockedSpawnBackend()) {
            var location = org.bson.Document.parse(target);
            if (!isValidSpawnWarmupTarget(destination, location) || !insideLockedSpawn(player.getLocation())) {
                player.sendMessage(Messages.text("sector-manager.cel-teleportacji-nie-nalezy-do-sektora-gry"));
                return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid Spawn warmup target"));
            }
            route = "spawn-warmup";
        }
        return transferDurable(player, destination, snapshot, null, target, route, null);
    }

    private boolean isValidSpawnWarmupTarget(String sectorId, org.bson.Document location) {
        if (sectorId == null || !spawnLayout.gameWorld().equals(location.get("world"))) return false;
        if (!(location.get("x") instanceof Number x) || !(location.get("y") instanceof Number y)
                || !(location.get("z") instanceof Number z) || !Double.isFinite(x.doubleValue())
                || !Double.isFinite(y.doubleValue()) || !Double.isFinite(z.doubleValue())) return false;
        return spawnLayout.game().stream().anyMatch(sector -> sector.getName().equalsIgnoreCase(sectorId)
                && sector.isInside((int) Math.floor(x.doubleValue()), (int) Math.floor(z.doubleValue())));
    }

    static String normalizeSectorName(String name) {
        return name == null ? null : name.trim().toLowerCase(Locale.ROOT);
    }

    public double distanceToClosestBorder(Location location) {
        Sector sector = getSector(location.getBlockX(), location.getBlockZ());
        if (sector == null) {
            // Jeśli gracz jest poza sektorem, zwracamy dużą wartość, aby bossbar się nie pokazywał
            return Double.MAX_VALUE;
        }

        int x = location.getBlockX();
        int z = location.getBlockZ();

        // Obliczamy odległości do 4 krawędzi sektora
        double distToNorth = z - sector.getMinZ();
        double distToSouth = sector.getMaxZ() - z;
        double distToWest = x - sector.getMinX();
        double distToEast = sector.getMaxX() - x;

        // Zwracamy najmniejszą z tych odległości
        return Math.min(Math.min(distToNorth, distToSouth), Math.min(distToWest, distToEast));
    }

    public Collection<Sector> getSECTORS() {
        return List.copyOf(sectors.values());
    }

    public Location getSectorSpawnLocation(Sector sector) {
        if (sector == null) return null;
        World world = Bukkit.getWorlds().stream().findFirst().orElse(null);
        if (world == null) return null;
        double centerX = (sector.getMinX() + sector.getMaxX()) / 2.0;
        double centerZ = (sector.getMinZ() + sector.getMaxZ()) / 2.0;
        double y = world.getHighestBlockYAt((int) centerX, (int) centerZ) + 1.5;
        return new Location(world, centerX, y, centerZ, 0, 0);
    }
}
